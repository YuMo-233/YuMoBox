@echo off
setlocal enabledelayedexpansion

rem Change to repo root no matter where the script is launched from
cd /d "%~dp0" || (
    echo [ERROR] Unable to change to script directory.
    pause
    exit /b 1
)

rem Use Gradle wrapper to build the signed release APK
echo [INFO] Starting release build...
call "%~dp0gradlew.bat" assembleRelease
if errorlevel 1 (
    echo [ERROR] Build failed.
    rem Alert loudly: try playing a sound and show an auto-close popup
    powershell -NoProfile -WindowStyle Hidden -Command "$p=New-Object System.Media.SoundPlayer 'C:\Windows\Media\Windows Error.wav';$p.PlaySync();$s=New-Object -ComObject WScript.Shell;$s.Popup('Release build FAILED!',10,'YuMoBox Build',16)"
    pause
    exit /b 1
)

rem Location of the generated APK (default Gradle output path)
set APK_PATH=app\build\outputs\apk\release\app-release.apk

if exist "%APK_PATH%" (
    echo [INFO] Build succeeded.
    echo [INFO] APK: %APK_PATH%

    rem Alert loudly: try playing a sound and show an auto-close popup
    powershell -NoProfile -WindowStyle Hidden -Command "$p=New-Object System.Media.SoundPlayer 'C:\Windows\Media\tada.wav';$p.PlaySync();$s=New-Object -ComObject WScript.Shell;$s.Popup('Release build completed OK!',5,'YuMoBox Build',64)"
    
    rem Ask user if they want to install the APK
    echo.
    set /p INSTALL_CHOICE=[QUESTION] Do you want to install the APK to your device? (y/n): 
    
    if /i "!INSTALL_CHOICE!"=="y" (
        echo.
        echo [INFO] Checking for connected devices...
        
        rem Check if adb is available
        where adb >nul 2>nul
        if errorlevel 1 (
            echo [ERROR] ADB not found in PATH. Please install Android SDK Platform Tools and add to PATH.
            pause
            exit /b 1
        )
        
        rem Check if any device is connected
        for /f "tokens=2" %%i in ('adb devices ^| findstr /r "^[0-9a-f]\+\.\+[0-9a-f]\+\s*device$"') do (
            set DEVICE_FOUND=1
            goto INSTALL
        )
        
        if not defined DEVICE_FOUND (
            echo [ERROR] No connected devices found. Please connect your device and enable USB debugging.
            pause
            exit /b 1
        )
        
        :INSTALL
        echo [INFO] Installing APK to connected device...
        adb install -r "%APK_PATH%"
        
        if errorlevel 1 (
            echo [ERROR] Failed to install APK. Please check your device connection and try again.
        ) else (
            echo [INFO] APK installed successfully!
        )
    )
) else (
    echo [WARN] Build completed but APK not found at %APK_PATH%.
    rem Alert loudly: try playing a sound and show an auto-close popup
    powershell -NoProfile -WindowStyle Hidden -Command "$p=New-Object System.Media.SoundPlayer 'C:\Windows\Media\Windows Error.wav';$p.PlaySync();$s=New-Object -ComObject WScript.Shell;$s.Popup('APK not found!',10,'YuMoBox Build',48)"
)

echo.
pause
endlocal


