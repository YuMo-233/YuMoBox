@echo off
setlocal enabledelayedexpansion

:: 设置ADB路径：优先使用 PATH 中的 adb，其次回退到脚本所在目录下的 adb\adb.exe
where adb >nul 2>&1
if %errorlevel%==0 (
    for /f "delims=" %%A in ('where adb') do (
        set "adbPath=%%A"
        goto adb_found
    )
) else if exist "%~dp0adb\adb.exe" (
    set "adbPath=%~dp0adb\adb.exe"
) else (
    echo 错误：找不到ADB可执行文件！
    echo 请把 adb 加入 PATH，或把 adb.exe 放在脚本同级的 adb\ 文件夹内。
    echo 当前期望本地路径: %~dp0adb\adb.exe
    pause
    exit /b 1
)

:adb_found
echo 使用 ADB: "!adbPath!"

:: 如果确实需要UTF-8，改用更安全的设置方式
>nul 2>&1 chcp 65001


:: 重置ADB服务
echo [步骤1] 重置ADB服务...
"!adbPath!" kill-server >nul 2>&1
"!adbPath!" start-server >nul 2>&1
timeout /t 2 >nul