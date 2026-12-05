# syntax=docker/dockerfile:1.7
# ---- build: tests run in CI against embedded PostgreSQL, so the image build skips them
FROM eclipse-temurin:25-jdk AS build
WORKDIR /src
COPY .mvn .mvn
COPY mvnw pom.xml ./
RUN --mount=type=cache,target=/root/.m2 ./mvnw -B -q dependency:go-offline
COPY src src
RUN --mount=type=cache,target=/root/.m2 ./mvnw -B -q -DskipTests package \
 && java -Djarmode=tools -jar target/fincore-*.jar extract --layers --launcher --destination /out

# ---- runtime: JRE only, non-root, layered for cache-friendly rebuilds
FROM eclipse-temurin:25-jre
RUN apt-get update && apt-get install -y --no-install-recommends curl && rm -rf /var/lib/apt/lists/* \
 && groupadd --system --gid 10001 fincore && useradd --system --uid 10001 --gid fincore --no-create-home fincore
WORKDIR /app
COPY --from=build --chown=fincore:fincore /out/dependencies/ ./
COPY --from=build --chown=fincore:fincore /out/spring-boot-loader/ ./
COPY --from=build --chown=fincore:fincore /out/snapshot-dependencies/ ./
COPY --from=build --chown=fincore:fincore /out/application/ ./
USER 10001:10001
EXPOSE 8080
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75 -XX:+ExitOnOutOfMemoryError"
HEALTHCHECK --interval=10s --timeout=3s --start-period=40s --retries=5 \
  CMD curl -fsS http://localhost:8080/actuator/health/readiness || exit 1
ENTRYPOINT ["java", "org.springframework.boot.loader.launch.JarLauncher"]
