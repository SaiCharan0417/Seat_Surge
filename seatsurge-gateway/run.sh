#!/usr/bin/env bash
# Start the gateway on :8080.  Override anything with env vars, e.g.
#   UPSTREAMS=http://localhost:8081,http://localhost:8082 FRONTEND_DIST=../seatsurge-frontend/dist ./run.sh
set -e
cd "$(dirname "$0")"
export UPSTREAMS="${UPSTREAMS:-http://localhost:8081,http://localhost:8082}"
export FRONTEND_DIST="${FRONTEND_DIST:-../seatsurge-frontend/dist}"
export HEALTH_PATH="${HEALTH_PATH:-/actuator/health}"
python -m uvicorn app.main:app --host 0.0.0.0 --port "${PORT:-8080}" --workers "${WORKERS:-2}" --no-access-log
