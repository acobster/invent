(ns invent.main
  (:require [clojure.js :as clj]
            [inventory.views :as views]))

(enable-console-print!)

(defn ^:export init []
  (println "Inventory app initialized"))
