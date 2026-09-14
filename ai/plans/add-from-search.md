# ADD ITEM from the SEARCH box

Requirement change (REQUIREMENTS.md): ADD ITEM creates an item named from the
SEARCH box instead of inserting an editable blank row. Empty SEARCH = no-op.
Default quantity 1; a trailing "xN" or "Nx" token sets quantity N.
Decision (Coby): on successful add, clear the search and show the full list.

## Changes

1. **Parsing** (routes, private `parse-new-item`)
   - `"salsa x3"` / `"salsa 3x"` → `["salsa" 3]`; anything else → `[input 1]`.
   - Suffix must be its own trailing token (whitespace-separated), so
     `"x3"` alone is just an item named "x3". Digits capped (\d{1,9}) so
     parsing can't overflow.

2. **`create-item` handler** (routes)
   - Reads the `q` signal. Blank → no-op response.
   - Success → `patch-signals {q: ""}` + re-render items unfiltered
     (keeping `flt` as-is).
   - Duplicate → set search to the *parsed name* (so the conflicting row is
     definitely visible even if the raw input filtered it out), re-render,
     then patch that row with the inline error, per the requirements'
     "inline error with the row highlighted". Needs `db/item-by-name`
     (case-insensitive lookup).
   - Other :invalid (e.g. name too long) → flash.

3. **Removals**: `GET /items/new-row` route + `add-row` handler,
   `ui/new-row`, `ui/new-row-error`, the `new-row?` flag threaded through
   `items-region` / `patch-items!`, and the `newName` signal.

4. **ADD button + Enter** (ui): the actions bar becomes a form with
   `data-on:submit="$q.trim() && @post('/items')"` and ADD as the submit
   button, so Enter in the search box and clicking ADD share one handler
   (datastar auto-prevents native form submission). The submit fetch hangs
   off the form element, not the search input — keeps it clear of the
   search input's own debounced @get (one in-flight fetch per element).
   Known micro-race (accepted): a debounced search @get that fires in the
   few ms between Enter and the POST response applying can render a list
   filtered by the consumed text; self-heals on any interaction.

## Testing

REPL: eval `parse-new-item` cases; restart server; curl POST /items with
q signals (create with suffix, duplicate, blank no-op); verify db state and
patched SSE output; clean up test items.
