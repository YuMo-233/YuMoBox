@echo off
chcp 65001 >nul
setlocal

echo ==========================================
echo   ADB 无线调试 - 二维码配对
echo ==========================================
echo.

where npx >nul 2>&1
if errorlevel 1 (
    echo [错误] 未找到 npx，请先安装 Node.js: https://nodejs.org/
    echo.
    pause
    exit /b 1
)

where adb >nul 2>&1
if errorlevel 1 (
    echo [提示] PATH 中未找到 adb，npx adb-qr 会尝试自动下载 platform-tools。
    echo.
)

echo 手机端操作:
echo   设置 - 开发者选项 - 无线调试 - 使用二维码配对设备
echo   扫描下方二维码即可完成配对与连接
echo.
echo 提示:
echo   手机与电脑需在同一 WiFi，公共网络若开了 AP 隔离会屏蔽 mDNS
echo   建议在 Windows Terminal 中运行，二维码更清晰易扫
echo   若长时间卡在 Searching 且无反应，按 Ctrl+C 退出后重试
echo.

npx -y adb-qr qr
set "EXITCODE=%errorlevel%"

echo.
if not "%EXITCODE%"=="0" (
    echo [失败] 配对未完成，退出码 %EXITCODE%
    echo 排查方向:
    echo   - 手机无线调试是否已开启，扫描的是否为本次新生成的二维码
    echo   - 手机与电脑是否在同一局域网
    echo   - 该网络是否禁止设备之间互相访问
) else (
    echo [完成] 可用 adb devices -l 确认设备已连接
)
echo.
pause
