# Concurrent clients via SSE broadcast

Requirement (REQUIREMENTS.md): updates on one device show up passively on other
devices. SSE stream on page load; eventual consistency; clients poll to
reconnect after disconnects/app restarts. Concurrent writes out of scope.

## Approach

Broadcast a *signal*, not HTML. Each client re-fetches `/items` with its own
`q`/`flt` signals, so a broadcast never stomps another device's filter/search
view, and we reuse the existing render path unchanged.

1. **`invent.stream`** (new ns)
   - `clients` atom (set of open SSE generators).
   - `add-client!` / `remove-client!` / `close-all!`.
   - `broadcast-sync!`: `patch-signals!` of `{_sync: <timestamp-ms>}` to every
     client; drop clients whose send throws. `_`-prefixed signals are local in
     datastar (never sent back in requests).

2. **`GET /updates`** (routes)
   - Long-lived `->sse-response`: `on-open` registers the generator and sends
     one initial `_sync` so a (re)connecting client catches up on anything it
     missed while disconnected; `on-close` unregisters. Never closed by us
     except at shutdown.

3. **Client wiring** (ui/page, two elements — separate on purpose: datastar
   allows one in-flight fetch per element, so the refetch must not share an
   element with the held-open stream)
   - `#updates`: `data-on:load` → `@get('/updates')`;
     `data-on:datastar-fetch` (auto document-level) → when `evt.detail.el` is
     this element and type is `finished`/`retries-failed`, `setTimeout` a new
     `@get('/updates')`. Built-in retry handles mid-stream errors with backoff;
     this handler makes reconnection indefinite (poll every ~2s) and covers
     clean closes (app restart).
   - `#sync`: `data-on:datastar-signal-patch` → if `evt.detail._sync`,
     `@get('/items')`. Local signal changes (typing in search etc.) don't carry
     `_sync`, so they don't trigger refetches.
   - Wake-up reload: `data-on:visibilitychange__window` → when
     `document.visibilityState === 'visible'`, `window.location.reload()`.
     Covers silently-dead connections after device sleep (e-ink tablet):
     reload refreshes both the data and the stream. No heartbeat needed.

4. **Broadcast trigger** (routes)
   - ~~`d/listen` on the datahike conn~~ REVISED: broadcasting to the
     originator raced its own mutation response — the `_sync` went out during
     the transaction, before the response cleared `q`, so the originating
     window refetched with stale signals and rendered a filtered list.
   - Instead: each page load gets a server-rendered `cid` signal (uuid);
     `/updates` registers the connection under its cid; mutation handlers
     call `broadcast-sync!` explicitly after a successful write, passing
     their request's cid, and the broadcast skips that client. Explicit
     calls also avoid datahike's listener thread (no dynamic-binding games).
   - `:invent/db` halt: `stream/close-all!` so http-kit's stop doesn't wait
     on open channels.

## Known limitations (accepted)

- Dead clients linger in the atom until the next broadcast's failed send
  cleans them up.
- Refocusing the page mid-edit reloads and discards a half-typed new-item
  row. Acceptable for the single-user glanceable-list usage pattern.

## Testing

REPL (clojure-mcp) + curl against a server on a spare port (8181), leaving
8080 for hand-testing: open `/updates` with curl, transact, assert the
`_sync` patch arrives; restart system, assert curl sees EOF (reconnect
behavior itself is client-side, hand-verified).
