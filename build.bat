@echo off
chcp 65001 >nul
setlocal enableextensions

rem ============================================================================
rem  build.bat - сборка Android-приложения (Windows cmd)
rem
rem  Использование (двойной клик или из cmd):
rem      build.bat                  - обычная сборка (assembleDebug)
rem      build.bat --clean          - полная пересборка (clean assembleDebug)
rem      build.bat --fresh          - жёсткая очистка: стоп демона Gradle,
rem                                   ручное удаление build/ + clean, затем сборка
rem      build.bat --set-apk-names  - включить версию в имя APK
rem      build.bat --version 1.2.3  - принудительная версия для сборки
rem      build.bat --install        - после сборки поставить APK на телефон
rem                                   (adb install -r; при конфликте подписи
rem                                   предложит удалить старую версию)
rem      build.bat -- <аргументы>   - доп. аргументы gradle после "--"
rem
rem  Можно комбинировать: build.bat --fresh --install
rem
rem  Требования:
rem      - тулчейн в tools/ (JDK 17, Android SDK 34)
rem      - для --install: adb в PATH или в tools\android-sdk\platform-tools\
rem ============================================================================

rem --- Параметры (по умолчанию) ---
set "GRADLE_ARGS="
set "VERSION_OVERRIDE="
set "DO_FRESH=0"
set "DO_INSTALL=0"
set "PKG=com.example.pocom5"

:parse
if "%~1"=="" goto :parsed
if /i "%~1"=="--clean" (
    set "GRADLE_ARGS=clean %GRADLE_ARGS%"
    shift
    goto :parse
)
if /i "%~1"=="--fresh" (
    set "DO_FRESH=1"
    shift
    goto :parse
)
if /i "%~1"=="--install" (
    set "DO_INSTALL=1"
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
if "%DO_FRESH%"=="1"  echo Режим: жёсткая очистка (--fresh)
if "%DO_INSTALL%"=="1" echo Режим: установка на устройство (--install)
echo.

rem --- Корни проекта ---
set "SCRIPT_DIR=%~dp0"
set "ROOT=%SCRIPT_DIR%"
set "ANDROID_DIR=%ROOT%android"
set "TOOLS=%ROOT%tools"
set "JDK_DIR=%TOOLS%\jdk17\jdk-17.0.14+7"
set "SDK_DIR=%TOOLS%\android-sdk"
set "APK_OUT_DIR=%ANDROID_DIR%\build\outputs\apk\debug"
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

cd /d "%ANDROID_DIR%" || goto :build_missing

rem ============================================================================
rem  Жёсткая очистка (--fresh)
rem  Останавливаем демон Gradle (мог закешировать старые пути/ресурсы),
rem  затем вручную сносим build/ и локальный .gradle/, чтобы гарантированно
rem  пересобрать всё с нуля. Это лечит ситуации, когда Gradle «не видит»
rem  новые ресурсы или подхватывает stale R.java с хардкод-ID.
rem ============================================================================
if "%DO_FRESH%"=="1" (
    echo ^>^>^> Жёсткая очистка...
    call .\gradlew.bat --stop >nul 2>&1
    echo     - удаляю %ANDROID_DIR%\build
    if exist "%ANDROID_DIR%\build" rd /s /q "%ANDROID_DIR%\build"
    if exist "%ANDROID_DIR%\app\build" (
        echo     - удаляю %ANDROID_DIR%\app\build
        rd /s /q "%ANDROID_DIR%\app\build"
    )
    echo     - удаляю %ANDROID_DIR%\.gradle
    if exist "%ANDROID_DIR%\.gradle" rd /s /q "%ANDROID_DIR%\.gradle"
    echo.
)

rem ============================================================================
rem  Удаляем старые APK из build/outputs/apk/debug перед сборкой.
rem  Иначе, если сборка вдруг не создаст новый файл (или создаст с другим
rem  именем), скрипт может найти и показать устаревший APK — и пользователь
rem  поставит не то, что собрал. Снос гарантирует, что найденный APK = свежий.
rem ============================================================================
if exist "%APK_OUT_DIR%" (
    echo ^>^>^> Удаляю старые APK из %APK_OUT_DIR%
    del /q "%APK_OUT_DIR%\*.apk" >nul 2>&1
    echo.
)

rem --- Сборка ---
echo ^>^>^> Сборка APK...
call .\gradlew.bat %GRADLE_ARGS% assembleDebug
if errorlevel 1 goto :build_failed
cd /d "%ROOT%"

rem --- Поиск собранного APK (имя зависит от флага --set-apk-names) ---
for /f "delims=" %%A in ('dir /b /s /o-d "%APK_OUT_DIR%\*.apk" 2^>nul') do set "APK=%%A"
if not defined APK goto :apk_missing

echo.
echo Версия сборки:
cd /d "%ANDROID_DIR%" && .\gradlew.bat -q printVersion %VERSION_OVERRIDE_GRADLE_ARG% 2>nul || echo (не удалось получить версию)
cd /d "%ROOT%"
echo.

rem --- Размер и время создания APK: сразу видно, что файл свежий ---
for %%F in ("%APK%") do (
    echo APK готов: %APK%
    echo Размер:    %%~zF байт
    echo Изменён:   %%~tF
)

rem ============================================================================
rem  Установка на устройство (--install)
rem  adb install -r поверх старой версии. Если конфликт подписи
rem  (INSTALL_FAILED_UPDATE_INCOMPATIBLE — самая частая причина ошибки
rem  «Пакет недействителен»), предлагаем удалить старую версию и поставить
rem  заново. Также предлагаем перезапустить лаунчер MIUI — он иногда держит
rem  старый виджет и показывает «Не удалось загрузить».
rem ============================================================================
if "%DO_INSTALL%"=="1" (
    echo.
    echo ^>^>^> Установка на устройство...
    call :find_adb
    if not defined ADB (
        echo [ПРЕДУПРЕЖДЕНИЕ] adb не найден ни в PATH, ни в %SDK_DIR%\platform-tools.
        echo Установите вручную: adb install -r "%APK%"
        goto :end
    )
    call "%ADB%" install -r "%APK%"
    if errorlevel 1 (
        echo.
        echo [ВНИМАНИЕ] Установка не удалась. Наиболее вероятная причина —
        echo            конфликт подписи: на телефоне уже стоит эта же
        echo            версия, подписанная другим ключом.
        choice /c YN /n /m "Удалить старую версию пакета %PKG% и поставить заново? [Y/N]: "
        if errorlevel 2 goto :install_skip
        echo.
        echo ^>^>^> Удаляю %PKG%...
        call "%ADB%" uninstall %PKG%
        echo.
        echo ^>^>^> Повторная установка...
        call "%ADB%" install "%APK%"
        if errorlevel 1 (
            echo.
            echo [ОШИБКА] Повторная установка тоже не удалась.
            echo Попробуйте:
            echo   1. На телефоне: Настройки ^-^> Приложения ^-^> Тренажёр математики ^-^> Удалить.
            echo   2. Если приложение — администратор устройства: Настройки ^-^>
            echo      Безопасность ^-^> Администраторы устройства ^-^> снять галочку.
            echo   3. adb shell dpm remove-active-admin %PKG%/%PKG%.AdminReceiver
            goto :end
        )
        echo.
        echo [OK] Установлено.
        echo.
        echo ^>^>^> Перезапускаю лаунчер MIUI (чтобы виджет подхватил новый провайдер)...
        call "%ADB%" shell am force-stop com.miui.home >nul 2>&1
    ) else (
        echo.
        echo [OK] Установлено.
    )
    echo.
    echo Подсказка: удалите старый виджет с рабочего стола и добавьте заново.
    echo Это нужно один раз — Android запоминает привязку виджета к провайдеру
    echo и после пересборки старая привязка может остаться со сломанными ID.
)

:install_skip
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

rem ---------------------------------------------------------------------------
rem  Поиск adb: сначала в PATH, потом в tools\android-sdk\platform-tools.
rem  Результат кладётся в переменную ADB (может остаться пустой).
rem ---------------------------------------------------------------------------
:find_adb
set "ADB="
for /f "delims=" %%A in ('where adb 2^>nul') do (
    if not defined ADB set "ADB=%%A"
)
if not defined ADB (
    if exist "%SDK_DIR%\platform-tools\adb.exe" set "ADB=%SDK_DIR%\platform-tools\adb.exe"
)
exit /b 0

:end
endlocal
exit /b 0