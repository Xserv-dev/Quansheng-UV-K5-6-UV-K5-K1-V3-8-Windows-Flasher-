@echo off
setlocal
set "APP_DIR=%~dp0"
where javac.exe >nul 2>nul
if errorlevel 1 (
    echo A JDK 17 or newer is required to build the Java application.
    pause
    exit /b 1
)
if not exist "%APP_DIR%lib\jSerialComm-2.11.4.jar" (
    echo Missing dependency: "%APP_DIR%lib\jSerialComm-2.11.4.jar"
    pause
    exit /b 1
)
if not exist "%APP_DIR%lib\gson-2.13.2.jar" (
    echo Missing dependency: "%APP_DIR%lib\gson-2.13.2.jar"
    pause
    exit /b 1
)
if not exist "%APP_DIR%build\classes" mkdir "%APP_DIR%build\classes"
if not exist "%APP_DIR%..\f4hwn.bin" (
    echo Missing firmware to bundle: "%APP_DIR%..\f4hwn.bin"
    pause
    exit /b 1
)
if not exist "%APP_DIR%build\classes\firmware" mkdir "%APP_DIR%build\classes\firmware"
copy /Y "%APP_DIR%..\f4hwn.bin" "%APP_DIR%build\classes\firmware\f4hwn.bin" >nul
if errorlevel 1 (
    echo Could not copy the bundled F4HWN firmware.
    pause
    exit /b 1
)
javac --release 17 -encoding UTF-8 -cp "%APP_DIR%lib\*" -sourcepath "%APP_DIR%src\main\java" -d "%APP_DIR%build\classes" "%APP_DIR%src\main\java\com\quansheng\flasher\FlashToolApp.java" "%APP_DIR%src\main\java\com\quansheng\flasher\SelfTest.java"
if errorlevel 1 (
    echo Java compilation failed.
    pause
    exit /b 1
)
set "JAR_TOOL=jar.exe"
where jar.exe >nul 2>nul
if errorlevel 1 set "JAR_TOOL="
if not defined JAR_TOOL if defined JAVA_HOME if exist "%JAVA_HOME%\bin\jar.exe" set "JAR_TOOL=%JAVA_HOME%\bin\jar.exe"
if not defined JAR_TOOL for /d %%D in ("%ProgramFiles%\Java\jdk-*" "%ProgramFiles%\Eclipse Adoptium\jdk-*") do if exist "%%~fD\bin\jar.exe" set "JAR_TOOL=%%~fD\bin\jar.exe"
if not defined JAR_TOOL (
    echo Could not find jar.exe. Install a JDK 17 or newer and configure JAVA_HOME.
    pause
    exit /b 1
)
"%JAR_TOOL%" --create --file "%APP_DIR%build\uv-k5-firmware-flasher.jar" --main-class com.quansheng.flasher.FlashToolApp -C "%APP_DIR%build\classes" .
if errorlevel 1 (
    echo Could not package the Java application.
    pause
    exit /b 1
)
echo Built "%APP_DIR%build\uv-k5-firmware-flasher.jar"
