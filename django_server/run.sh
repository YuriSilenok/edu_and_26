#!/usr/bin/env bash
set -e
cd "$(dirname "$0")"

if [ -d ".venv" ]; then
    # shellcheck disable=SC1091
    source .venv/bin/activate
fi

exec python manage.py runserver 0.0.0.0:4499