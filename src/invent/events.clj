(ns invent.events
  (:require [clojure.data.json :as json]
            [datahike.api :as d]
            [invent.db :as db]))

(defonce event-bus (atom {:subscriptions #{}}))

;; --- Lifecycle Management ---

(defn start-events! []
  "Initialize the event bus subsystem."
  (reset! event-bus {:subscriptions #{}})
  :ok)

(defn halt-events! []
  "Shutdown the event bus subsystem, notify all subscribers by closing connections."
  (doseq [gen (@event-bus :subscriptions)]
    (try
      (.close gen)
      (catch Exception _)))
  (reset! event-bus {:subscriptions #{}})
  :ok)

;; --- Subscription Management ---

(defn subscribe!
  "Add a new SSE generator channel to subscriptions.
   The gen parameter is the ResponseChannel passed in http-kit's on-open handler."
  [gen]
  (swap! event-bus update :subscriptions conj gen)
  (@event-bus :subscriptions))

(defn unsubscribe!
  "Remove an SSE generator channel from subscriptions."
  [gen]
  (swap! event-bus update :subscriptions disj gen)
  (@event-bus :subscriptions))

;; --- Event Broadcasting ---

(defn format-sse-message [type data]
  "Format an event as Server-Sent Events protocol message.
   SSE format:
     event: type
     data: json_payload
   
   Returns a string ready for writing to the ResponseChannel."
  (let [json-data (json/write-str data)
        msg (str "event: " type "\n" "data: " json-data "\n\n")]
    msg))

(defn broadcast-event!
  "Broadcast an event to all subscribed clients.
   The event should be a map with :type and :data keys.
   
   Example event: {:type \"update\" :data {:items [...]} 
   This will be sent as SSE protocol message."
  [{:keys [type data] :as event}]
  (let [msg (format-sse-message type data)]
    (doseq [gen (@event-bus :subscriptions)]
      (try
        (.write gen msg)
        (.flush gen)
        (catch Exception e
          (.println System/err (str "Failed to broadcast event to client: " e))
          ;; Remove the failed subscription
          (unsubscribe! gen))))))

(defn send-initial-snapshot!
  "Send an initial data snapshot to a specific SSE generator.
   This is called when a new SSE connection is opened."
  [gen]
  (let [items (db/items)
        event {:type "initial"
               :data {:items items}}
        msg (format-sse-message (:type event) (:data event))]
    (try
      (.write gen msg)
      (.flush gen)
      (catch Exception e
        (.println System/err (str "Failed to send initial snapshot: " e))))))

(defn broadcast-database-change!
  "After any database write, notify all subscribers with current items.
   This is called by db mutation functions after successful transactions."
  []
  (let [items (db/items)
        event {:type "update"
               :data {:items items}}
        msg (format-sse-message (:type event) (:data event))]
    (doseq [gen (@event-bus :subscriptions)]
      (try
        (.write gen msg)
        (.flush gen)
        (catch Exception e
          (.println System/err (str "Failed to broadcast database change: " e))
          (unsubscribe! gen))))))

;; --- Helpers ---

(defn get-subscription-count []
  "Return the current number of connected clients."
  (count (@event-bus :subscriptions)))
