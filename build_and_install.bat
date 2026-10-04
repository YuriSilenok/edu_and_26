@echo off
chcp 65001 >nul
setlocal enableextensions

rem ============================================================================
rem  build_and_install.bat - собрать и установить приложение на телефон за один шаг
rem
rem  Использование (двойной клик или из cmd):
rem      build_and_install.bat                     - собрать + установить + запустить
rem      build_and_install.bat --clean             - полная пересборка (clean)
rem      build_and_install.bat --no-run            - не запускать после установки
rem      build_and_install.bat --clean --no-run    - пересобрать, установить, не запускать
rem      build_and_install.bat -- --stacktrace     - доп. аргументы gradle после "--"
rem
rem  Это тонкая обёртка: сначала вызывается build.bat (сборка), затем,
rem  если сборка успешна, install.bat (установка).
rem ============================================================================

rem --- Корни проекта ---
set "SCRIPT_DIR=%~dp0"

rem --- Разделяем аргументы: для build.bat и для install.bat ---
set "BUILD_ARGS="
set "INSTALL_ARGS="

:parse
if "%~1"=="" goto :parsed
if /i "%~1"=="--no-run" (
    set "INSTALL_ARGS=%INSTALL_ARGS% --no-run"
) else (
    set "BUILD_ARGS=%BUILD_ARGS% %~1"
)
shift
goto :parse
:parsed

rem --- Шаг 1: сборка ---
echo.
echo ============================================
echo   Шаг 1/2: сборка APK (build.bat)
echo ============================================
echo.
call "%SCRIPT_DIR%build.bat" %BUILD_ARGS%
if errorlevel 1 (
    echo.
    echo [ОШИБКА] Сборка не удалась - установка отменена.
    exit /b 1
)

rem --- Шаг 2: установка ---
echo.
echo ============================================
echo   Шаг 2/2: установка на телефон (install.bat)
echo ============================================
echo.
call "%SCRIPT_DIR%install.bat" %INSTALL_ARGS%
if errorlevel 1 (
    echo.
    echo [ОШИБКА] Установка не удалась.
    exit /b 1
)

endlocal
exit /b 0