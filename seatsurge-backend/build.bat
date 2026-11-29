@echo off
REM Build the jar (needs JDK 21 and Maven on PATH)
cd /d %~dp0
call mvn clean package -DskipTests
