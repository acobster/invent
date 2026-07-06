# Inventory app

These are the requirements for a personal/family inventory tracking web app written in Clojure.

- Runtime: run Docker in production, invoking `java ...` on the compiled jar in the CMD
- Database: use Datahike (https://github.com/replikativ/datahike) on a JDBC/SQLite backend
- Server: Use JVM Clojure on the backend.
- Architecture: Render plain HTML on the server using Hiccup. Use Datastar (https://data-star.dev/) SPARINGLY for progressively enhanced UI interactions. Do not use React or any other client-side rendering library. Avoid JavaScript and ClojureScript. Use plain CSS, no pre-processor.
- Testing: We won't be writing tests for the first phase of this project, as they mostly slow iteration. When we get to tests, use plain clojure.test unit tests for important functions.

## UI

The UI should be easy to use on a touchscreen e-ink tablet. Think: large buttons, clean lines, monochromatic.

It will look something like this:

```
ITEM NAME           QUANTITY
Pinto beans         [-][ 3 ][+]  [x]
Black beans         [-][ 1 ][+]  [x]
Sambal chili sauce  [-][ 2 ][+]  [x]

[ ADD ITEM ] [ SEARCH... ]

LOW | OUT OF STOCK | COPY LIST
```

The main section of the UI is a table listing what the user has and their quantities. Each ITEM NAME cell is a text input.

Each number in the QUANTITY column appears in a form input. These are type=numeric, min=0, with increment and decrement buttons on either side. The x deletes the row (confirm before deleting).

The ADD ITEM button adds a row for the user to fill in. Entering text in the SEARCH input immediately begins filtering by Levenshtein distance from ITEM NAME (debounce by 300ms).

LOW filters down to items with QUANTITY of 1 or less. OUT OF STOCK filters down to items with QUANTITY 0.

COPY LIST copies the current list of items (accounting for any applied filters) to the clipboard as plain text. Only ITEM NAME values are copied, with each name on its own line.

## DB schema

See src/invent/schema.cljc. The base schema is extremely simple. An ITEM has a Name and a Quantity. That's it.

## Security

We don't need to worry about authentication here as this is a low-stakes application that will only run on a local home network. Do sensible validation on user input and take precautions to prevent privilege escalation and other reasonable measures.

