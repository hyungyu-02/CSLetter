# Build portable JVM bytecode on the builder's native CPU, without QEMU.
# The runtime stage below still follows each requested target platform.
FROM --platform=$BUILDPLATFORM eclipse-temurin:21-jdk-jammy AS build
WORKDIR /workspace
COPY gradle gradle
COPY --chmod=755 gradlew gradlew
COPY build.gradle settings.gradle ./
COPY src src
RUN ./gradlew --no-daemon bootJar -x test

FROM eclipse-temurin:21-jre-jammy AS runtime-base
RUN apt-get update && apt-get install -y --no-install-recommends curl && rm -rf /var/lib/apt/lists/* \
    && groupadd --gid 10001 csletter && useradd --uid 10001 --gid csletter --no-create-home csletter
WORKDIR /app
USER 10001:10001
EXPOSE 8080
HEALTHCHECK --interval=30s --timeout=5s --start-period=90s --retries=3 CMD curl --fail --silent http://localhost:${MANAGEMENT_SERVER_PORT:-8080}/actuator/health || exit 1
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=65.0", "-jar", "/app/csletter.jar"]

# CI packages the exact JAR produced by the successful verify job.
FROM runtime-base AS ci-runtime
COPY --chown=10001:10001 .ci-artifacts/csletter-0.1.0-SNAPSHOT.jar /app/csletter.jar

# Keep source-based local builds as the default target.
FROM runtime-base AS runtime
COPY --from=build --chown=10001:10001 /workspace/build/libs/csletter-0.1.0-SNAPSHOT.jar /app/csletter.jar
