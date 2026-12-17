FROM eclipse-temurin:25-jdk-noble AS build
WORKDIR /src
COPY StockServer.java .
RUN javac -encoding UTF-8 --release 25 -Xlint:all -Werror -d /out StockServer.java

FROM eclipse-temurin:25-jre-noble
WORKDIR /app
COPY --from=build /out/ /app/
USER 10001:10001
EXPOSE 8080
STOPSIGNAL SIGTERM
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=40", "-cp", "/app", "StockServer"]
