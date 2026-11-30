# Build context: repository root (see compose.yaml).
FROM eclipse-temurin:21-jdk AS build
WORKDIR /src
COPY gradlew settings.gradle.kts build.gradle.kts ./
COPY gradle gradle
RUN ./gradlew --version --no-daemon
COPY core core
COPY spring spring
COPY sample sample
RUN ./gradlew :sample:bootJar --no-daemon -x test

FROM eclipse-temurin:21-jre
RUN useradd --system --uid 10001 sample
USER sample
WORKDIR /app
COPY --from=build /src/sample/build/libs/sample.jar app.jar
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
