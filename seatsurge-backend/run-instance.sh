#!/usr/bin/env bash
# Usage: ./run-instance.sh 8081 [h2]
cd "$(dirname "$0")"
PORT="${1:-8081}"
PROFILE=""
[ "$2" = "h2" ] && PROFILE="--spring.profiles.active=h2"
exec java -jar target/seatsurge-backend-1.0.0.jar --server.port="$PORT" --seatsurge.instance-id="app-$PORT" $PROFILE
