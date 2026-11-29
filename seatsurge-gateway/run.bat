@echo off
REM Start the gateway on :8080 (Windows). The built website is bundled in frontend-dist, so no npm needed.
cd /d %~dp0
if "%UPSTREAMS%"=="" set UPSTREAMS=http://localhost:8081,http://localhost:8082
if "%FRONTEND_DIST%"=="" set FRONTEND_DIST=frontend-dist
if "%HEALTH_PATH%"=="" set HEALTH_PATH=/actuator/health
if "%PORT%"=="" set PORT=8080
REM One worker: multi-worker mode fails on Windows with Python 3.13 (WinError 10022). One worker handles 500 rps fine.
if "%WORKERS%"=="" set WORKERS=1

netstat -ano | findstr /R /C:":%PORT% .*LISTENING" >nul
if %errorlevel%==0 (
  echo.
  echo Port %PORT% is already in use - a gateway is probably already running in another window.
  echo Close that window, or run:  netstat -ano ^| findstr :%PORT%   then   taskkill /PID ^<number^> /F
  echo.
  pause
  exit /b 1
)

if "%WORKERS%"=="1" (
  python -m uvicorn app.main:app --host 0.0.0.0 --port %PORT% --no-access-log
) else (
  python -m uvicorn app.main:app --host 0.0.0.0 --port %PORT% --workers %WORKERS% --no-access-log
)
