@echo off
setlocal
cd /d "%~dp0"

echo ============================================
echo   EzWEBP - Build Release (EXE + ZIP + Setup)
echo ============================================
echo.

if not exist ".venv\Scripts\python.exe" (
    echo [Error] Virtual environment not found. Run launch.bat first.
    pause
    exit /b 1
)

for /f "delims=" %%V in ('".venv\Scripts\python.exe" -c "from app import __version__; print(__version__)"') do set "APP_VER=%%V"
if "%APP_VER%"=="" (
    echo [Error] Could not read __version__ from app/__init__.py.
    pause
    exit /b 1
)
echo Building EzWEBP v%APP_VER%...
echo.

echo [1/4] Ensuring PyInstaller is installed...
".venv\Scripts\pip.exe" install --quiet --upgrade pyinstaller
if %errorlevel% neq 0 (
    echo [Error] Failed to install PyInstaller.
    pause
    exit /b 1
)

echo [2/4] Building dist\EzWEBP\EzWEBP.exe ...
".venv\Scripts\pyinstaller.exe" ^
    --onedir ^
    --windowed ^
    --noconfirm ^
    --clean ^
    --name "EzWEBP" ^
    --icon "app\ui\icon.ico" ^
    --add-data "app\ui;app\ui" ^
    --add-data "CHANGELOG.md;." ^
    --collect-data imageio_ffmpeg ^
    --collect-submodules yt_dlp ^
    run.py
if %errorlevel% neq 0 (
    echo [Error] PyInstaller build failed.
    pause
    exit /b 1
)

echo [3/4] Creating dist\EzWEBP-v%APP_VER%-win64.zip ...
powershell -NoProfile -Command "if (Test-Path 'dist\EzWEBP-v%APP_VER%-win64.zip') { Remove-Item 'dist\EzWEBP-v%APP_VER%-win64.zip' -Force }; Compress-Archive -Path 'dist\EzWEBP\*' -DestinationPath 'dist\EzWEBP-v%APP_VER%-win64.zip' -Force"
if %errorlevel% neq 0 (
    echo [Error] Failed to create portable zip.
    pause
    exit /b 1
)

echo [4/4] Building Inno Setup installer...
set "ISCC="
where ISCC.exe >nul 2>&1 && for /f "delims=" %%I in ('where ISCC.exe') do set "ISCC=%%I"
if "%ISCC%"=="" if exist "C:\Program Files (x86)\Inno Setup 6\ISCC.exe" set "ISCC=C:\Program Files (x86)\Inno Setup 6\ISCC.exe"
if "%ISCC%"=="" if exist "%LOCALAPPDATA%\Programs\Inno Setup 6\ISCC.exe" set "ISCC=%LOCALAPPDATA%\Programs\Inno Setup 6\ISCC.exe"

if "%ISCC%"=="" (
    echo [Note] Inno Setup (ISCC.exe) not found. Install with:
    echo        winget install JRSoftware.InnoSetup
    echo Portable zip is ready at dist\EzWEBP-v%APP_VER%-win64.zip
    pause
    exit /b 0
)

"%ISCC%" "/DMyAppVersion=%APP_VER%" installer.iss
if %errorlevel% neq 0 (
    echo [Error] Inno Setup compilation failed.
    pause
    exit /b 1
)

echo.
echo Done!
echo   Installer : dist\EzWEBP-Setup-v%APP_VER%.exe
echo   Portable  : dist\EzWEBP-v%APP_VER%-win64.zip
pause
