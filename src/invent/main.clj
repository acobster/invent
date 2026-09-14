(ns invent.main
  (:require [invent.logging] ; keep first: configures timbre before c3p0 loads
            [datahike.api :as d]
            [integrant.core :as ig]
            [invent.db :as db]
            [invent.routes :as routes]
            [invent.stream :as stream]
            [org.httpkit.server :as srv])
  (:gen-class))

(defn config []
  {:invent/db {}
   :invent/server {:port (Integer/parseInt (or (System/getenv "PORT") "8080"))
                   :db (ig/ref :invent/db)}})

(defmethod ig/init-key :invent/db [_ _]
  (db/init!)
  ;; any successful transaction notifies connected SSE clients
  (d/listen @db/conn ::broadcast (fn [_report] (stream/broadcast-sync!)))
  db/conn)

(defmethod ig/halt-key! :invent/db [_ conn]
  (when-let [c @conn]
    (d/unlisten c ::broadcast))
  (stream/close-all!)
  (db/release!))

(defmethod ig/init-key :invent/server [_ {:keys [port]}]
  (let [server (srv/run-server routes/app {:port port
                                           :ip "0.0.0.0"
                                           :legacy-return-value? false})]
    (println (str "listening on 0.0.0.0:" port))
    server))

(defmethod ig/halt-key! :invent/server [_ server]
  @(srv/server-stop! server))

;; REPL lifecycle: (start!) / (stop!) / (restart!)

(defonce system (atom nil))

(defn start! []
  (when-not @system
    (reset! system (ig/init (config))))
  @system)

(defn stop! []
  (when-let [s @system]
    (ig/halt! s)
    (reset! system nil))
  :stopped)

(defn restart! []
  (stop!)
  (start!))

(comment
  (restart!)
  ,)

(defn -main [& _args]
  (start!))
