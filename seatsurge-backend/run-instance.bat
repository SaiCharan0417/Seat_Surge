@echo off
REM Usage: run-instance.bat 8081      (start a second window with 8082)
REM Add  h2  as the 2nd argument to use the file database instead of PostgreSQL:  run-instance.bat 8081 h2
cd /d %~dp0
set PORT=%1
if "%PORT%"=="" set PORT=8081
set PROFILE=
if /i "%2"=="h2" set PROFILE=--spring.profiles.active=h2
java -jar target\seatsurge-backend-1.0.0.jar --server.port=%PORT% --seatsurge.instance-id=app-%PORT% %PROFILE%
