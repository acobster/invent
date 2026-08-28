(ns invent.core
  "Main application namespace for the inventory app."
  (:require [invent.db :as db]
            [invent.views :as views]
            [invent.schema :as schema])
  (:import (org.apache.log4j PropertyConfigurator)))

(defonce ^:private log-configured? (atom false))

(defn- configure-logging []
  (when-not @log-configured?
    (PropertyConfigurator/configure (.getResourceAsStream
                                     (js/require "java.lang.Class")
                                     "/log4j.properties"))
    (reset! log-configured? true)))

(defn init-db! []
  (configure-logging)
  (db/get-conn))

(defn -main [& args]
  ;; Initialize the database
  (init-db!)
  
  ;; Register schema if not already registered

  
  (println "Inventory app initialized. Database path:" db-path))
