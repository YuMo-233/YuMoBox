@echo off
chcp 936 >nul
setlocal enabledelayedexpansion

REM ============================================================
REM  ADB 无线调试配对（自动检测环境 + 自动补依赖）
REM  分节说明：
REM    [1] 环境自检：定位 adb（PATH -> 常见 SDK 目录 -> 自动下载）
REM    [2] 版本/依赖检查：adb 版本、node/npx（二维码方式才需要）
REM    [3] 配对：方式 1 配对码（原生 adb，推荐）/ 方式 2 二维码（adb-qr）
REM ============================================================

echo ============================================
echo    ADB 无线调试 - 环境自检 + 配对
echo ============================================
echo.

REM ---------- [1] 环境自检：定位 adb ----------
set "ADB="
where adb >nul 2>&1 && set "ADB=adb"
if defined ADB goto :adb_found
if exist "%LOCALAPPDATA%\Android\Sdk\platform-tools\adb.exe" set "ADB=%LOCALAPPDATA%\Android\Sdk\platform-tools\adb.exe"
if defined ADB goto :adb_found
if exist "%USERPROFILE%\AppData\Local\Android\Sdk\platform-tools\adb.exe" set "ADB=%USERPROFILE%\AppData\Local\Android\Sdk\platform-tools\adb.exe"
if defined ADB goto :adb_found

REM ---------- [2] 自动补依赖：adb 仍没有就下载 platform-tools ----------
echo [自检] PATH 与常见目录都没找到 adb，尝试自动下载 platform-tools ...
set "TOOLS=%~dp0tools"
if not exist "%TOOLS%" mkdir "%TOOLS%"
if not exist "%TOOLS%\platform-tools\adb.exe" (
    echo [下载] 从 Google 官方拉取 platform-tools（约 50MB），请稍候 ...
    powershell -NoProfile -ExecutionPolicy Bypass -Command "$ProgressPreference='SilentlyContinue'; $u='https://dl.google.com/android/repository/platform-tools-latest-windows.zip'; $z='%TOOLS%\pt.zip'; Invoke-WebRequest -Uri $u -OutFile $z; Expand-Archive -Path $z -DestinationPath '%TOOLS%' -Force; Remove-Item $z -Force"
)
if exist "%TOOLS%\platform-tools\adb.exe" (
    set "ADB=%TOOLS%\platform-tools\adb.exe"
) else (
    echo [错误] 自动下载 platform-tools 失败。
    echo        请手动安装 Android SDK platform-tools，或把 adb.exe 所在目录加入 PATH 后重试。
    pause
    exit /b 1
)

:adb_found
echo [自检] 使用 adb：%ADB%
"%ADB%" version

REM ---------- 检测 node/npx（仅二维码方式需要）----------
set "HASNPX="
where npx >nul 2>&1 && set "HASNPX=1"
if defined HASNPX (echo [自检] 已检测到 npx，可用二维码方式。 ) else (echo [自检] 未检测到 npx，二维码方式需先装 Node.js: https://nodejs.org/ )
echo.

echo ============================================
echo   请选择配对方式：
echo     [1] 配对码方式（推荐：原生 adb，无需额外依赖）
echo     [2] 二维码方式（需 node/npx，自动拉 adb-qr）
echo ============================================
set "MODE="
set /p MODE="输入 1 或 2 后回车: "
if "%MODE%"=="2" goto :qr
if "%MODE%"=="1" goto :code
echo [错误] 无效选择，只支持 1 或 2。
pause
exit /b 1

REM ---------- 方式 2：二维码（adb-qr）----------
:qr
if not defined HASNPX (
    echo [错误] 二维码方式需要 node/npx，请先安装 Node.js: https://nodejs.org/
    echo        或改用方式 1（配对码，原生 adb）。
    pause
    exit /b 1
)
echo.
echo 手机端：设置 - 开发者选项 - 无线调试 - 使用二维码配对设备
echo 扫描下方二维码完成配对与连接；按 Ctrl+C 可退出。
echo.
npx -y adb-qr qr
goto :done

REM ---------- 方式 1：配对码（原生 adb，推荐）----------
:code
echo.
echo 手机端操作：
echo   1. 设置 - 开发者选项 - 无线调试 - 打开
echo   2. 点「使用配对码配对设备」，记下两样东西：
echo        - 配对用的 IP 地址和端口（例如 192.168.1.5:37xxx）
echo        - 6 位配对码
echo   3. 按下面提示输入。注意：配对端口与连接端口不是同一个！
echo      配对完成后，回到「无线调试」主页看用于连接的「IP 地址和端口」。
echo.
set "PAIRADDR="
set /p PAIRADDR="请输入配对 IP:端口（如 192.168.1.5:37xxx）: "
if not defined PAIRADDR (
    echo [错误] 未输入配对地址。
    pause
    exit /b 1
)
echo 正在配对，请在手机上输入刚显示的 6 位配对码 ...
"%ADB%" pair %PAIRADDR%
if errorlevel 1 (
    echo [失败] 配对未完成。请确认：无线调试已开、IP:端口是本次新生成的、手机与电脑在同一局域网。
    pause
    exit /b 1
)
echo [完成] 配对成功。
echo.
echo 接下来连接：回到手机「无线调试」主页，记下用于连接的「IP 地址和端口」（通常与配对端口不同）。
set "CONADDR="
set /p CONADDR="请输入连接 IP:端口: "
if not defined CONADDR (
    echo [提示] 未输入连接地址，可稍后手动执行： "%ADB%" connect IP:端口
    pause
    exit /b 0
)
"%ADB%" connect %CONADDR%
echo.
echo 当前设备列表：
"%ADB%" devices -l
echo.
echo [完成] 若上面显示 device，即可抓崩溃栈： adb logcat -d -b crash

:done
echo.
pause
