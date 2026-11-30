# syntax=docker/dockerfile:1
# Builds all Java services once (identical, cacheable build stage), then packages the one named by SERVICE.
FROM eclipse-temurin:21-jdk-noble AS build
WORKDIR /src
COPY gradlew settings.gradle build.gradle gradle.properties ./
COPY gradle gradle
COPY services services
COPY integration-tests/build.gradle integration-tests/build.gradle
RUN --mount=type=cache,target=/root/.gradle \
    ./gradlew --no-daemon -q :services:gateway:bootJar :services:catalog:bootJar :services:checkout:bootJar :services:console-api:bootJar

FROM eclipse-temurin:21-jre-noble
ARG SERVICE
RUN groupadd --system app && useradd --system --gid app --no-create-home app
WORKDIR /app
COPY --from=build /src/services/${SERVICE}/build/libs/${SERVICE}.jar /app/app.jar
USER app
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/app/app.jar"]
