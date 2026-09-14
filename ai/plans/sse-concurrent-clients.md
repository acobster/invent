# SSE-Based Concurrent Reads Implementation Plan

## Overview

Server-Sent Events so that a change made on one device shows up passively on
every other device.

## Requirements (from REQUIREMENTS.md, "Architecture")

- Set up an SSE stream on page load so clients receive updates in near real-time
- Eventual consistency, not hard latency guarantees
- The stream connection should survive app restarts
- When disconnected, clients should poll to try to reconnect
- Use Datastar **sparingly**; keep JavaScript light; no new dependencies

That last one is a design constraint, not a footnote. The target is **zero
lines of hand-written JavaScript**.

## Current State Analysis

### Existing Infrastructure
1. **Datahike** — database access via the `@conn` atom in `invent.db`
2. **http-kit** — already serving; supports SSE natively
3. **integrant** — lifecycle management
4. **Datastar http-kit adapter** — `->sse-response`, generators, patch helpers
5. **`GET /items`** — already re-renders the `#items` region *using the
   requesting client's own `$q`/`$flt` signals*. This endpoint is the pivot the
   whole design turns on.

---

## The core design decision

The obvious design — "on a write, render the item list and push the HTML to
everyone" — does not work here, and it's worth being explicit about why before
the steps.

Each client's view is a function of **(database state, that client's `$q` and
`$flt` signals)**. Those signals live in the browser and change as the user
types. A broadcast originating inside client A's request has no idea what
client B is currently searching for. So pushing rendered HTML to everyone means
picking *one* rendering, and every client whose filter disagrees with it gets
their view silently replaced by the wrong list.

The fix is to stop pushing state and start pushing **notifications**:

> The server broadcasts "the data changed, revision N". Each client responds by
> calling `@get('/items')` — which already renders correctly for that client,
> because the request carries that client's signals.

This costs one extra round trip per client per change, which is irrelevant at
this scale, and buys three things:

1. **Correct per-client filtering.** Nobody's search gets clobbered.
2. **No new rendering code.** `/items` is reused verbatim.
3. **A dependency-free event bus.** The bus no longer needs `invent.db` or
   `invent.ui` — it just fans out. That in turn removes the dependency cycle
   that blocked putting the notify call in `db.clj` (see Step 2).

### Resulting namespace layering

```
invent.events   -> (datastar api only)      pure fanout + heartbeat
invent.db       -> invent.events            notifies after each transact
invent.ui       -> (nothing internal)
invent.routes   -> invent.db, invent.events, invent.ui
invent.main     -> integrant wiring
```

No cycles; `events` sits at the bottom of the graph.

### Datastar facts this design relies on

All verified against the bundled `resources/public/js/datastar.js`, not assumed:

| Capability | Evidence in the bundle |
|---|---|
| `data-on-signal-patch` exists | plugin `name:"on-signal-patch"` |
| It can fire on *one* signal only | companion attribute `data-on-signal-patch-filter`, taking `{include, exclude}` regexes |
| It won't self-trigger | plugin holds a reentrancy guard around the handler |
| `data-on-interval__duration.20s` | plugin `on-interval` reads the `duration` modifier (default 1000ms) |
| SSE auto-retries with backoff | `retry:"auto"`, `retryInterval:1000`, `retryScaler:2`, `retryMaxWait:30000`, `retryMaxCount:10` |
| Signals named `_foo` stay client-side | default outgoing `filterSignals` is `exclude: /(^\|\.)_/` |

Two consequences worth internalizing:

- **Datastar already implements the exponential-backoff reconnect** the old
  plan hand-wrote (1s, doubling, capped at 30s). We do not write that code.
  Its only gap is `retryMaxCount: 10` — roughly three minutes — after which it
  gives up. Step 4 covers that gap with a watchdog.
- **Signals prefixed with `_` are never sent to the server**, so the
  bookkeeping signals below cost nothing on every subsequent request.

---

## Implementation Steps

---

### Step 1: Event bus — `invent/events.clj`

**Status: implemented, needs revising to drop the `db`/`ui` dependencies.**

Pure fanout. No knowledge of items, HTML, or the database.

```clojure
(ns invent.events
  (:require [clojure.data.json :as json]
            [starfederation.datastar.clojure.api :as d*])
  (:import [java.util.concurrent Executors TimeUnit]))

(defonce ^:private subscriptions (atom #{}))
(defonce ^:private revision (atom 0))
(defonce ^:private heartbeat (atom nil))

;; --- Subscriptions ---

(defn subscribe!   [gen] (swap! subscriptions conj gen) nil)
(defn unsubscribe! [gen] (swap! subscriptions disj gen) nil)
(defn subscription-count [] (count @subscriptions))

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
                   (catch Throwable _ false))
      (unsubscribe! gen))))

(defn- broadcast-signals! [m]
  (broadcast! #(d*/patch-signals! % (json/write-str m))))

;; --- Public API ---

(defn notify-change!
  "Tell every client the data moved. They decide what to re-fetch."
  []
  (broadcast-signals! {:_rev (swap! revision inc)}))

(defn send-hello!
  "Sent to one client as its stream opens: current revision plus a liveness
   token. If the client's _rev differs from ours it will resync itself."
  [gen]
  (d*/patch-signals! gen (json/write-str {:_rev @revision :_up true})))

;; --- Lifecycle ---

(defn start-events! []
  (reset! subscriptions #{})
  ;; Seed from the clock so a server restart always yields a revision the
  ;; clients have not seen, which makes every reconnect resync. This is what
  ;; satisfies "the stream should survive app restarts".
  (reset! revision (System/currentTimeMillis))
  (let [exec (Executors/newSingleThreadScheduledExecutor)]
    (.scheduleAtFixedRate exec
                          #(try (broadcast-signals! {:_up true})
                                (catch Throwable _ nil))
                          10 10 TimeUnit/SECONDS)
    (reset! heartbeat exec))
  :ok)

(defn halt-events! []
  (when-let [^java.util.concurrent.ExecutorService exec @heartbeat]
    (.shutdownNow exec)
    (reset! heartbeat nil))
  ;; reset-vals! so a subscribe! racing with shutdown can't leave a generator
  ;; open but unreachable
  (doseq [gen (first (reset-vals! subscriptions #{}))]
    (try (d*/close-sse! gen) (catch Throwable _)))
  :ok)
```

The 10-second heartbeat earns its place three times over: it drives the
client-side watchdog in Step 4, it keeps idle SSE connections from being
reaped by proxies, and — because http-kit only discovers a dead peer on
write — it is what actually prunes disconnected clients from the set.

---

### Step 2: Notify on write — `invent/db.clj`

Now that `events` depends on nothing internal, the notify call can live at the
single choke point where data actually changes, with no cycle. Add it to each
mutation, after a successful transact:

```clojure
(defn create-item! [name quantity]
  (let [n (validate-name name)]
    (assert-unique! n)
    (d/transact @conn {:tx-data [{:item/name n
                                  :item/quantity (clamp-quantity quantity)}]})
    (events/notify-change!)))
```

Same for `rename-item!`, `set-quantity!`, `delete-item!`. Validation failures
throw before the transact, so a failed write never notifies.

**Also remove the four existing `events/broadcast-database-change!` calls from
`routes.clj`** — they are superseded by this, and leaving both in place would
double-notify.

Putting this in `db.clj` rather than in each handler means a future mutation
cannot forget to announce itself.

---

### Step 3: The stream endpoint — `invent/routes.clj`

```clojure
(defn sse-events
  "Long-lived notification stream. Subscribes for the life of the connection
   and then stays open; all traffic after the hello is broadcast-driven."
  [req]
  (d*hk/->sse-response
   req
   {d*hk/on-open
    (fn [gen]
      (events/subscribe! gen)
      (events/send-hello! gen))

    d*hk/on-close
    (fn [gen _status]
      (events/unsubscribe! gen))}))
```

Route: `(GET "/events" req (sse-events req))`

Two mistakes to avoid here, both of which the previous draft made:

- **Don't reuse the existing `sse` helper.** It closes the generator in a
  `finally`, which is correct for request/response endpoints and fatal for a
  stream that must stay open.
- **Don't unsubscribe in a `try`/`finally` inside `on-open`.** `on-open`
  returns as soon as the hello is sent, so the subscription would be dropped
  immediately and the client would never receive a single broadcast.
  `on-close` is the authoritative hook; the adapter calls it with
  `(gen status-code)`.

Note this endpoint sends no HTML and reads no items. It is pure plumbing.

---

### Step 4: Client wiring — `invent/ui.clj`

No new JavaScript file, and no changes to `datastar.js`. The entire client is
five attributes on `<body>`:

```clojure
[:body {"data-signals" "{q: '', flt: '', _rev: 0, _up: false}"
        "data-on-load" "@get('/events')"
        "data-on-signal-patch" "@get('/items')"
        "data-on-signal-patch-filter" "{include: /^_rev$/}"
        "data-on-interval__duration.20s" "$_up ? ($_up = false) : @get('/events')"}]
```

Line by line:

- **`data-on-load`** opens the stream on page load. Requirement satisfied
  directly.
- **`data-on-signal-patch` + `-filter`** re-fetch the item list, but *only*
  when `_rev` changes. The filter is what makes this safe: without it, every
  optimistic local signal write (`$qty3++`) would trigger a refetch, and the
  refetch's own patches would trigger another — an infinite loop. Scoping to
  `_rev` means only a server notification can start a refresh.
- **`data-on-interval`** is the reconnect watchdog, and it is a token bucket,
  not a poll of the server. Each tick either consumes the liveness token the
  heartbeat set (`$_up = false`) or, finding none, concludes the stream is
  dead and re-opens it. Detection latency is at most 20s against a 10s
  heartbeat, comfortably inside "eventual consistency".

Together these cover the reconnect requirement in layers: Datastar's own
backoff handles the first ~3 minutes of an outage, and the watchdog keeps
retrying indefinitely after Datastar has given up — which is the case that a
long restart or a laptop resuming from sleep actually hits.

#### Optional refinement: don't clobber an in-progress edit

Any design that re-renders the whole `#items` region can overwrite a row the
user is typing in. If that turns out to be annoying in practice, guard the
refresh:

```clojure
"data-on-signal-patch" "document.activeElement?.tagName !== 'INPUT' && @get('/items')"
```

The user then lags one update behind until they blur, which is a fair trade and
still eventually consistent. Recommend shipping without this first and adding
it only if the problem shows up — two people editing the same list at the same
second is rare in a family inventory app.

---

### Step 5: Integrant wiring — `invent/main.clj`

The `:invent/events` component already exists. Two ordering fixes:

```clojure
(defn config []
  {:invent/events {}
   :invent/db     {:events (ig/ref :invent/events)}
   :invent/server {:port   (Integer/parseInt (or (System/getenv "PORT") "8080"))
                   :db     (ig/ref :invent/db)
                   :events (ig/ref :invent/events)}})
```

The refs exist for *ordering*, not for the values. Integrant halts in reverse
dependency order, so this guarantees the server stops accepting connections
before the bus closes the streams out from under it, and that the bus is
running before any mutation can try to notify.

---

### Step 6: Reconnection semantics

What happens in each case, given the above:

| Event | Behavior |
|---|---|
| Page load | `data-on-load` opens the stream; server-rendered HTML is already current, `_rev` matches, so no redundant refetch |
| Another client writes | `_rev` bumps → filtered signal-patch fires → `@get('/items')` renders with *this* client's filters |
| Server restart | Datastar reconnects on its own backoff. `revision` was reseeded from the clock, so the hello carries an unseen `_rev` → every client resyncs automatically |
| Outage > ~3 min | Datastar exhausts `retryMaxCount` and stops; the 20s watchdog notices the missing heartbeat and re-opens the stream, and keeps doing so indefinitely |
| Client closes tab | `on-close` unsubscribes; the heartbeat prunes anything that slips through |
| Write fails validation | Throws before transact, so no notification is sent |

**Known, benign redundancy:** the client that made the write receives its own
notification and re-fetches, on top of the `patch-items!` it already got in its
response. It is idempotent and cheap. Suppressing it would require
request-scoped identity on the bus, which is not worth the complexity at this
scale.

---

## What this replaces

The previous draft of this plan specified, and this revision deliberately drops:

- **A JSON event protocol** (`{:type "initial"|"update" :data {...}}`) — nothing
  consumes JSON anymore; the bus sends one signal.
- **A hand-written `EventSourceManager` class** with manual `EventSource`
  handling and hand-rolled exponential backoff — Datastar ships all of this,
  and hand-writing it contradicts "keep JavaScript light".
- **`broadcast-event!` / `send-initial-snapshot` / `format-sse-message`** —
  raw SSE framing written against `.write`/`.flush`, which the datastar
  generator does not implement.
- **Broadcasting rendered HTML** — the filter-clobber problem described at the
  top.

---

## Files to Create/Modify

| File | Change |
|---|---|
| `src/invent/events.clj` | Revise: drop `db`/`ui` deps, add revision + heartbeat |
| `src/invent/db.clj` | Add `events/notify-change!` to the four mutations |
| `src/invent/routes.clj` | Add `sse-events` + `GET /events`; **remove** the four existing broadcast calls |
| `src/invent/ui.clj` | Five attributes on `<body>` |
| `src/invent/main.clj` | Integrant refs for shutdown ordering |

No new JavaScript file. No new dependencies.

---

## Testing Strategy

Per REQUIREMENTS.md, no automated tests this phase. Manual cases:

1. Two tabs open; add an item in A → appears in B within a second.
2. Change a quantity in A → updates in B.
3. **Filter isolation:** type a search in B that excludes the item A is about
   to add, then add it in A. B's filtered view must stay filtered. This is the
   case the old design got wrong.
4. Restart the server → both tabs recover on their own and show current data.
5. Kill the server, wait five minutes, restart → tabs still recover, via the
   watchdog rather than Datastar's backoff.
6. Close one tab while the other writes → no errors; `subscription-count`
   drops to 1.
