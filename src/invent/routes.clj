(ns invent.routes
  (:require [clojure.data.json :as json]
            [clojure.string :as str]
            [compojure.core :refer [defroutes GET POST PATCH DELETE]]
            [compojure.route :as route]
            [invent.db :as db]
            [invent.stream :as stream]
            [invent.ui :as ui]
            [ring.middleware.params :refer [wrap-params]]
            [starfederation.datastar.clojure.api :as d*]
            [starfederation.datastar.clojure.adapter.http-kit :as d*hk]))

(defn- signals [req]
  (try
    ;; get-signals returns a string for GET/DELETE (query param) and an
    ;; InputStream for other methods (request body)
    (let [raw (d*/get-signals req)
          s (if (instance? java.io.InputStream raw) (slurp raw) (str raw))]
      (if (str/blank? s) {} (json/read-str s)))
    (catch Exception _ {})))

(defn- view-opts [sigs]
  {:q (get sigs "q" "") :flt (get sigs "flt" "")})

(defn- patch! [gen hiccup]
  (d*/patch-elements! gen (ui/render hiccup)))

(defn- patch-items! [gen opts]
  (patch! gen (ui/items-region (db/visible-items opts) opts)))

(defn- sse
  "Standard datastar request/response: open SSE, run f, close. Unexpected
   errors surface in the #flash element per the requirements."
  [req f]
  (d*hk/->sse-response
   req
   {d*hk/on-open
    (fn [gen]
      (try
        (f gen (signals req))
        (catch Throwable t
          (.println System/err (str "ERROR " (.getMessage t)))
          (try (patch! gen (ui/flash "Unexpected error. Please try again."))
               (catch Throwable _)))
        (finally (d*/close-sse! gen))))}))

(defn- parse-id [s]
  (try (Long/parseLong s)
       (catch Exception _ (throw (ex-info "Bad id" {:type :invalid})))))

(defn- expected-error
  "Returns the message for :duplicate/:invalid ex-infos, nil otherwise."
  [t]
  (when (contains? #{:duplicate :invalid} (:type (ex-data t)))
    (ex-message t)))

;; --- Handlers ---

(defn updates
  "Long-lived SSE stream opened on page load. Stays open until the client
   disconnects or the app shuts down. On (re)connect, send one _sync so the
   client catches up on anything it missed while disconnected."
  [req]
  (d*hk/->sse-response
   req
   {d*hk/on-open
    (fn [gen]
      (stream/add-client! gen (get (signals req) "cid"))
      (d*/patch-signals! gen (stream/sync-signal)))
    d*hk/on-close
    (fn [gen & _]
      (stream/remove-client! gen))}))

(defn home [_req]
  {:status 200
   :headers {"Content-Type" "text/html; charset=utf-8"}
   :body (ui/page (db/items))})

(defn items-view [req]
  (sse req (fn [gen sigs] (patch-items! gen (view-opts sigs)))))

(defn- parse-new-item
  "\"salsa x3\" / \"salsa 3x\" -> [\"salsa\" 3]; anything else -> [input 1].
   The quantity suffix must be its own trailing token, so \"x3\" alone is
   just an item named \"x3\"."
  [s]
  (let [s (str/trim (str s))]
    (if-let [[_ name n nx] (re-matches #"(?i)(.*\S)\s+(?:x(\d{1,9})|(\d{1,9})x)" s)]
      [name (Long/parseLong (or n nx))]
      [s 1])))

(defn create-item
  "Creates an item named from the search box (q signal); blank q is a no-op.
   On success the search is cleared. On a duplicate, the search is set to the
   conflicting name (and filters cleared) so that row is visible, then the row
   is patched with the inline error."
  [req]
  (sse req
       (fn [gen sigs]
         (let [q (str/trim (str (get sigs "q")))]
           (when-not (str/blank? q)
             (let [[name qty] (parse-new-item q)]
               (try
                 (db/create-item! name qty)
                 (stream/broadcast-sync! (get sigs "cid"))
                 (d*/patch-signals! gen (json/write-str {:q ""}))
                 (patch-items! gen {:q "" :flt (get sigs "flt" "")})
                 (catch Exception e
                   (if-let [msg (expected-error e)]
                     (if-let [existing (db/item-by-name name)]
                       (do (d*/patch-signals! gen (json/write-str {:q name :flt ""}))
                           (patch-items! gen {:q name :flt ""})
                           (patch! gen (ui/row existing msg)))
                       (patch! gen (ui/flash msg)))
                     (throw e))))))))))

(defn rename-item [id req]
  (sse req
       (fn [gen sigs]
         (let [id (parse-id id)]
           (try
             (db/rename-item! id (get sigs (str "name" id)))
             (stream/broadcast-sync! (get sigs "cid"))
             (patch-items! gen (view-opts sigs))
             (catch Exception e
               (if-let [msg (expected-error e)]
                 (when-let [item (db/item id)]
                   (patch! gen (ui/row item msg)))
                 (throw e))))))))

(defn set-quantity [id req]
  (sse req
       (fn [gen sigs]
         (let [id (parse-id id)]
           (try
             (db/set-quantity! id (get sigs (str "qty" id)))
             (stream/broadcast-sync! (get sigs "cid"))
             (catch Exception e
               (when-not (expected-error e) (throw e))))
           ;; re-render either way: reverts bad input, and hides rows that
           ;; no longer match an active LOW/OUT filter
           (patch-items! gen (view-opts sigs))))))

(defn delete-confirm [id req]
  (sse req
       (fn [gen _sigs]
         (if-let [item (db/item (parse-id id))]
           (patch! gen (ui/delete-confirm-modal item))
           (patch! gen (ui/modal-closed))))))

(defn delete-item [id req]
  (sse req
       (fn [gen sigs]
         (db/delete-item! (parse-id id))
         (stream/broadcast-sync! (get sigs "cid"))
         (patch! gen (ui/modal-closed))
         (patch-items! gen (view-opts sigs)))))

(defn copy-list [req]
  (sse req
       (fn [gen sigs]
         (patch! gen (ui/copy-modal (db/visible-items (view-opts sigs)))))))

(defn close-modal [req]
  (sse req (fn [gen _] (patch! gen (ui/modal-closed)))))

(defn close-flash [req]
  (sse req (fn [gen _] (patch! gen (ui/flash-closed)))))

(defroutes routes
  (GET "/" req (home req))
  (GET "/updates" req (updates req))
  (GET "/items" req (items-view req))
  (POST "/items" req (create-item req))
  (PATCH "/items/:id/name" [id :as req] (rename-item id req))
  (PATCH "/items/:id/qty" [id :as req] (set-quantity id req))
  (GET "/items/:id/delete-confirm" [id :as req] (delete-confirm id req))
  (DELETE "/items/:id" [id :as req] (delete-item id req))
  (GET "/copy" req (copy-list req))
  (GET "/modal/close" req (close-modal req))
  (GET "/flash/close" req (close-flash req))
  (route/resources "/")
  (route/not-found "not found"))

(def app (wrap-params routes))
