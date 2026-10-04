@echo off
chcp 65001 >nul
setlocal enabledelayedexpansion

rem ============================================================================
rem  run_server.bat - запуск FastAPI-сервера тренажера (Windows cmd)
rem
rem  Использование (двойной клик или из cmd):
rem      run_server.bat                - запуск в текущем окне (видно логи)
rem      run_server.bat --background   - запуск в фоне (лог в %TEMP%\server.log)
rem      run_server.bat --check        - проверить, отвечает ли сервер
rem      run_server.bat --stop         - остановить фоновый сервер
rem      run_server.bat --no-install   - не доустанавливать зависимости
rem
rem  Что делает:
rem      1. проверяет Python и зависимости (fastapi, uvicorn, ...)
rem      2. показывает IP ПК в локальной сети (адрес для телефона и админки)
rem      3. проверяет, что порт 4499 свободен
rem      4. запускает uvicorn на 0.0.0.0:4499
rem      5. после старта проверяет, что сервер отвечает
rem ============================================================================

rem --- Параметры (по умолчанию) ---
set "MODE="
set "DO_INSTALL=1"

:parse
if "%~1"=="" goto :parsed
if /i "%~1"=="--background" (
    set "MODE=background"
) else if /i "%~1"=="--check" (
    set "MODE=check"
) else if /i "%~1"=="--stop" (
    set "MODE=stop"
) else if /i "%~1"=="--no-install" (
    set "DO_INSTALL=0"
)
shift
goto :parse
:parsed

rem --- Корни проекта ---
set "SCRIPT_DIR=%~dp0"
set "SERVER_DIR=%SCRIPT_DIR%server"
set "LOG_FILE=%TEMP%\server.log"
set "PID_FILE=%TEMP%\server.pid"
set "PORT=4499"
set "LAN=localhost"

if not exist "%SERVER_DIR%\run.py" (
    echo [ОШИБКА] Не найден server\run.py. Запускайте скрипт из папки проекта.
    exit /b 1
)

rem --- Python ---
set "PY="
for %%P in (python python3 py) do (
    where %%P >nul 2>&1 && set "PY=%%P" && goto :pyfound
)
echo [ОШИБКА] Python не найден. Установите Python 3.8+ и добавьте в PATH.
exit /b 1
:pyfound

rem --- Определяем IP в локальной сети ---
set "LAN_EXPR=import socket;s=socket.socket(socket.AF_INET,socket.SOCK_DGRAM);s.connect(('8.8.8.8',80));print(s.getsockname()[0])"
for /f "usebackq delims=" %%i in (`%PY% -c "%LAN_EXPR%" 2^>nul`) do set "LAN=%%i"
if "%LAN%"=="" set "LAN=localhost"

rem --- Режим --check ---
if /i "%MODE%"=="check" goto :check
rem --- Режим --stop ---
if /i "%MODE%"=="stop" goto :stop

rem --- 1. Зависимости ---
echo ^>^>^> Проверка зависимостей...
%PY% -c "import fastapi, uvicorn, sqlalchemy, jinja2" >nul 2>&1
if errorlevel 1 goto :need_install
echo Зависимости в порядке.
echo.

rem --- 2. Порт ---
echo IP ПК в локальной сети: %LAN%  ^(публичный адрес сервера: http://xn--e1afhclgq.xn--p1ai:4499 / силенок.рф:4499^)
netstat -ano 2>nul | findstr ":%PORT%" | findstr /i "listen" >nul
if not errorlevel 1 goto :port_busy

rem --- 3. Запуск ---
if /i "%MODE%"=="background" goto :start_background

echo ^>^>^> Запуск в текущем окне. Остановка - Ctrl+C.
echo     Админка:      http://localhost:%PORT%/admin
echo     Для телефона: http://%LAN%:%PORT%
echo.
cd /d "%SERVER_DIR%"
%PY% run.py
exit /b %errorlevel%

rem ===== Подрежимы =================================================================

:check
set "LAN_EXPR2=import socket;s=socket.socket(socket.AF_INET,socket.SOCK_DGRAM);s.connect(('8.8.8.8',80));print(s.getsockname()[0])"
for /f "usebackq delims=" %%i in (`%PY% -c "%LAN_EXPR2%" 2^>nul`) do set "LAN=%%i"
if "%LAN%"=="" set "LAN=localhost"
curl -s -m 2 http://localhost:%PORT%/admin >nul 2>&1
if errorlevel 1 goto :check_fail
echo Сервер ОТВЕЧАЕТ на %LAN%:%PORT%
echo   Админка:      http://localhost:%PORT%/admin
echo   Для телефона: http://%LAN%:%PORT%
exit /b 0

:check_fail
echo Сервер НЕ запущен (порт %PORT% не отвечает^).
exit /b 1

:stop
if exist "%PID_FILE%" (
    set /p spid=<"%PID_FILE%"
    taskkill /PID !spid! /F >nul 2>&1
    echo Фоновый сервер остановлен.
    del "%PID_FILE%" >nul 2>&1
    exit /b 0
)
netstat -ano 2>nul | findstr ":%PORT%" | findstr /i "listen" >nul
if errorlevel 1 goto :stop_none
for /f "usebackq tokens=5" %%p in (`netstat -ano ^| findstr ":%PORT%" ^| findstr /i "listen"`) do (
    taskkill /PID %%p /F >nul 2>&1 && echo Остановлен PID %%p
)
exit /b 0

:stop_none
echo Сервер и так не запущен.
exit /b 0

:need_install
if "%DO_INSTALL%"=="1" goto :do_install
echo [ОШИБКА] Зависимости не установлены, а указан --no-install.
echo          Сделайте: cd server ^&^& python -m pip install -r requirements.txt
exit /b 1

:do_install
echo Не хватает пакетов - устанавливаю из requirements.txt ...
%PY% -m pip install -r requirements.txt
if errorlevel 1 (
    echo [ОШИБКА] pip install не удался.
    exit /b 1
)
echo Зависимости установлены.
echo.

:port_busy
echo [ОШИБКА] Порт %PORT% уже занят - похоже, сервер уже запущен.
echo   Проверьте: %~nx0 --check
echo   Остановить: %~nx0 --stop
exit /b 1

:start_background
echo ^>^>^> Запуск в фоне (лог: %LOG_FILE%^)
cd /d "%SERVER_DIR%"
rem --- запуск в отдельном окне cmd c редиректом: не блокирует вызывающий ---
start "math-server" /min cmd /c "%PY% run.py > %LOG_FILE% 2>&1"
if errorlevel 1 goto :bg_fail
rem --- ждём готовности (ping-пауза, т.к. timeout.exe перехватывается Git Bash) ---
set "TRY=0"
:bg_wait
set /a TRY+=1
if %TRY% gtr 10 goto :bg_fail
ping -n 2 127.0.0.1 >nul
curl -s -m 2 http://localhost:%PORT%/admin >nul 2>&1
if errorlevel 1 goto :bg_wait
echo Сервер запущен в фоне (попытка %TRY%^) — OK.
goto :summary

:bg_fail
echo Не удалось поднять сервер. Лог:
type "%LOG_FILE%" 2>nul
exit /b 1

:summary
echo.
echo  -------------------------------------------
echo   Сервер:     http://xn--e1afhclgq.xn--p1ai:%PORT%  (силенок.рф)
echo   Админка:    http://xn--e1afhclgq.xn--p1ai:%PORT%/admin
echo   По LAN:     http://%LAN%:%PORT%
echo   Проверка:   http://xn--e1afhclgq.xn--p1ai:%PORT%/api/state?fingerprint=test
echo   Лог:        %LOG_FILE%
echo   Остановка:  run_server.bat --stop
echo  -------------------------------------------
endlocal
exit /b 0