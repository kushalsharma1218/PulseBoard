# Build from the repository root:  docker build -f control-plane/Dockerfile -t pulseboard/control-plane .
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /src
COPY pom.xml .
COPY probe-api probe-api
COPY probe-agent probe-agent
COPY web web
COPY control-plane control-plane
RUN mvn -B -q -pl control-plane -am -DskipTests package

FROM eclipse-temurin:21-jre
RUN useradd --system --uid 10001 --no-create-home pulseboard
WORKDIR /app
COPY --from=build /src/control-plane/target/control-plane-*-SNAPSHOT.jar app.jar
USER 10001
EXPOSE 8080 9080
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75 -XX:+ExitOnOutOfMemoryError"
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
