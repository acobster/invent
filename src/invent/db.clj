(ns invent.db
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [datahike.api :as d]
            [datahike-jdbc.core] ; registers the :jdbc backend with datahike
            [invent.events :as events]
            [invent.schema :as schema]))

(def max-name-length 200)

(defn config []
  (let [path (or (System/getenv "DB_PATH") "data/invent.db")]
    {:store {:backend :jdbc
             :dbtype "sqlite"
             :dbname path}
     :schema-flexibility :write
     :keep-history? false
     :attribute-refs? false}))

(defonce conn (atom nil))

(defn init! []
  (let [cfg (config)]
    (io/make-parents (io/file (get-in cfg [:store :dbname])))
    (when-not (d/database-exists? cfg)
      (d/create-database cfg))
    (let [c (d/connect cfg)]
      (d/transact c {:tx-data schema/base})
      (reset! conn c))))

(defn release! []
  (when-let [c @conn]
    (d/release c)
    (reset! conn nil)))

(defn items
  "All items as {:id :name :quantity}, sorted alphabetically by name."
  []
  (->> (d/q '[:find ?e ?n ?q
              :where
              [?e :item/name ?n]
              [?e :item/quantity ?q]]
            @@conn)
       (map (fn [[e n q]] {:id e :name n :quantity q}))
       (sort-by (comp str/lower-case :name))))

(defn item [id]
  (let [e (d/pull @@conn [:db/id :item/name :item/quantity] id)]
    (when (:item/name e)
      {:id (:db/id e) :name (:item/name e) :quantity (:item/quantity e)})))

(defn- validate-name [n]
  (let [n (str/trim (str n))]
    (cond
      (str/blank? n) (throw (ex-info "Name can't be empty" {:type :invalid}))
      (> (count n) max-name-length) (throw (ex-info "Name too long" {:type :invalid}))
      :else n)))

(defn- assert-unique!
  "Case-insensitive uniqueness check at the application level; the db
   constraint (:db.unique/value) is case-sensitive only."
  [n & [ignore-id]]
  (let [lc (str/lower-case n)]
    (when (some #(and (= lc (str/lower-case (:name %)))
                      (not= (:id %) ignore-id))
                (items))
      (throw (ex-info (str "\"" n "\" already exists") {:type :duplicate})))))

(defn- clamp-quantity [q]
  (let [q (try (long (Double/parseDouble (str q)))
               (catch Exception _ (throw (ex-info "Bad quantity" {:type :invalid}))))]
    (max 0 q)))

;; Each mutation announces itself here rather than in the route handlers, so a
;; future mutation can't forget to. Validation throws before the transact, so
;; a failed write never notifies.

(defn create-item! [name quantity]
  (let [n (validate-name name)]
    (assert-unique! n)
    (d/transact @conn {:tx-data [{:item/name n
                                  :item/quantity (clamp-quantity quantity)}]})
    (events/notify-change!)))

(defn rename-item! [id name]
  (let [n (validate-name name)]
    (assert-unique! n id)
    (d/transact @conn {:tx-data [[:db/add id :item/name n]]})
    (events/notify-change!)))

(defn set-quantity! [id quantity]
  (d/transact @conn {:tx-data [[:db/add id :item/quantity (clamp-quantity quantity)]]})
  (events/notify-change!))

(defn delete-item! [id]
  (d/transact @conn {:tx-data [[:db/retractEntity id]]})
  (events/notify-change!))

;; --- Search / filtering ---

(defn levenshtein [a b]
  (let [a (vec a) b (vec b)]
    (peek
     (reduce (fn [prev i]
               (reduce (fn [row j]
                         (conj row (if (= (a i) (b j))
                                     (nth prev j)
                                     (inc (min (peek row)          ; insert
                                               (nth prev j)        ; substitute
                                               (nth prev (inc j))))))) ; delete
                       [(inc i)]
                       (range (count b))))
             (vec (range (inc (count b))))
             (range (count a))))))

(def fuzzy-threshold 3)

(defn search
  "Case-insensitive substring match on item names; when nothing matches,
   fall back to Levenshtein distance <= fuzzy-threshold, closest first."
  [items q]
  (let [q (str/lower-case (str/trim (str q)))]
    (if (str/blank? q)
      items
      (let [substr (filter #(str/includes? (str/lower-case (:name %)) q) items)]
        (if (seq substr)
          substr
          (->> items
               (map #(assoc % ::dist (levenshtein q (str/lower-case (:name %)))))
               (filter #(<= (::dist %) fuzzy-threshold))
               (sort-by ::dist)
               (map #(dissoc % ::dist))))))))

(defn apply-filter [items flt]
  (case flt
    "low" (filter #(<= (:quantity %) 1) items)
    "out" (filter #(zero? (:quantity %)) items)
    items))

(defn visible-items [{:keys [q flt]}]
  (-> (items)
      (apply-filter flt)
      (search q)))
