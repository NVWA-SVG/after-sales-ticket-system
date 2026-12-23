@echo off
setlocal
chcp 65001 >nul
cd /d "%~dp0"
set "JAVA_HOME=C:\java"
set "PATH=%JAVA_HOME%\bin;%PATH%"

echo ==================================================
echo   Real Docker Middleware Stress Test
echo   (MySQL 8.0 + Redis 7 Redisson + RabbitMQ 3.13)
echo ==================================================
echo.

echo [1/4] Stopping app container to avoid competing RabbitMQ consumers...
docker compose stop app

echo.
echo [2/4] Ensuring MySQL, Redis, RabbitMQ containers are running...
docker compose up -d mysql redis rabbitmq
if errorlevel 1 goto :fail

echo.
echo [3/4] Waiting for middleware healthchecks...
powershell -NoProfile -Command "for($i=0;$i -lt 45;$i++){ $s=(docker compose ps --format json mysql redis rabbitmq | Out-String); if($s -match 'healthy' -and ($s -notmatch 'starting') -and ($s -notmatch 'unhealthy')){ Write-Host 'All middleware containers healthy!'; exit 0 }; Start-Sleep -Seconds 1 }; Write-Host 'Timed out waiting for middleware healthchecks'; exit 1"
if errorlevel 1 goto :fail

echo.
echo [4/4] Running DockerMiddlewareStressTest...
set "RUN_DOCKER_IT=true"
set "SPRING_PROFILES_ACTIVE=docker"
call ".tools\apache-maven-3.9.9\bin\mvn.cmd" test -Dtest=DockerMiddlewareStressTest
if errorlevel 1 goto :fail

echo.
echo Restarting app container...
docker compose start app
echo.
echo Docker middleware stress tests PASSED!
pause
exit /b 0

:fail
echo.
echo Docker middleware stress tests FAILED! Please make sure Docker Desktop is running.
pause
exit /b 1
