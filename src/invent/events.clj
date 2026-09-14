(ns invent.events
  "Global SSE event bus. Every connected client parks an open datastar
   generator here; database writes push a freshly rendered #items region to
   all of them."
  (:require [invent.db :as db]
            [invent.ui :as ui]
            [starfederation.datastar.clojure.api :as d*]))

(defonce ^:private subscriptions (atom #{}))

;; --- Lifecycle ---

(defn start-events! []
  (reset! subscriptions #{})
  :ok)

(defn halt-events!
  "Close every open stream. reset-vals! so a subscribe! racing with shutdown
   can't leave a generator open but unreachable."
  []
  (doseq [gen (first (reset-vals! subscriptions #{}))]
    (try (d*/close-sse! gen)
         (catch Throwable _)))
  :ok)

;; --- Subscription management ---

(defn subscribe! [gen]
  (swap! subscriptions conj gen)
  nil)

(defn unsubscribe! [gen]
  (swap! subscriptions disj gen)
  nil)

(defn subscription-count []
  (count @subscriptions))

;; --- Broadcasting ---

(defn broadcast!
  "Apply f to every subscribed generator, dropping the ones that are gone.
   The datastar generator swallows send failures and returns false rather
   than throwing, so a falsey return is the signal to prune. The stream's
   on-close handler is the authoritative unsubscribe; this is a backstop for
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

(defn items-html
  "The #items region with no search or filter applied. Broadcasts are rendered
   once and shared by every client, so a client with an active q/flt has its
   view replaced by the unfiltered list on the next write."
  []
  (ui/render (ui/items-region (db/items) {} false)))

(defn send-snapshot!
  "Push the current items to one client, for use when its stream opens."
  [gen]
  (d*/patch-elements! gen (items-html)))

(defn broadcast-database-change!
  "After any database write, patch the current items into every open client.
   Rendered once for all subscribers."
  []
  (let [html (items-html)]
    (broadcast! #(d*/patch-elements! % html))))
