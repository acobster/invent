# invent

Personal/family inventory tracker. Server-rendered Clojure (Hiccup + Compojure +
http-kit), [Datastar](https://data-star.dev/) for progressive enhancement,
Datahike on JDBC/SQLite for storage. See REQUIREMENTS.md for the full spec.

## Development

```sh
clojure -M:run
# http://localhost:8080  (DB_PATH and PORT env vars override the defaults:
# data/invent.db and 8080)
```

## Build & deploy

```sh
clojure -T:build uber          # -> target/invent.jar
java -jar target/invent.jar    # run it directly

docker build -t invent .
docker run -p 8080:8080 -v invent-data:/data invent
```

The SQLite database lives at `DB_PATH` (`/data/invent.db` in the container), so
mount a persistent volume at `/data`.
