#!/usr/bin/env bash
#
# Установка и запуск FastAPI-сервера «Тренажёра по математике» на Ubuntu/Debian.
#
# Способы запуска:
#   1) Из уже склонированного репозитория:
#        cd <репо>/server && bash install_ubuntu.sh
#
#   2) Сразу с клонированием:
#        bash install_ubuntu.sh https://github.com/ВАШ_ЛОГИН/РЕПО.git [каталог]
#
# Флаги:
#   --service   настроить автозапуск через systemd (юнит trainer.service),
#               открыть порт 4499/tcp в ufw и запустить сервер как службу.
#
# Без --service сервер запускается в foreground (Ctrl+C — остановить).
#
set -euo pipefail

# ── разбор аргументов ────────────────────────────────────────────────────────
SERVICE=0
REPO_URL=""
DEST_DIR=""
for arg in "$@"; do
    case "$arg" in
        --service)
            SERVICE=1
            ;;
        http://*|https://*|git@*)
            REPO_URL="$arg"
            ;;
        *)
            if [ -z "$DEST_DIR" ]; then
                DEST_DIR="$arg"
            else
                echo "Неизвестный аргумент: $arg" >&2
                exit 1
            fi
            ;;
    esac
done

SUDO=""
if [ "$(id -u)" -ne 0 ]; then
    SUDO="sudo"
fi

# ── определяем папку серверной части ────────────────────────────────────────
if [ -n "$REPO_URL" ]; then
    # вариант 2: клонируем репозиторий и работаем с его server/
    [ -n "$DEST_DIR" ] || DEST_DIR="$(basename "$REPO_URL" .git)"
    if [ ! -d "$DEST_DIR/.git" ]; then
        git clone "$REPO_URL" "$DEST_DIR" || { echo "Не удалось склонировать $REPO_URL" >&2; exit 1; }
    fi
    cd "$DEST_DIR/server" || { echo "В репозитории нет папки server/" >&2; exit 1; }
else
    # вариант 1: скрипт лежит в server/ рабочей копии
    SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
    cd "$SCRIPT_DIR" || exit 1
fi
echo "→ Папка сервера: $PWD"

# ── системные зависимости ───────────────────────────────────────────────────
echo "→ Установка python3, python3-venv, python3-pip"
$SUDO apt-get update -y
$SUDO apt-get install -y python3 python3-venv python3-pip

# ── виртуальное окружение + зависимости проекта ─────────────────────────────
if [ ! -d venv ]; then
    python3 -m venv venv
fi
# shellcheck disable=SC1091
. ./venv/bin/activate
python -m pip install --upgrade pip
pip install -r requirements.txt

# ── файрвол: открываем порт 4499 ─────────────────────────────────────────────
if [ "$SERVICE" = 1 ] && command -v ufw >/dev/null 2>&1; then
    $SUDO ufw allow 4499/tcp && echo "→ Порт 4499/tcp открыт в ufw"
fi

# ── systemd-автозапуск или запуск в foreground ───────────────────────────────
if [ "$SERVICE" = 1 ]; then
    UNIT="trainer.service"
    TMP_UNIT="/tmp/$UNIT"
    sed -e "s#__USER__#$(id -un)#g" \
        -e "s#__GROUP__#$(id -gn)#g" \
        -e "s#__DIR__#$PWD#g" \
        "$PWD/$UNIT" > "$TMP_UNIT"
    $SUDO cp "$TMP_UNIT" "/etc/systemd/system/$UNIT"
    rm -f "$TMP_UNIT"
    $SUDO systemctl daemon-reload
    $SUDO systemctl enable --now "$UNIT" 2>/dev/null || true
    $SUDO systemctl restart "$UNIT"
    echo "→ Сервер запущен как служба:"
    echo "    systemctl status $UNIT"
    echo "    Админка: http://<IP-сервера>:4499/admin"
else
    echo "→ Запуск сервера: python run.py (Ctrl+C — остановить)"
    exec python run.py
fi