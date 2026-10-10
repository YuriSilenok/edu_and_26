@echo off
rem Deploy Django math trainer from scratch (Windows).
rem If trainer.db from FastAPI version exists - migrate it (--fake-initial).
setlocal
cd /d "%~dp0"

where python >nul 2>&1
if errorlevel 1 (
    echo Error: python not found. Install Python 3.10+ and retry.
    exit /b 1
)

if not exist ".venv" (
    echo ==^> Creating virtual environment .venv
    python -m venv .venv
    if errorlevel 1 exit /b 1
)

call ".venv\Scripts\activate.bat"

echo ==^> Upgrading pip
python -m pip install --upgrade pip >nul

echo ==^> Installing requirements
pip install -r requirements.txt
if errorlevel 1 exit /b 1

if exist "trainer.db" (
    echo ==^> Found existing trainer.db - migrating with --fake-initial
    python manage.py migrate --fake-initial
) else (
    echo ==^> No database found - creating fresh schema
    python manage.py migrate
)
if errorlevel 1 exit /b 1

echo.
echo Done.
echo   Start server:  run.bat
echo   Admin user:    .venv\Scripts\python manage.py createsuperuser
endlocal