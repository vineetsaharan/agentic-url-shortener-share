# syntax=docker/dockerfile:1.7
#
# One Dockerfile for the three services; compose.yaml picks a target. The build stage compiles every service once, so the targets share it.
#
# This is for LOCAL runs and demonstrations, not a production image: it runs as a non-root user and drops what it can, but it has not been
# hardened, scanned as an image, or signed (see docs/SETUP.md).
#
# The base images are pinned by digest, as the third-party actions are pinned by commit: a tag can be moved to different content, a digest
# cannot. Update them deliberately, after reading the release notes (eclipse-temurin 21.0.12, node 24).

ARG JDK_IMAGE=eclipse-temurin@sha256:23cc5734ff46e776f51ce66eb9ee08444fd47caabec0a95b7eb6e94be2d3696d
ARG JRE_IMAGE=eclipse-temurin@sha256:227118764cccd3c3294617061aaa93a08309c63a395eefa83e6b35032992ea99
ARG NODE_IMAGE=node@sha256:55fb5f5a527ea2c5c4a95f963e48ef90aa38c7b346054fdc8ee9957a2b55d205

# ---------------------------------------------------------------------------------------------------------------- dashboard
FROM ${NODE_IMAGE} AS dashboard
WORKDIR /dashboard
COPY dashboard/package.json dashboard/package-lock.json ./
RUN --mount=type=cache,target=/root/.npm npm ci --no-audit --no-fund
COPY dashboard/ ./
RUN npx ng build

# ---------------------------------------------------------------------------------------------------------------------- build
FROM ${JDK_IMAGE} AS build
WORKDIR /src
COPY . .
# Tests are not compiled or run here (the CI workflow does that); this stage only has to produce the runnable jars.
RUN --mount=type=cache,target=/root/.m2 \
    ./mvnw -B -ntp -Dmaven.test.skip=true -pl shortener-service,gateway,orchestrator-api -am package

# --------------------------------------------------------------------------------------------------------------------- runtime
# A runtime that is a JRE and a non-root user, with a writable /tmp left to compose (tmpfs) so the root file system can stay read-only.
FROM ${JRE_IMAGE} AS runtime-base
RUN useradd --system --uid 10001 --create-home --home-dir /home/app --shell /usr/sbin/nologin app \
 && mkdir -p /app && chown app:app /app
USER app
WORKDIR /app
ENV JAVA_TOOL_OPTIONS="-Duser.timezone=UTC -XX:MaxRAMPercentage=75"

FROM runtime-base AS shortener
COPY --from=build --chown=app:app /src/shortener-service/target/shortener-service-*-SNAPSHOT.jar /app/app.jar
EXPOSE 8080 8081
ENTRYPOINT ["java", "-jar", "/app/app.jar"]

FROM runtime-base AS gateway
COPY --from=build --chown=app:app /src/gateway/target/gateway-*-SNAPSHOT.jar /app/app.jar
EXPOSE 8000 8100
ENTRYPOINT ["java", "-jar", "/app/app.jar"]

# The orchestrator runs real Maven builds of the code it works on, so it needs a JDK and a read-only copy of the repository files the
# scenarios start from: the parent pom, the Maven wrapper, the frozen baseline, the API contract, and the live shortener-service. The
# live module is needed because the brownfield scenario works out its change by comparing it with the baseline; without it every file
# looks deleted and the run fails. These come straight from the build context (which leaves out build output), and the image also
# serves the built dashboard.
FROM ${JDK_IMAGE} AS orchestrator
RUN useradd --system --uid 10001 --create-home --home-dir /home/app --shell /usr/sbin/nologin app \
 && mkdir -p /app /data/runs /home/app/.m2 /opt/repo \
 && chown -R app:app /app /data /home/app
ENV JAVA_TOOL_OPTIONS="-Duser.timezone=UTC -XX:MaxRAMPercentage=75"
COPY pom.xml mvnw mvnw.cmd /opt/repo/
COPY .mvn /opt/repo/.mvn
COPY scenarios /opt/repo/scenarios
COPY specs /opt/repo/specs
COPY docs /opt/repo/docs
COPY shortener-service /opt/repo/shortener-service
COPY --from=build --chown=app:app /src/orchestrator-api/target/orchestrator-api-*-SNAPSHOT.jar /app/app.jar
COPY --from=dashboard --chown=app:app /dashboard/dist/dashboard/browser /opt/dashboard
USER app
WORKDIR /app
EXPOSE 8090
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
