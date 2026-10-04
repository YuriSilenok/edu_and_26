@echo off
chcp 65001 >nul
setlocal enableextensions

rem ============================================================================
rem  install.bat - только установка готового APK на телефон (Windows cmd)
rem
rem  Использование (двойной клик или из cmd):
rem      install.bat           - установка собранного APK
rem      install.bat --no-run  - не запускать приложение после установки
rem  Требования:
rem      - тулчейн в tools/ (Android SDK 34 с platform-tools/adb.exe)
rem      - телефон подключён по USB, включён режим разработчика и USB-отладка
rem ============================================================================

rem --- Параметры (по умолчанию) ---
set "DO_RUN=1"

:parse
if "%~1"=="" goto :parsed
if /i "%~1"=="--no-run" set "DO_RUN=0"
shift
goto :parse

:parsed

rem --- Корни проекта ---
set "SCRIPT_DIR=%~dp0"
set "ROOT=%SCRIPT_DIR%"
set "ANDROID_DIR=%ROOT%android"
set "TOOLS=%ROOT%tools"
set "SDK_DIR=%TOOLS%\android-sdk"
set "ADB=%SDK_DIR%\platform-tools\adb.exe"
set "APK=%ANDROID_DIR%\build\outputs\apk\debug\pocom5-hello-world-debug.apk"
set "POM=com.example.pocom5"

echo Проект:  %ROOT%
echo.

rem --- Проверка тулчейна ---
if not exist "%SDK_DIR%" (
    echo [ОШИБКА] Android SDK не найден: %SDK_DIR%
    exit /b 1
)
if not exist "%ADB%" (
    echo [ОШИБКА] adb.exe не найден: %ADB%
    exit /b 1
)

set "ANDROID_HOME=%SDK_DIR%"
set "ANDROID_SDK_ROOT=%SDK_DIR%"

rem --- Проверка APK ---
if not exist "%APK%" goto :apk_missing
echo APK:      %APK%
echo.

rem --- Поиск устройства ---
echo ^>^>^> Поиск подключённого устройства...
set "DEV="
set "COUNT=0"
for /f "usebackq tokens=1,2" %%a in (`"%ADB%" devices 2^>nul`) do (
    if /i "%%b"=="device" (
        set /a COUNT+=1
        if not defined DEV set "DEV=%%a"
    )
)
if not defined DEV goto :no_device
if %COUNT% gtr 1 echo Предупреждение: найдено несколько устройств (%COUNT%^) - ставлю на первое.
echo Устройство:  %DEV%
echo.

rem --- Установка ---
echo ^>^>^> Установка APK на %DEV% ...
"%ADB%" -s %DEV% install -r "%APK%"
if errorlevel 1 goto :install_failed
echo Установка завершена успешно!
echo.

rem --- Проверка установки ---
echo ^>^>^> Проверка установки...
"%ADB%" -s %DEV% shell "ls /opt/apps" >"%TEMP%\apps.txt" 2>nul
if not exist "%TEMP%\apps.txt" goto :no_apps
findstr /i "%POM%" "%TEMP%\apps.txt" >nul
if not errorlevel 1 goto :found_apps
echo Папка приложения не найдена в /opt/apps (могла быть установлена по-другому).
goto :run_part

:no_apps
echo Папка приложения не найдена в /opt/apps (могла быть установлена по-другому).
goto :run_part

:found_apps
echo Приложение найдено в /opt/apps.
goto :run_part

:run_part
if "%DO_RUN%"=="1" goto :do_run
echo ^>^>^> Пропуск запуска (--no-run)
goto :end

:do_run
echo ^>^>^> Запуск...
"%ADB%" -s %DEV% shell "am start -a %POM%.MainActivity" >nul 2>&1
if errorlevel 1 goto :run_failed
echo Приложение запущено.
goto :end

:run_failed
echo Автозапуск не сработал - откройте «Тренажёр математики» вручную
echo через меню приложений телефона.
goto :end

:no_device
echo [ОШИБКА] Телефон не найден. Проверьте USB-подключение и включённую USB-отладку.
exit /b 1

:install_failed
echo [ОШИБКА] Установка не удалась.
exit /b 1

:apk_missing
echo [ОШИБКА] APK не найден: %APK%
echo Сначала соберите проект: build.bat
exit /b 1

:end
echo.
echo Готово! Если приложение не заработает - проверьте, что телефон и ПК
echo в одной Wi-Fi-сети, а сервер запущен (run_server.bat).

endlocal
exit /b 0