# syntax=docker/dockerfile:1

# Build the actual Spring Boot application from current source (no host JAR copied).
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /build

COPY pom.xml ./
COPY src ./src
# Dependencies are cached in a BuildKit cache mount across rebuilds; nothing from
# the host Maven repository or target/ directory is copied into the image.
RUN --mount=type=cache,target=/root/.m2 mvn -B -ntp -DskipTests package \
    && test -f target/payonce-backend-0.1.0-SNAPSHOT.jar

# Runtime image: Java 21 JRE only, non-root user, no Maven or build tooling.
FROM eclipse-temurin:21-jre-alpine
ARG VERSION=0.1.0
ARG GIT_SHA=unknown
LABEL org.opencontainers.image.title="PayOnce Backend" \
      org.opencontainers.image.description="PayOnce sandbox payment reliability backend (no real money)" \
      org.opencontainers.image.version="${VERSION}" \
      org.opencontainers.image.revision="${GIT_SHA}"

RUN addgroup -S payonce && adduser -S -G payonce payonce
WORKDIR /app

COPY --from=build --chown=payonce:payonce /build/target/payonce-backend-0.1.0-SNAPSHOT.jar /app/app.jar

USER payonce
EXPOSE 8080
ENV JAVA_OPTS="-XX:MaxRAMPercentage=75 -Djava.security.egd=file:/dev/./urandom"
STOPSIGNAL SIGTERM

ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/app.jar"]
