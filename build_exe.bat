@echo off
setlocal
cd /d "%~dp0"

echo ============================================
echo   EzWEBP - Build Standalone EXE
echo ============================================
echo.

if not exist ".venv\Scripts\python.exe" (
    echo Virtual environment not found. Run launch.bat first to set up EzWEBP.
    pause
    exit /b 1
)

echo [1/2] Ensuring PyInstaller is installed...
".venv\Scripts\pip.exe" install --upgrade pyinstaller
if %errorlevel% neq 0 (
    echo [Error] Failed to install PyInstaller.
    pause
    exit /b 1
)

echo.
echo [2/2] Building dist\EzWEBP\EzWEBP.exe ...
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
    echo.
    echo [Error] Build failed.
    pause
    exit /b 1
)

echo.
echo Done! Zip up the "dist\EzWEBP" folder to share with friends (no Python needed).
pause
