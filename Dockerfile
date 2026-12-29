# Code Graph Search: portfolio code graph service
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /src
COPY . .
# frontend-maven-plugin downloads its own Node to build the UI.
# Only the server and the modules it needs: the JavaFX desktop module has no
# linux-aarch64 jars, so building it fails on arm64 hosts such as spark.
RUN mvn -B -q -DskipTests -pl app -am package

# glibc-based JRE (Ubuntu): native libraries (RocksDB, tree-sitter) need glibc
FROM eclipse-temurin:21-jre
RUN apt-get update \
 && apt-get install -y --no-install-recommends git ca-certificates tini \
 && rm -rf /var/lib/apt/lists/* \
 && useradd --system --uid 10001 --create-home codegraph \
 && mkdir -p /data && chown codegraph /data
WORKDIR /app
COPY --from=build /src/app/target/code-graph-search.jar /app/code-graph-search.jar
COPY deploy/config.portfolio.yaml /app/config.yaml
USER codegraph
VOLUME /data
EXPOSE 8080
# tini is PID 1 and reaps the processes git forks and leaves behind (ssh, remote
# helpers, background maintenance); java as PID 1 would leave them as zombies.
ENTRYPOINT ["/usr/bin/tini", "--", "java", "-XX:MaxRAMPercentage=75", "-jar", "/app/code-graph-search.jar", "--config", "/app/config.yaml"]
