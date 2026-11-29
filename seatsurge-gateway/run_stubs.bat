@echo off
REM Two fake backend instances (8081, 8082) for testing the gateway before Spring Boot exists.
cd /d %~dp0
start "stub-8081" python tools\stub_backend.py 8081
start "stub-8082" python tools\stub_backend.py 8082
echo Close either window to simulate an instance crash.
