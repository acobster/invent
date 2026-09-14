(ns invent.main
  (:require [invent.logging] ; keep first: configures timbre before c3p0 loads
            [integrant.core :as ig]
            [invent.db :as db]
            [invent.routes :as routes]
            [invent.stream :as stream]
            [org.httpkit.server :as srv])
  (:gen-class))

(defmethod ig/init-key :invent/db [_ _]
  (db/init!)
  db/conn)

(defmethod ig/halt-key! :invent/db [_ _]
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

(defn start! [{:keys [port]}]
  (when-not @system
    (let [config {:invent/db {}
                  :invent/server
                  {:port (Integer/parseInt (or port (System/getenv "PORT") "8080"))
                   :db (ig/ref :invent/db)}}]
      (reset! system (ig/init config))))
  @system)

(defn stop! [_]
  (when-let [s @system]
    (ig/halt! s)
    (reset! system nil))
  :stopped)

(defn restart! [config]
  (stop! config)
  (start! config))

(comment
  (restart! nil)
  (restart! {:port 21012})
  ,)

(defn -main [& _args]
  (start! {}))
