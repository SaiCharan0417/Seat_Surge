#!/usr/bin/env bash
# Two fake backend instances (8081, 8082) for testing the gateway before Spring Boot exists.
cd "$(dirname "$0")"
python tools/stub_backend.py 8081 &
python tools/stub_backend.py 8082 &
echo "stubs running. Ctrl+C to stop both."
wait
