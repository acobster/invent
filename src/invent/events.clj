(ns invent.events
  "Notification fanout for the SSE streams. Deliberately knows nothing about
   items, HTML or the database: a client's view depends on its own $q/$flt
   signals, which only that client knows, so the server announces that data
   moved and each client re-fetches /items for itself."
  (:require [clojure.data.json :as json]
            [starfederation.datastar.clojure.api :as d*])
  (:import [java.util.concurrent Executors ScheduledExecutorService TimeUnit]))

(def heartbeat-seconds 10)

(defonce ^:private subscriptions (atom #{}))
(defonce ^:private revision (atom 0))
(defonce ^:private heartbeat (atom nil))

;; --- Subscription management ---

(defn subscribe! [gen]
  (swap! subscriptions conj gen)
  nil)

(defn unsubscribe! [gen]
  (swap! subscriptions disj gen)
  nil)

(defn subscription-count []
  (count @subscriptions))

;; --- Fanout ---

(defn- broadcast!
  "Apply f to every subscribed generator, dropping the ones that are gone.
   A datastar generator swallows send failures and returns false rather than
   throwing, so a falsey return is the signal to prune. The stream's on-close
   handler is the authoritative unsubscribe; this is the backstop for
   connections that die between broadcasts."
  [f]
  (doseq [gen @subscriptions]
    (when-not (try (f gen)
                   (catch Throwable t
                     (.println System/err
                               (str "SSE broadcast failed, dropping client: "
                                    (.getMessage t)))
                     false))
      (unsubscribe! gen))))

(defn- broadcast-signals! [m]
  (broadcast! #(d*/patch-signals! % (json/write-str m))))

;; --- Public API ---

(defn notify-change!
  "Tell every client the data moved. They decide what to re-fetch."
  []
  (broadcast-signals! {:_rev (swap! revision inc)}))

(defn send-hello!
  "Sent to one client as its stream opens: the current revision plus a
   liveness token. If the client's _rev differs from ours it resyncs itself."
  [gen]
  (d*/patch-signals! gen (json/write-str {:_rev @revision :_up true})))

;; --- Lifecycle ---

(defn start-events! []
  (reset! subscriptions #{})
  ;; Seed from the clock so a restart always yields a revision no client has
  ;; seen; that is what makes every reconnect resync after the server comes
  ;; back up.
  (reset! revision (System/currentTimeMillis))
  (let [exec (Executors/newSingleThreadScheduledExecutor)]
    (.scheduleAtFixedRate exec
                          #(try (broadcast-signals! {:_up true})
                                (catch Throwable _ nil))
                          heartbeat-seconds
                          heartbeat-seconds
                          TimeUnit/SECONDS)
    (reset! heartbeat exec))
  :ok)

(defn halt-events! []
  (when-let [^ScheduledExecutorService exec @heartbeat]
    (.shutdownNow exec)
    (reset! heartbeat nil))
  ;; reset-vals! so a subscribe! racing with shutdown can't leave a generator
  ;; open but unreachable
  (doseq [gen (first (reset-vals! subscriptions #{}))]
    (try (d*/close-sse! gen)
         (catch Throwable _)))
  :ok)
