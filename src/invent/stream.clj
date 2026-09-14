(ns invent.stream
  "Fan-out of db changes to connected SSE clients. Each client gets a `_sync`
   signal patch and re-fetches /items with its own filter signals, so a
   broadcast never disturbs another device's search/filter view."
  (:require [clojure.data.json :as json]
            [starfederation.datastar.clojure.api :as d*]))

(defonce clients (atom {})) ; gen -> cid (per-page-load id from the cid signal)

(defn add-client! [gen cid]
  (swap! clients assoc gen cid))

(defn remove-client! [gen]
  (swap! clients dissoc gen))

(defn sync-signal
  "A fresh value every time so the client-side signal-patch event always fires."
  []
  (json/write-str {:_sync (System/currentTimeMillis)}))

(defn broadcast-sync!
  "Tell every connected client except the originator to re-fetch its view.
   The originator renders from its own mutation response; broadcasting to it
   too would race that response (a refetch with stale signals can land last
   and leave the view filtered by consumed input). A failed send closes the
   generator (adapter default on IOException), which unregisters it via the
   /updates on-close callback."
  [origin-cid]
  (let [sig (sync-signal)]
    (doseq [[gen cid] @clients]
      (when (or (nil? cid) (not= cid origin-cid))
        (try (d*/patch-signals! gen sig)
             (catch Exception _))))))

(defn close-all! []
  (doseq [gen (keys @clients)]
    (try (d*/close-sse! gen)
         (catch Exception _)))
  (reset! clients {}))
