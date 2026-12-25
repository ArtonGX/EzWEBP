@echo off
setlocal
cd /d "%~dp0"

echo ============================================
echo   EzWEBP - Update
echo ============================================
echo.

if exist ".git" (
    where git >nul 2>&1
    if %errorlevel%==0 (
        git diff --quiet >nul 2>&1
        if %errorlevel%==0 (
            echo [1/2] Checking for app updates via git...
            git pull --ff-only origin main
            if %errorlevel% neq 0 (
                echo [Note] Could not fast-forward git branch. Continuing with dependency updates...
            )
        ) else (
            echo [1/2] Local edits detected - skipping git pull to keep your changes safe.
        )
    ) else (
        echo [1/2] Git not found - skipping code update.
    )
) else (
    echo [1/2] Not a git clone - skipping code update.
)

if not exist ".venv\Scripts\python.exe" (
    echo.
    echo Virtual environment not found. Run launch.bat first to set up EzWEBP.
    pause
    exit /b 1
)

echo.
echo [2/2] Updating yt-dlp and dependencies (keeps X/Twitter downloads working)...
".venv\Scripts\python.exe" -m pip install --upgrade yt-dlp
".venv\Scripts\pip.exe" install --upgrade -r "requirements.txt"

echo.
echo Update finished! You can launch EzWEBP with launch.bat.
pause
