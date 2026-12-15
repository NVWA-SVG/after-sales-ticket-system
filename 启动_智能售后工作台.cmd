@echo off
setlocal
chcp 65001 >nul
cd /d "%~dp0"
set "JAVA_HOME=C:\java"
set "PATH=%JAVA_HOME%\bin;%PATH%"

echo ==================================================
echo   After-Sales Ticket System (Spring Boot DevTools)
echo   User Console : http://localhost:8080/
echo   Supervisor   : http://localhost:8080/approvals
echo   Health Check : http://localhost:8080/actuator/health
echo   Tip: Edit HTML and press F5; press Ctrl+C to stop.
echo ==================================================
echo.

start "" /b powershell -NoProfile -WindowStyle Hidden -Command "for($i=0;$i -lt 60;$i++){ Start-Sleep -Milliseconds 500; try{ $r=Invoke-WebRequest -Uri 'http://127.0.0.1:8080/actuator/health' -UseBasicParsing -TimeoutSec 2; if($r.StatusCode -eq 200){ Start-Process 'http://localhost:8080/'; break } } catch {} }"

call ".tools\apache-maven-3.9.9\bin\mvn.cmd" spring-boot:run

echo.
echo Server stopped.
pause
