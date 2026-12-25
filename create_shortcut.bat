@echo off
setlocal
cd /d "%~dp0"

echo ============================================
echo   EzWEBP - Create Desktop & Start Shortcuts
echo ============================================
echo.

if not exist ".venv\Scripts\python.exe" (
    echo Virtual environment not found. Run launch.bat first to set up EzWEBP.
    pause
    exit /b 1
)

".venv\Scripts\python.exe" "scripts\create_shortcut.py"
echo.
pause
