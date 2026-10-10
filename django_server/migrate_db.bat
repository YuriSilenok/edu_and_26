@echo off
rem Copies data from ../server/trainer.db (FastAPI) into ./trainer.db (Django).
rem Backs up existing Django DB first, then runs "migrate --fake-initial".
setlocal
cd /d "%~dp0"

set SRC=..\server\trainer.db
set DST=trainer.db

if not exist "%SRC%" (
    echo Error: source database not found: %SRC%
    echo.
    echo Expected layout:
    echo   edu_and_26\
    echo     server\trainer.db       ^<-- source
    echo     django_server\          ^<-- this script lives here
    exit /b 1
)

rem --- backup existing Django DB ------------------------------------------
if exist "%DST%" (
    for /f "usebackq" %%i in (`powershell -NoProfile -Command "Get-Date -Format yyyyMMdd_HHmmss"`) do set STAMP=%%i
    echo ==^> Backing up %DST% to %DST%.bak.%STAMP%
    copy /y "%DST%" "%DST%.bak.%STAMP%" >nul
    if errorlevel 1 exit /b 1
)

rem --- copy source over destination ---------------------------------------
echo ==^> Copying %SRC% to %DST%
copy /y "%SRC%" "%DST%" >nul
if errorlevel 1 exit /b 1

rem --- activate venv if present -------------------------------------------
if exist ".venv\Scripts\activate.bat" (
    call ".venv\Scripts\activate.bat"
)

rem --- apply Django own migrations without recreating game tables ---------
echo ==^> Applying Django migrations (--fake-initial)
python manage.py migrate --fake-initial
if errorlevel 1 (
    echo.
    echo FAILED. See hints below if the error mentions "table already exists":
    echo   * The source DB is missing one of: subjects, topics, questions,
    echo     devices, question_shows, device_weights.
    echo   * In that case use copy_data.py instead (see README).
    exit /b 1
)

echo.
echo Done. Data migrated from %SRC% to %DST%.
endlocal