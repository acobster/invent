(ns invent.db
  "Database connection and query functions using Datahike.")

(require '[datahike.api :as dh]
         '[invent.schema :as schema])

(defn get-conn []
  (let [config {:db-dir "/data" :connector :jdbc}]
    (dh/connect config)))

(defn init-db []
  (let [conn (get-conn)]
    (dh/transact conn schema/items-schema)))

(defn all-items []
  (let [conn (get-conn)
        query '[:find ?e ?name ?q
                :where [?e :item/name ?name]
                       [?e :item/quantity ?q]]
        results (dh/q query conn)]
    (sort-by second results)))

(defn find-item-by-name [name]
  (let [conn (get-conn)
        query '[:find ?e ?q
                :in $ ?name
                :where [?e :item/name ?name]
                       [?e :item/quantity ?q]]
        results (dh/q query conn [name])]
    (first results)))

(defn insert-item [name quantity]
  (let [conn (get-conn)]
    (dh/transact conn {:tx-data [[:db/add :new :item/name name]
                                 [:db/add :new :item/quantity quantity]]})))

(defn update-item [e-name quantity]
  (let [conn (get-conn)
        id (first (find-item-by-name e-name))]
    (when id
      (dh/transact conn {:tx-data [[:db/retract id :item/quantity (second (find-item-by-name e-name))]
                                   [:db/add id :item/quantity quantity]]}))))

(defn delete-item [name]
  (let [conn (get-conn)
        id (first (find-item-by-name name))]
    (when id
      (dh/transact conn {:tx-data [[:db/retractEntity id]]}))))
