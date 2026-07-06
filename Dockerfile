FROM clojure:temurin-21-tools-deps-bookworm-slim AS build
WORKDIR /app
COPY deps.edn build.clj ./
RUN clojure -P && clojure -A:build -P
COPY src src
COPY resources resources
RUN clojure -T:build uber

FROM eclipse-temurin:21-jre-jammy
RUN useradd --create-home invent && mkdir /data && chown invent:invent /data
USER invent
WORKDIR /app
COPY --from=build /app/target/invent.jar ./invent.jar
ENV DB_PATH=/data/invent.db \
    PORT=8080
EXPOSE 8080
VOLUME /data
CMD ["java", "-jar", "invent.jar"]
