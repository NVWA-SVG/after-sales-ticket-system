@echo off
setlocal
chcp 65001 >nul
cd /d "%~dp0"
set "JAVA_HOME=C:\java"
set "PATH=%JAVA_HOME%\bin;%PATH%"

echo ==================================================
echo   After-Sales Ticket System - Docker Deployment
echo ==================================================
echo.

echo [1/2] Building Spring Boot JAR...
call ".tools\apache-maven-3.9.9\bin\mvn.cmd" package -DskipTests
if errorlevel 1 goto :fail

echo.
echo [2/2] Starting MySQL + Redis + RabbitMQ + App...
docker compose up -d --build
if errorlevel 1 goto :fail

echo.
echo Waiting for http://127.0.0.1:8080/actuator/health ...
powershell -NoProfile -Command "for($i=0;$i -lt 90;$i++){ Start-Sleep -Seconds 1; try{ $r=Invoke-WebRequest -Uri 'http://127.0.0.1:8080/actuator/health' -UseBasicParsing -TimeoutSec 2; if($r.StatusCode -eq 200){ Write-Host 'Docker deployment is UP!'; Start-Process 'http://localhost:8080/'; exit 0 } } catch {} }; Write-Host 'App is still starting, check: docker logs xhs-aftersales-app'; exit 0"
echo.
echo   User Console : http://localhost:8080/
echo   Supervisor   : http://localhost:8080/approvals
echo   RabbitMQ UI  : http://localhost:15672/ (guest/guest)
echo   Stop Stack   : docker compose down
echo.
pause
exit /b 0

:fail
echo.
echo Docker deployment failed! Please ensure Docker Desktop is running.
pause
exit /b 1
