@echo off
setlocal
chcp 65001 >nul
cd /d "%~dp0"
set "JAVA_HOME=C:\java"
set "PATH=%JAVA_HOME%\bin;%PATH%"

echo ==================================================
echo   Running all 20 unit and integration tests...
echo ==================================================
echo.

call ".tools\apache-maven-3.9.9\bin\mvn.cmd" test
if errorlevel 1 goto :test_failed

echo.
echo [PASS] All tests passed!
pause
exit /b 0

:test_failed
echo.
echo [FAIL] Some tests failed. Please check the output above.
pause
exit /b 1
