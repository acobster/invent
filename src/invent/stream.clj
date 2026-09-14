(ns invent.stream
  "Fan-out of db changes to connected SSE clients. Each client gets a `_sync`
   signal patch and re-fetches /items with its own filter signals, so a
   broadcast never disturbs another device's search/filter view."
  (:require [clojure.data.json :as json]
            [starfederation.datastar.clojure.api :as d*]))

(defonce clients (atom #{}))

(defn add-client! [gen]
  (swap! clients conj gen))

(defn remove-client! [gen]
  (swap! clients disj gen))

(defn sync-signal
  "A fresh value every time so the client-side signal-patch event always fires."
  []
  (json/write-str {:_sync (System/currentTimeMillis)}))

(defn broadcast-sync!
  "Tell every connected client to re-fetch its view. A failed send closes the
   generator (adapter default on IOException), which unregisters it via the
   /updates on-close callback."
  []
  (let [sig (sync-signal)]
    (doseq [gen @clients]
      (try (d*/patch-signals! gen sig)
           (catch Exception _)))))

(defn close-all! []
  (doseq [gen @clients]
    (try (d*/close-sse! gen)
         (catch Exception _)))
  (reset! clients #{}))
