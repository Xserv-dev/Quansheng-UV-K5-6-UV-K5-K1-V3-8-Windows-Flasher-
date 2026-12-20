@echo off
setlocal
set "APP_DIR=%~dp0"
if not exist "%APP_DIR%build\uv-k5-firmware-flasher.jar" (
    call "%APP_DIR%Build Flash Tool.bat"
    if errorlevel 1 exit /b 1
)
where java.exe >nul 2>nul
if errorlevel 1 (
    echo Java 17 or newer is required. Install a Java runtime and try again.
    pause
    exit /b 1
)
java -cp "%APP_DIR%build\uv-k5-firmware-flasher.jar;%APP_DIR%lib\*" com.quansheng.flasher.FlashToolApp
if errorlevel 1 pause
