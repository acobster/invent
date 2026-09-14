# Inventory app

These are the requirements for a personal/family inventory tracking web app written in Clojure.

- Runtime: run Docker in production, invoking `java ...` on the compiled jar in the CMD
- Database: use Datahike (https://github.com/replikativ/datahike) on a JDBC/SQLite backend
- Server: Use JVM Clojure on the backend.
- Testing: We won't be writing tests for the first phase of this project, as they mostly slow iteration. When we get to tests, use plain clojure.test unit tests for important functions.

## UI

The UI should be easy to use on a touchscreen e-ink tablet. Think: large buttons, clean lines, monochromatic.

It will look something like this:

```
ITEM NAME           QUANTITY
Pinto beans         [-][ 3 ][+]  [x]
Black beans         [-][ 1 ][+]  [x]
Sambal chili sauce  [-][ 2 ][+]  [x]

[ ADD ITEM ] [ SEARCH... ] [x]

LOW | OUT OF STOCK | COPY LIST
```

The main section of the UI is a table listing what the user has and their quantities. Each ITEM NAME cell is a text input. Items are sorted alphabetically by ITEM NAME.

Each number in the QUANTITY column appears in a form input. These are type=number, step=1, min=0, with increment and decrement buttons on either side. The x deletes the row (confirm before deleting).

The ADD ITEM button adds an item with the name of whatever is in the SEARCH box. ADD ITEM with nothing in SEARCH is a no-op. The new item is created with a default quantity of 1. However, you can write "xN" or "Nx" at the end to create it with a quantity of N.

Entering text in the SEARCH input immediately begins filtering by case-insensitive substring, with Levenshtein distance from ITEM NAME as a fallback. Debounce by 300ms. The [x] button to the right of the SEARCH box clears the search term.

LOW filters down to items with QUANTITY of 1 or less. OUT OF STOCK filters down to items with QUANTITY 0. Filtering down to zero items looks like:

```
no items found matching "salsa"

[ CLEAR FILTERS ]



[ ADD ITEM ] [ salsa ]

LOW | OUT OF STOCK | COPY LIST
```

Note that the action buttons/filters stick to the bottom. When active, LOW and OUT OF STOCK filters should be dotted-underlined. When either filter is active, clicking it again undoes it. The two filters are exclusive; when one is selected, the other is deactivate if active. CLEAR FILTERS does what it says.

COPY LIST shows a textarea in a modal with the current list of items (accounting for any applied filters) as its content. Only ITEM NAME values are present, with each name on its own line. The textarea is a workaround for the lack of Clipboard API in a non-secure context. The modal will look like this (note the CLOSE button):

```
LIST             [ CLOSE ]

+------------------------+
| Pinto beans            |
| Black beans            |
| Sambal                 |
+------------------------+
```

## DB schema

See src/invent/schema.clj. The base schema is extremely simple. An ITEM has a Name and a Quantity. That's it.

## Security

We don't need to worry about authentication here as this is a low-stakes application that will only run on a local home network. Do sensible validation on user input and take precautions to prevent privilege escalation and other reasonable measures.

The container will be run as non-root, with no shell-outs. Datahike is already resilient against SQL injection since it doesn't use strings.

## Architecture

Render plain HTML on the server using Hiccup. Use Datastar (https://data-star.dev/) SPARINGLY for progressively enhanced UI interactions.

Do not use React or any other client-side rendering library. Keep JavaScript light. Avoid dependencies and do not use ClojureScript. Use plain CSS, no pre-processor.

Use the following JVM libraries:
- http-kit
- Hiccup for rendering
- Compojure for routing (lighter than Reitit)
- replikativ/konserve-jdbc (newer, drop-in replacement for datahike-jdbc)
- xerial/sqlite-jdbc (lets Datahike/JDBC talk to SQLite)
- Datastar Clojure SDK

All edits are saved immediately (except deletions, which should await confirmation from the user). Increment/decrement QUANTITY does an optimistic PATCH to the server. Add does a POST. ITEM NAME saves (via PATCH) on blur and on Enter. Don't worry about concurrent writes.

However, we do want to handle multiple concurrent clients *reading* data. We want to be able to make an update on one device and have it show up passively on any other devices. To that end, set up a SSE stream on page load so that clients receive updates in (more or less) real time. We don't need hard latency guarantees, we just need eventual consistency. The main use-case is multiple *devices* automatically showing the latest items; multiple *users* using the application, adding/filtering, etc. is not a high priority. The stream connection should survive app restarts, so when disconnected from the stream, clients should poll to try to reconnect.

Names should be unique (enforced for case-sensitive at the db level, case-insensitive at application level). When uniqueness is violated, render an inline error with the row highlighted. For all other failures, show a general "unexpected error" message near the top of the screen.

## Deployment

Run as a non-root Docker container. The SQLite will need a persistent volume mounted at launch time.
