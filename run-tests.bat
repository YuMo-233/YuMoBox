@echo off
setlocal enabledelayedexpansion

rem Change to repo root no matter where the script is launched from
cd /d "%~dp0"
if errorlevel 1 goto :CD_FAIL

rem ===== CI mode =====
rem Set CI=1 (or CI=true) to run headless: no sounds, no popups, no "press any key".
rem This is what an AI agent or a CI pipeline should use -- otherwise the trailing
rem "pause" blocks forever and the popups are just noise.
set CI_MODE=
if /i "%CI%"=="1" set CI_MODE=1
if /i "%CI%"=="true" set CI_MODE=1

rem ===== JDK check =====
rem Robolectric runs Android 16 (SDK 36), which needs JDK 21 to run the tests.
rem The authoritative JDK is the one Gradle uses. Gradle reads org.gradle.java.home
rem from the user-level gradle.properties (living in GRADLE_USER_HOME, which
rem defaults to %USERPROFILE%\.gradle) FIRST, then from the project gradle.properties
rem (the project file intentionally no longer hardcodes a machine-specific JDK path).
rem Fall back to GRADLE_JAVA_HOME, then JAVA_HOME, then whatever java is on PATH.
set GRADLE_USER_DIR=%GRADLE_USER_HOME%
if not defined GRADLE_USER_DIR set GRADLE_USER_DIR=%USERPROFILE%\.gradle

set JH=
if exist "%GRADLE_USER_DIR%\gradle.properties" (
    for /f "tokens=1,* delims==" %%a in ('findstr /b /c:"org.gradle.java.home" "%GRADLE_USER_DIR%\gradle.properties" 2^>nul') do set JH=%%b
)
if not defined JH (
    for /f "tokens=1,* delims==" %%a in ('findstr /b /c:"org.gradle.java.home" gradle.properties 2^>nul') do set JH=%%b
)
set JAVA_BIN=java
if defined JH set JAVA_BIN=%JH%\bin\java
if not defined JH if defined GRADLE_JAVA_HOME set JAVA_BIN=%GRADLE_JAVA_HOME%\bin\java
if not defined JH if not defined GRADLE_JAVA_HOME if defined JAVA_HOME set JAVA_BIN=%JAVA_HOME%\bin\java
set VF=%TEMP%\yumo_java_ver.txt
"%JAVA_BIN%" -version > "%VF%" 2>&1
for /f "tokens=3" %%v in ('findstr /i "version" "%VF%"') do set JAVA_VER=%%v
set JAVA_VER=%JAVA_VER:"=%
for /f "tokens=1 delims=." %%m in ("%JAVA_VER%") do set JAVA_MAJOR=%%m
if not defined JAVA_MAJOR goto :JDK_UNKNOWN
if %JAVA_MAJOR% LSS 21 goto :JDK_TOO_OLD

rem ===== Run tests =====
rem Usage:
rem   run-tests.bat                    run all unit tests (JVM + Robolectric + screenshot verify)
rem   run-tests.bat -Record            record/update Roborazzi screenshot baselines
rem   run-tests.bat -Filter FooTest    run only test classes matching the pattern
rem   run-tests.bat -Summary           after a failure, print which cases failed
rem   set CI=1 && run-tests.bat        headless (no sounds/popups/pause) -- for AI and CI
set TEST_FILTER=
set RECORD_MODE=
set SUMMARY=
:PARSE_ARGS
if "%~1"=="" goto :ARGS_DONE
if /i "%~1"=="-Record" ( set RECORD_MODE=1 & shift & goto :PARSE_ARGS )
if /i "%~1"=="-Summary" ( set SUMMARY=1 & shift & goto :PARSE_ARGS )
if /i "%~1"=="-Filter" ( set TEST_FILTER=--tests *%~2* & shift & shift & goto :PARSE_ARGS )
echo [WARN] Unknown argument: %~1
shift
goto :PARSE_ARGS

:ARGS_DONE
if defined RECORD_MODE (
    echo [INFO] Recording mode: Roborazzi baselines will be updated.
    set ROBORAZZI_RECORD=true
)
echo [INFO] Running unit tests...
call "%~dp0gradlew.bat" :app:testDebugUnitTest %TEST_FILTER% --console=plain
if errorlevel 1 goto :TEST_FAIL

echo [INFO] All tests passed.
echo [INFO] Report: app\build\reports\tests\testDebugUnitTest\index.html
if defined RECORD_MODE echo [INFO] Roborazzi baselines updated under app\src\test\roborazzi-baselines\
if not defined CI_MODE powershell -NoProfile -WindowStyle Hidden -Command "$p=New-Object System.Media.SoundPlayer 'C:\Windows\Media\tada.wav';$p.PlaySync();$s=New-Object -ComObject WScript.Shell;$s.Popup('Unit tests PASSED!',5,'YuMoBox Tests',64)"
goto :DONE

:CD_FAIL
echo [ERROR] Unable to change to script directory.
if not defined CI_MODE pause
exit /b 1

:JDK_UNKNOWN
echo [ERROR] Could not detect the Java version.
echo [ERROR] Robolectric tests need JDK 21+. Point JAVA_HOME, GRADLE_JAVA_HOME,
echo [ERROR] or org.gradle.java.home in %GRADLE_USER_DIR%\gradle.properties at a JDK 21 install.
if not defined CI_MODE pause
exit /b 1

:JDK_TOO_OLD
echo [ERROR] Detected Java %JAVA_MAJOR%, but Robolectric needs JDK 21+ (to run Android SDK 36).
echo [ERROR] Fix: install JDK 21 and point JAVA_HOME or GRADLE_JAVA_HOME at it, or set
echo [ERROR] org.gradle.java.home in %GRADLE_USER_DIR%\gradle.properties.
if not defined CI_MODE pause
exit /b 1

:TEST_FAIL
echo [ERROR] Tests failed.
if defined SUMMARY goto :PRINT_SUMMARY
goto :TEST_FAIL_ALERT

:PRINT_SUMMARY
rem Parse JUnit XML and list failed/errored test cases (class + method), which is
rem far easier for a human/AI to act on than scrolling the whole Gradle log.
powershell -NoProfile -Command "$d='app\build\test-results\testDebugUnitTest'; if (Test-Path $d) { $n=0; Get-ChildItem $d -Filter *.xml | ForEach-Object { $x=[xml](Get-Content $_.FullName); foreach ($tc in $x.testsuite.testcase) { if ($tc.failure -or $tc.error) { $n++; Write-Output ('  FAILED  ' + $x.testsuite.name + ' :: ' + $tc.name) } } }; if ($n -eq 0) { Write-Output '  (no failing testcases in XML; likely a build/compile error above)' } } else { Write-Output '  (no test-results directory; likely a build/compile error above)' }"
goto :TEST_FAIL_ALERT

:TEST_FAIL_ALERT
rem Alert loudly: error sound + auto-close popup (skipped in CI mode)
if not defined CI_MODE powershell -NoProfile -WindowStyle Hidden -Command "$p=New-Object System.Media.SoundPlayer 'C:\Windows\Media\Windows Error.wav';$p.PlaySync();$s=New-Object -ComObject WScript.Shell;$s.Popup('Unit tests FAILED!',10,'YuMoBox Tests',16)"
if not defined CI_MODE pause
exit /b 1

:DONE
if not defined CI_MODE pause
endlocal
