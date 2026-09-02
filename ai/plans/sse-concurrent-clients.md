# SSE-Based Concurrent Reads Implementation Plan

## Overview
This document outlines the implementation plan for Server-Sent Events (SSE) support to enable real-time data synchronization across multiple client sessions.

## Requirements (from REQUIREMENTS.md)
- Set up an SSE stream on page load so clients receive updates in near real-time
- We need eventual consistency, not hard latency guarantees
- Stream connection should survive app restarts
- When disconnected, clients should poll to try to reconnect

## Current State Analysis

### Existing Infrastructure
1. **Datahike** - Provides database access via `@conn` atom in `invent.db`
2. **http-kit server** - Already used for handling HTTP requests; supports SSE natively
3. **integrant** - Used for lifecycle management of app components
4. **datastar http-kit adapter** - Handles Datastar's SSE-based interactions

### What's Missing
- A global event bus/stream to broadcast database changes to all connected clients
- Client-side code to connect to SSE and process incoming updates
- Mechanism to track and notify clients of data changes

## Implementation Steps

---

### Step 1: Create Event Bus Component (New: `invent/events.clj`)

**Purpose**: Manage event broadcasting and client subscriptions

#### Architecture Options:

**Option A: Simple Agent-based Event Bus**
```clojure
;; Use an agent to maintain:
;; - subscriptions: #{sse-generators}
;; - last-tx-id: Long  (Datahike tracks transaction IDs)
```

**Option B: Datahike Change Notifier** (Recommended)
- Use Datahike's `watch` functionality if available
- Or poll using transaction history

#### Required Functions:
```clojure
(ns invent.events)

(defonce event-bus (atom {:subscriptions #{} :last-tx 0}))

;; Lifecycle management
(start-events!)
(halt-events!)

;; Subscription management
(subscribe! [gen])     ; Add a new SSE generator to subscriptions
(unsubscribe! [gen])   ; Remove on disconnect

;; Event broadcasting
(broadcast-event! [{:keys [type data]}])
```

---

### Step 2: Hook into Database Transactions

**Purpose**: Detect when data changes occur and broadcast to subscribers

#### Approach A: Wrap Datahike transact calls
```clojure
(ns invent.db)

(defn transact-with-broadcast! [tx-data]
  (d/transact @conn {:tx-data tx-data})
  ;; Get new transaction ID and broadcast!
  (broadcast-db-change!))
```

#### Approach B: Periodic Polling with Datahike History
```clojure
;; Run a background process that:
1. Gets current max transaction ID from Datahike
2. Compares to last-seen ID
3. If changed, broadcasts update event and updates last-seen ID

(defn start-poller! []
  (future
    (while true
      (Thread/sleep 500) ; poll every 500ms
      (check-and-broadcast!))))
```

**Recommendation**: Start with Approach B for simplicity and eventual consistency goals.

#### Required Functions:
```clojure
(defn start-change-poller!
  "Starts background task to poll for database changes"
  [])

(defn stop-change-poller!
  "Stops the change polling task"
  [])
```

---

### Step 3: Create SSE Endpoint (New Route)

**Purpose**: Establish SSE connection from clients

#### Routes Added:
```clojure
;; GET /events - Server-Sent Events stream
(GET "/events" req (sse-events req))
```

#### Implementation:
```clojure
(ns invent.routes)

(defn sse-events [req]
  "Returns SSE response that broadcasts database updates"
  (d*hk/->sse-response
   req
   {d*hk/on-open
    (fn [gen]
      ;; Subscribe this connection to the event bus
      (events/subscribe! gen)
      
      (try
        ;; Send initial data snapshot as first message
        (send-initial-snapshot gen)
        
        ;; Keep connection open - events arrive via broadcast
        ;; Connection closes when client disconnects or app restarts
        (catch Throwable t
          (.println System/err (str "SSE error: " (.getMessage t)))
          (finally
            (events/unsubscribe! gen))))))})

(defn send-initial-snapshot [gen]
  "Send current items and any pending updates"
  (let [items (db/items)]
    (events/broadcast-event!
     {:type "initial"
      :data {:items items}})))
```

---

### Step 4: Client-Side SSE Handler

**Purpose**: Connect to SSE stream, process incoming events, update UI

#### Implementation Location:
Add JavaScript to `resources/public/js/datastar.js` or separate SSE file

#### Required Features:

1. **SSE Connection Management**
```javascript
class EventSourceManager {
  constructor() {
    this.eventSource = null;
    this.reconnectDelay = 1000; // Start at 1 second
    this.maxReconnectDelay = 30000; // Cap at 30 seconds
  }

  connect() {
    const es = new EventSource('/events');
    
    es.onmessage = (e) => this.handleMessage(e);
    es.onerror = () => this.handleError();
    
    this.eventSource = es;
  }

  handleMessage(event) {
    const data = JSON.parse(event.data);
    switch(data.type) {
      case 'initial':
        this.updateUIWithItems(data.data.items);
        break;
      case 'update':
        // Re-render items with updated data
        this.updateUIWithItems(data.data.items);
        break;
    }
  }

  handleError() {
    // Schedule reconnection with exponential backoff
    setTimeout(() => this.connect(), this.reconnectDelay);
    if (this.reconnectDelay < this.maxReconnectDelay) {
      this.reconnectDelay *= 2; // Exponential backoff
    }
  }

  updateUIWithItems(items) {
    // Use Datastar to patch items into DOM
    // Could trigger Datastar's @get('/items') or directly update signals
  }

  disconnect() {
    if (this.eventSource) {
      this.eventSource.close();
      this.eventSource = null;
    }
  }

  reconnectRequired() {
    // Returns true if SSE is disconnected and should try to reconnect
    return !this.eventSource || 
           this.eventSource.readyState !== EventSource.OPEN;
  }
}

// Global instance
window.inventoryEvents = new EventSourceManager();
```

2. **Auto-reconnect on Page Load**
```javascript
document.addEventListener('DOMContentLoaded', () => {
  window.inventoryEvents.connect();
});
```

3. **Integrate with Existing Datastar Signals**
- Update `$items` signal when incoming data arrives
- Trigger Datastar's `@patch('/items')` to refresh UI

---

### Step 5: Modify Transaction Functions

**Purpose**: Broadcast updates after database modifications

#### Changes Required in `invent/db.clj`:

```clojure
(defn create-item! [name quantity]
  (let [n (validate-name name)]
    (assert-unique! n)
    (d/transact @conn {:tx-data [{:item/name n
                                  :item/quantity (clamp-quantity quantity)}]})
    ;; Trigger broadcast after successful transaction
    (broadcast-database-change!)))

;; Similar changes for:
;; - rename-item!
;; - set-quantity!
;; - delete-item!
```

#### Broadcast Function:
```clojure
(defn broadcast-database-change! []
  "After any database write, notify all subscribers"
  (let [items (db/items)]
    (events/broadcast-event!
     {:type "update"
      :data {:items items}})))
```

---

### Step 6: Integrate with Integrant Lifecycle

**Changes in `invent/main.clj`**:

```clojure
(defn config []
  {:invent/db {}
   :invent/events {}  ; NEW
   :invent/server {:port (Integer/parseInt (or (System/getenv "PORT") "8080"))
                   :db (ig/ref :invent/db)}})

(defmethod ig/init-key :invent/events [_ _]
  (events/start-events!)
  (events/start-change-poller!))

(defmethod ig/halt-key! :invent/events [_ _]
  (events/stop-change-poller!)
  (events/halt-events!))
```

---

### Step 7: Handle Reconnection Logic

#### Client-Side Considerations:

**When page reloads**: SSE connection is lost, then reconnects. The initial `type: "initial"` event provides fresh data snapshot.

**When server restarts**: Same as above - client reconnects and receives full state refresh.

**Eventual Consistency Pattern**:
- Clients always trust the UI shows current state
- incoming updates replace local items list entirely
- Optimistic updates (button clicks) happen before server confirmation
- When update comes from SSE, it may show slightly different state than optimistic UI - this is expected and handles eventual consistency

---

## Technical Decisions & Tradeoffs

### 1. Polling vs Watch-based Approach
**Chosen**: Polling with configurable interval (500ms default)

**Rationale**:
- Simpler to implement initially
- Datahike's watch API may not be stable or available
- 500ms poll interval provides acceptable latency for this use case
- Can upgrade to native watchers later if needed

### 2. Full vs Incremental Updates
**Chosen**: Send full items list on every event

**Rationale**:
- Simpler client logic (no delta calculations)
- Items list is small (<100 items expected)
- Reduces bugs from partial updates
- Can optimize later if performance issues arise

### 3. SSE vs WebSocket
**Chosen**: SSE (Server-Sent Events)

**Rationale**:
- Unidirectional (server to client) fits use case well
- Native browser support via EventSource API
- Simpler connection management than WebSockets
- Works with http-kit's built-in SSE support

### 4. Connection Survival Strategy
**Chosen**: Client-side reconnection with exponential backoff

**Rationale**:
- App restarts don't break client functionality
- Network interruptions handled gracefully
- Exponential backoff prevents server flooding on reconnect storms

---

## Implementation Order (Priority)

1. **Create `invent/events.clj`** - Event bus infrastructure
2. **Add change poller in `invent/db.clj`** - Detect and broadcast changes
3. **Add `/events` route in `invent/routes.clj`** - SSE endpoint
4. **Client-side JavaScript** - Add SSE connection and handler
5. **Wire events into Integrant lifecycle** - Start/stop properly
6. **Add tests** (Phase 2 per REQUIREMENTS.md) - Verify behavior

---

## Testing Strategy

### Manual Test Cases:
1. Open two browser tabs to the app
2. Add item in tab A → verify shows immediately in tab B
3. Modify quantity in tab A → verify updates in tab B
4. Restart server → test reconnection works
5. Close one tab while other makes changes → verify tab B gets updates

### Performance Considerations:
- Monitor event bus memory usage with many simultaneous connections
- Test with 10+ concurrent clients to verify scalability
- Adjust polling interval based on observed latency requirements

---

## Future Enhancements

1. **Message batching**: Combine multiple rapid changes into single broadcast
2. **Delta updates**: Send only changed items, not full list
3. **Client-side caching**: Cache locally between SSE disconnections
4. **Compression**: Enable gzip compression for large item lists
5. **Health monitoring**: Add metrics for active connections, event frequency

---

## Files to Create/Modify

### New Files:
- `src/invent/events.clj` - Event bus and broadcast logic
- `resources/public/js/sse.js` or modify existing JS file - Client SSE handler

### Modified Files:
- `src/invent/db.clj` - Add broadcast calls after transactions
- `src/invent/routes.clj` - Add `/events` route
- `src/invent/main.clj` - Wire events into Integrant lifecycle

---

## Configuration

Consider adding environment variable for poll interval:
```
DB_EVENT_POLL_MS=500  ; Default 500ms, adjust based on needs
```
