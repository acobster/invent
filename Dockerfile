FROM clojure:1.12-openjdk-17-debian AS builder

WORKDIR /build

COPY project.clj .
RUN clojure -A:dep-test -Dclojure.main.report=no-color -M:dev:

COPY src ./src
RUN clojure -A:uberjar

FROM debian:bookworm-slim

RUN apt-get update && apt-get install -y --no-install-recommends \
    openjdk-17-jre-headless \
    && rm -rf /var/lib/apt/lists/*

WORKDIR /app

COPY --from=builder /build/target/invent-0.1.0-SNAPSHOT-standalone.jar /app/app.jar

# Create non-root user
RUN groupadd -r appgroup && useradd -r -g appgroup appuser
RUN mkdir -p /data && chown -R appuser:appgroup /data

USER appuser

EXPOSE 3000

CMD ["java", "-jar", "app.jar"]
