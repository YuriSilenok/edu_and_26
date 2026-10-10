#!/usr/bin/env bash
# Разворачивает Django-версию тренажёра с нуля.
# Если найдёт trainer.db от FastAPI-версии — мигрирует её (--fake-initial).
set -e

cd "$(dirname "$0")"

PYTHON="${PYTHON:-python3}"

if ! command -v "$PYTHON" >/dev/null 2>&1; then
    echo "Ошибка: python3 не найден. Установите Python 3.10+ и повторите."
    exit 1
fi

if [ ! -d ".venv" ]; then
    echo "==> Создаю виртуальное окружение .venv"
    "$PYTHON" -m venv .venv
fi

# shellcheck disable=SC1091
source .venv/bin/activate

echo "==> Обновляю pip"
python -m pip install --upgrade pip >/dev/null

echo "==> Устанавливаю зависимости"
pip install -r requirements.txt

DB_FILE="trainer.db"
if [ -f "$DB_FILE" ]; then
    echo "==> Найдена существующая БД $DB_FILE — мигрирую схему (--fake-initial)"
    python manage.py migrate --fake-initial
else
    echo "==> БД не найдена — создаю новую схему"
    python manage.py migrate
fi

echo
echo "Готово."
echo "  Запуск сервера:  ./run.sh"
echo "  Админка:         python manage.py createsuperuser  (для /admin/)"