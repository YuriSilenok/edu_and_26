@echo off
chcp 65001 >nul
setlocal enableextensions

rem ============================================================================
rem  build.bat - только сборка Android-приложения (Windows cmd)
rem
rem  Использование (двойной клик или из cmd):
rem      build.bat                  - обычная сборка (assembleDebug)
rem      build.bat --clean          - полная пересборка (clean assembleDebug)
rem      build.bat --set-apk-names  - включить версию в имя APK
rem                                  (pocom5-hello-world-0.<N>.0-debug.apk)
rem      build.bat --version 1.2.3  - принудительная версия для сборки
rem      build.bat -- <аргументы>   - доп. аргументы gradle после "--"
rem  Требования:
rem      - тулчейн в tools/ (JDK 17, Android SDK 34)
rem ============================================================================

rem --- Параметры (по умолчанию) ---
set "GRADLE_ARGS="
set "VERSION_OVERRIDE="

:parse
if "%~1"=="" goto :parsed
if /i "%~1"=="--clean" (
    set "GRADLE_ARGS=clean %GRADLE_ARGS%"
    shift
    goto :parse
)
if /i "%~1"=="--set-apk-names" (
    set "GRADLE_ARGS=%GRADLE_ARGS% -Pset.apk.names=true"
    shift
    goto :parse
)
if /i "%~1"=="--version" (
    if "%~2"=="" goto :usage
    set "VERSION_OVERRIDE=%~2"
    shift
    shift
    goto :parse
)
if "%~1"=="--" goto :readargs
set "GRADLE_ARGS=%GRADLE_ARGS% %~1"
shift
goto :parse

:readargs
shift
if "%~1"=="" goto :parsed
set "GRADLE_ARGS=%GRADLE_ARGS% %~1"
goto :readargs

:parsed

if defined VERSION_OVERRIDE set "GRADLE_ARGS=%GRADLE_ARGS% -Pversion.override=%VERSION_OVERRIDE%"
rem То же самое, но только для printVersion (без лишних args)
if defined VERSION_OVERRIDE (set "VERSION_OVERRIDE_GRADLE_ARG=-Pversion.override=%VERSION_OVERRIDE%") else set "VERSION_OVERRIDE_GRADLE_ARG="

rem --- Вывод информации о версии ---
if defined VERSION_OVERRIDE (
    echo Версия задана вручную:  %VERSION_OVERRIDE%
) else (
    echo Версия определяется автоматически из git.
)
echo.

rem --- Корни проекта ---
set "SCRIPT_DIR=%~dp0"
set "ROOT=%SCRIPT_DIR%"
set "ANDROID_DIR=%ROOT%android"
set "TOOLS=%ROOT%tools"
set "JDK_DIR=%TOOLS%\jdk17\jdk-17.0.14+7"
set "SDK_DIR=%TOOLS%\android-sdk"
set "APK="

echo Проект:  %ROOT%
echo.

rem --- Проверка тулчейна ---
if not exist "%JDK_DIR%" (
    echo [ОШИБКА] JDK не найден: %JDK_DIR%
    exit /b 1
)
if not exist "%SDK_DIR%" (
    echo [ОШИБКА] Android SDK не найден: %SDK_DIR%
    exit /b 1
)

set "JAVA_HOME=%JDK_DIR%"
set "ANDROID_HOME=%SDK_DIR%"
set "ANDROID_SDK_ROOT=%SDK_DIR%"

rem --- Сборка ---
cd /d "%ANDROID_DIR%" || goto :build_missing
echo.
echo ^>^>^> Сборка APK...
call .\gradlew.bat %GRADLE_ARGS% assembleDebug
if errorlevel 1 goto :build_failed
cd /d "%ROOT%"

rem --- Поиск собранного APK (имя зависит от флага --set-apk-names) ---
for /f "delims=" %%A in ('dir /b /s /o-d "%ANDROID_DIR%\build\outputs\apk\debug\*.apk" 2^>nul') do set "APK=%%A"
if not defined APK goto :apk_missing
echo.
echo Версия сборки:
cd /d "%ANDROID_DIR%" && .\gradlew.bat -q printVersion %VERSION_OVERRIDE_GRADLE_ARG% 2>nul || echo (не удалось получить версию)
cd /d "%ROOT%"
echo.
echo APK готов: %APK%
goto :end

:usage
echo [ОШИБКА] После --version нужно указать номер версии.
echo Пример: %~nx0 --version 1.2.3
exit /b 1

:build_missing
echo [ОШИБКА] Нет папки: %ANDROID_DIR%
exit /b 1

:build_failed
echo [ОШИБКА] Сборка не удалась.
exit /b 1

:apk_missing
echo [ОШИБКА] APK не найден: %APK%
exit /b 1

:end
endlocal
exit /b 0