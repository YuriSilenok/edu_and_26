@echo off
chcp 65001 >nul
setlocal enableextensions

rem ============================================================================
rem  build.bat - только сборка Android-приложения (Windows cmd)
rem
rem  Использование (двойной клик или из cmd):
rem      build.bat                  - обычная сборка (assembleDebug)
rem      build.bat --clean          - полная пересборка (clean assembleDebug)
rem      build.bat -- <аргументы>   - доп. аргументы gradle после "--"
rem  Требования:
rem      - тулчейн в tools/ (JDK 17, Android SDK 34)
rem ============================================================================

rem --- Параметры (по умолчанию) ---
set "GRADLE_ARGS="

:parse
if "%~1"=="" goto :parsed
if /i "%~1"=="--clean" (
    set "GRADLE_ARGS=clean %GRADLE_ARGS%"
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

rem --- Корни проекта ---
set "SCRIPT_DIR=%~dp0"
set "ROOT=%SCRIPT_DIR%"
set "ANDROID_DIR=%ROOT%android"
set "TOOLS=%ROOT%tools"
set "JDK_DIR=%TOOLS%\jdk17\jdk-17.0.14+7"
set "SDK_DIR=%TOOLS%\android-sdk"
set "APK=%ANDROID_DIR%\build\outputs\apk\debug\pocom5-hello-world-debug.apk"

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
echo ^>^>^> Сборка APK...
call .\gradlew.bat %GRADLE_ARGS% assembleDebug
if errorlevel 1 goto :build_failed
cd /d "%ROOT%"

if not exist "%APK%" goto :apk_missing
echo.
echo APK готов: %APK%
goto :end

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