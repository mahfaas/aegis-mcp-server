# syntax=docker/dockerfile:1

# Build stage: the Gradle wrapper compiles the project. Tests run in CI, not in the image.
FROM eclipse-temurin:24-jdk AS build
WORKDIR /src
COPY . .
RUN ./gradlew :mcp-layer:bootJar --no-daemon

# Runtime stage: the JRE and the fat jar only, run by an unprivileged user.
FROM eclipse-temurin:24-jre
WORKDIR /app
RUN useradd --system --uid 1000 aegis
USER aegis
COPY --from=build --chown=aegis:aegis /src/mcp-layer/build/libs/aegis-mcp-server.jar app.jar

# Defaults for a container started by docker compose; override them for another setup.
# The bearer token is deliberately not set here: the http profile does not start without it.
ENV SPRING_PROFILES_ACTIVE=http \
    AEGIS_AUDIT_DB_URL=jdbc:postgresql://audit-db:5432/aegis_mcp \
    AEGIS_AUDIT_DB_USER=aegis \
    AEGIS_AUDIT_DB_PASSWORD=aegis \
    AEGIS_BASE_URL=http://host.docker.internal:8080

EXPOSE 8081
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/app/app.jar"]
