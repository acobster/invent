(ns invent.routes
  (:require [clojure.data.json :as json]
            [clojure.string :as str]
            [compojure.core :refer [defroutes GET POST PATCH DELETE]]
            [compojure.route :as route]
            [invent.db :as db]
            [invent.events :as events]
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

(defn- patch-items! [gen opts & [new-row?]]
  (patch! gen (ui/items-region (db/visible-items opts) opts (boolean new-row?))))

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

(defn- sse-events
  "Long-lived notification stream. Subscribes for the life of the connection
   and then stays open; everything after the hello is broadcast-driven.

   Deliberately not built on `sse` above: that helper closes the generator in
   a finally, which is right for request/response endpoints and fatal here.
   Unsubscribing belongs in on-close, not a finally in on-open — on-open
   returns as soon as the hello is sent."
  [req]
  (d*hk/->sse-response
   req
   {d*hk/on-open
    (fn [gen]
      (events/subscribe! gen)
      (events/send-hello! gen))

    d*hk/on-close
    (fn [gen _status]
      (events/unsubscribe! gen))}))

(defn- parse-id [s]
  (try (Long/parseLong s)
       (catch Exception _ (throw (ex-info "Bad id" {:type :invalid})))))

(defn- expected-error
  "Returns the message for :duplicate/:invalid ex-infos, nil otherwise."
  [t]
  (when (contains? #{:duplicate :invalid} (:type (ex-data t)))
    (ex-message t)))

;; --- Handlers ---

(defn home [_req]
  {:status 200
   :headers {"Content-Type" "text/html; charset=utf-8"}
   :body (ui/page (db/items))})

(defn items-view [req]
  (sse req (fn [gen sigs] (patch-items! gen (view-opts sigs)))))

(defn add-row [req]
  (sse req (fn [gen sigs]
             (patch-items! gen (view-opts sigs) :new-row)
             (d*/patch-signals! gen (json/write-str {:newName ""})))))

(defn create-item [req]
  (sse req
       (fn [gen sigs]
         (let [name (str/trim (str (get sigs "newName")))]
           (if (str/blank? name)
             (patch-items! gen (view-opts sigs)) ; abandoned row: discard
             (try
               (db/create-item! name 1)
               (patch-items! gen (view-opts sigs))
               (catch Exception e
                 (if-let [msg (expected-error e)]
                   (patch! gen (ui/new-row-error msg))
                   (throw e)))))))))

(defn rename-item [id req]
  (sse req
       (fn [gen sigs]
         (let [id (parse-id id)]
           (try
             (db/rename-item! id (get sigs (str "name" id)))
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
  (GET "/events" req (sse-events req))
  (GET "/items" req (items-view req))
  (GET "/items/new-row" req (add-row req))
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
