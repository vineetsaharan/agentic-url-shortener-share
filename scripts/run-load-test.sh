#!/usr/bin/env bash
# Starts the shortener on a throwaway in-memory database, runs the Gatling simulation against it, and stops it again.
#   scripts/run-load-test.sh                       # defaults: 200 redirects/s for 30 s
#   scripts/run-load-test.sh -DredirectRate=500 -DdurationSeconds=60
# Any argument is passed to Gatling as a system property (see load-tests/.../ShortenerSimulation.java for the list).
# Exit code is Gatling's: non-zero when an assertion (such as redirect p95 under 100 ms) fails.
# Requires JDK 21 on PATH (or JAVA_HOME set to it).
set -euo pipefail
cd "$(dirname "$0")/.."

./mvnw -B -ntp -q -DskipTests -pl shortener-service -am package

# The signing key exists only for this process; it is not stored anywhere.
SHORTENER_JWT_SECRET="$(head -c 48 /dev/urandom | base64 | tr -d '\n=+/' | head -c 48)"
export SHORTENER_JWT_SECRET
export SHORTENER_DB_URL="jdbc:h2:mem:load;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1"

mkdir -p load-tests/target
java -Duser.timezone=UTC -jar shortener-service/target/shortener-service-0.1.0-SNAPSHOT.jar > load-tests/target/shortener.log 2>&1 &
SERVICE_PID=$!
trap 'kill "$SERVICE_PID" 2>/dev/null || true' EXIT

echo "Waiting for the shortener (pid $SERVICE_PID) to be healthy..."
for _ in $(seq 1 90); do
  if curl -fs http://localhost:8081/actuator/health >/dev/null 2>&1; then READY=1; break; fi
  if ! kill -0 "$SERVICE_PID" 2>/dev/null; then echo "The shortener exited; see load-tests/target/shortener.log"; exit 1; fi
  sleep 1
done
[ "${READY:-0}" = "1" ] || { echo "The shortener did not become healthy in time; see load-tests/target/shortener.log"; exit 1; }

./mvnw -B -ntp -Pload-tests -pl load-tests gatling:test "$@"
