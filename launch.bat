@echo off
setlocal EnableDelayedExpansion
cd /d "%~dp0"

if exist ".venv\Scripts\pythonw.exe" (
    start "" ".venv\Scripts\pythonw.exe" run.py
    exit /b 0
)

if exist ".venv\Scripts\python.exe" (
    start "" ".venv\Scripts\python.exe" run.py
    exit /b 0
)

echo ============================================
echo   EzWEBP - First-Time Setup
echo ============================================
echo.

set "PY_CMD="
where py >nul 2>&1
if %errorlevel%==0 (
    py -3 -c "import sys; raise SystemExit(0 if sys.version_info >= (3,10) else 1)" >nul 2>&1
    if !errorlevel!==0 set "PY_CMD=py -3"
)

if not defined PY_CMD (
    where python >nul 2>&1
    if %errorlevel%==0 (
        python -c "import sys; raise SystemExit(0 if sys.version_info >= (3,10) else 1)" >nul 2>&1
        if !errorlevel!==0 set "PY_CMD=python"
    )
)

if not defined PY_CMD (
    echo [Error] Python 3.10 or newer was not found on this PC.
    echo.
    echo Please install Python from:
    echo   https://www.python.org/downloads/
    echo.
    echo Important: check "Add Python to PATH" during installation,
    echo then double-click launch.bat again.
    echo.
    pause
    exit /b 1
)

echo [1/3] Creating virtual environment...
%PY_CMD% -m venv ".venv"
if %errorlevel% neq 0 (
    echo [Error] Failed to create virtual environment.
    pause
    exit /b 1
)

echo [2/3] Upgrading pip...
".venv\Scripts\python.exe" -m pip install --upgrade pip --quiet

echo [3/3] Installing dependencies (this only runs once)...
".venv\Scripts\pip.exe" install -r "requirements.txt"
if %errorlevel% neq 0 (
    echo [Error] Dependency installation failed. Check your internet connection and try again.
    pause
    exit /b 1
)

echo.
echo Setup complete! Launching EzWEBP...
if exist ".venv\Scripts\pythonw.exe" (
    start "" ".venv\Scripts\pythonw.exe" run.py
) else (
    start "" ".venv\Scripts\python.exe" run.py
)
exit /b 0
