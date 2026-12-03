#!/usr/bin/env bash
# Creates .env for compose.yaml with random secrets. It never overwrites an existing .env, and it prints no secret.
# Run from anywhere: bash scripts/make-env.sh
set -euo pipefail

cd "$(dirname "$0")/.."

if [ -e .env ]; then
  echo ".env already exists; leaving it alone. Delete it first if you want new secrets." >&2
  exit 1
fi

random() { LC_ALL=C tr -dc 'A-Za-z0-9' </dev/urandom | head -c "$1"; }

umask 077
{
  echo "POSTGRES_PASSWORD=$(random 32)"
  echo "SHORTENER_JWT_SECRET=$(random 48)"
  echo "ORCHESTRATOR_TOKEN_ALICE=$(random 32)"
  echo "ORCHESTRATOR_TOKEN_BOB=$(random 32)"
  echo "GRAFANA_ADMIN_PASSWORD=$(random 24)"
} > .env

echo "Created .env with random secrets (it is ignored by Git). Start the stack with: docker compose up --build"
echo "Your reviewer tokens, for signing in to http://localhost:8090, are the two ORCHESTRATOR_TOKEN_* lines in .env."
