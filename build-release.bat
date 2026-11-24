@echo off
setlocal enabledelayedexpansion

rem Change to repo root no matter where the script is launched from
cd /d "%~dp0"
if errorlevel 1 goto :CD_FAIL

rem Use Gradle wrapper to build the signed release APK
echo [INFO] Starting release build...
call "%~dp0gradlew.bat" assembleRelease
if errorlevel 1 goto :BUILD_FAIL

rem Location of the generated APKs (default Gradle output paths)
set APK_PATH=app\build\outputs\apk\release\app-release.apk
set UNSIGNED_APK=app\build\outputs\apk\release\app-release-unsigned.apk

rem Without a signing config, trust only the unsigned artifact: a stale
rem app-release.apk left by an earlier signed build must not mask it.
if not exist "keystore.properties" goto :CHECK_UNSIGNED
if exist "%APK_PATH%" goto :APK_OK

:CHECK_UNSIGNED
if exist "%UNSIGNED_APK%" goto :UNSIGNED_APK_ERR
goto :APK_MISSING

:CD_FAIL
echo [ERROR] Unable to change to script directory.
pause
exit /b 1

:BUILD_FAIL
echo [ERROR] Build failed.
rem Alert loudly: try playing a sound and show an auto-close popup
powershell -NoProfile -WindowStyle Hidden -Command "$p=New-Object System.Media.SoundPlayer 'C:\Windows\Media\Windows Error.wav';$p.PlaySync();$s=New-Object -ComObject WScript.Shell;$s.Popup('Release build FAILED!',10,'YuMoBox Build',16)"
pause
exit /b 1

:APK_OK
echo [INFO] Build succeeded.
echo [INFO] APK: %APK_PATH%
rem Alert loudly: try playing a sound and show an auto-close popup
powershell -NoProfile -WindowStyle Hidden -Command "$p=New-Object System.Media.SoundPlayer 'C:\Windows\Media\tada.wav';$p.PlaySync();$s=New-Object -ComObject WScript.Shell;$s.Popup('Release build completed OK!',5,'YuMoBox Build',64)"

rem Ask user if they want to install the APK
echo.
set /p INSTALL_CHOICE=[QUESTION] Do you want to install the APK to your device? (y/n): 
if /i "!INSTALL_CHOICE!"=="y" goto :TRY_INSTALL
goto :DONE

:APK_MISSING
echo [WARN] Build completed but APK not found at %APK_PATH%.
rem Alert loudly: try playing a sound and show an auto-close popup
powershell -NoProfile -WindowStyle Hidden -Command "$p=New-Object System.Media.SoundPlayer 'C:\Windows\Media\Windows Error.wav';$p.PlaySync();$s=New-Object -ComObject WScript.Shell;$s.Popup('APK not found!',10,'YuMoBox Build',48)"
goto :DONE

:UNSIGNED_APK_ERR
echo [ERROR] Build succeeded but the APK is unsigned.
echo [ERROR] Reason: missing keystore.properties.
echo [ERROR] Fix: copy keystore.properties.example to keystore.properties and fill in the real values.
rem Alert loudly: try playing a sound and show an auto-close popup
powershell -NoProfile -WindowStyle Hidden -Command "$p=New-Object System.Media.SoundPlayer 'C:\Windows\Media\Windows Error.wav';$p.PlaySync();$s=New-Object -ComObject WScript.Shell;$s.Popup('APK unsigned!',10,'YuMoBox Build',16)"
pause
exit /b 1

:TRY_INSTALL
echo.
echo [INFO] Checking for connected devices...

rem Check if adb is available
where adb >nul 2>nul
if errorlevel 1 goto :NO_ADB

rem Check if any device is connected
set DEVICE_FOUND=
for /f "tokens=2" %%i in ('adb devices ^| findstr /r "^[0-9a-f]\+\.\+[0-9a-f]\+\s*device$"') do (
    set DEVICE_FOUND=1
    goto :INSTALL
)
if not defined DEVICE_FOUND goto :NO_DEVICE

:INSTALL
echo [INFO] Installing APK to connected device...
adb install -r "%APK_PATH%"
if errorlevel 1 goto :INSTALL_FAIL
echo [INFO] APK installed successfully!
goto :DONE

:NO_ADB
echo [ERROR] ADB not found in PATH. Please install Android SDK Platform Tools and add to PATH.
pause
exit /b 1

:NO_DEVICE
echo [ERROR] No connected devices found. Please connect your device and enable USB debugging.
pause
exit /b 1

:INSTALL_FAIL
echo [ERROR] Failed to install APK. Please check your device connection and try again.
goto :DONE

:DONE
echo.
pause
endlocal
