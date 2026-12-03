# Build from the repository root:  docker build -f probe-agent/Dockerfile -t pulseboard/probe-agent .
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /src
COPY pom.xml .
COPY probe-api probe-api
COPY probe-agent probe-agent
COPY web/pom.xml web/pom.xml
COPY control-plane control-plane
RUN mvn -B -q -pl probe-agent -am -DskipTests package

FROM eclipse-temurin:21-jre
RUN useradd --system --uid 10001 --no-create-home pulseboard
WORKDIR /app
COPY --from=build /src/probe-agent/target/probe-agent-*-SNAPSHOT.jar app.jar
USER 10001
EXPOSE 9090 9091
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75 -XX:+ExitOnOutOfMemoryError"
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
