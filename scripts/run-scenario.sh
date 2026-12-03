#!/usr/bin/env sh
# Builds the project and runs a scenario. The first argument is the scenario; the rest are passed through.
#   scripts/run-scenario.sh greenfield
#   scripts/run-scenario.sh brownfield --auto-approve-for-demo
#   scripts/run-scenario.sh ambiguous --request "Make login more secure"
# Requires JDK 21 on PATH (or JAVA_HOME set to it).
set -e
if [ $# -lt 1 ]; then
  echo "Usage: scripts/run-scenario.sh <greenfield|brownfield|ambiguous> [options]" >&2
  exit 2
fi
cd "$(dirname "$0")/.."
./mvnw -B -ntp -q -DskipTests package
exec java -jar cli/target/cli-0.1.0-SNAPSHOT-exec.jar run "$@"
