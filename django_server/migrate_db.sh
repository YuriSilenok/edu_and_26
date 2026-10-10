#!/usr/bin/env bash
# chmod +x migrate_db.sh
# Copies data from ../server/trainer.db (FastAPI) into ./trainer.db (Django).
# Backs up existing Django DB first, then runs "migrate --fake-initial".
set -e

cd "$(dirname "$0")"

SRC="../server/trainer.db"
DST="trainer.db"

if [ ! -f "$SRC" ]; then
    echo "Error: source database not found: $SRC"
    echo
    echo "Expected layout:"
    echo "  edu_and_26/"
    echo "    server/trainer.db       <-- source"
    echo "    django_server/          <-- this script lives here"
    exit 1
fi

# --- backup existing Django DB --------------------------------------------
if [ -f "$DST" ]; then
    STAMP=$(date +%Y%m%d_%H%M%S)
    echo "==> Backing up $DST to $DST.bak.$STAMP"
    cp -p "$DST" "$DST.bak.$STAMP"
fi

# --- copy source over destination -----------------------------------------
echo "==> Copying $SRC to $DST"
cp -p "$SRC" "$DST"

# --- activate venv if present ---------------------------------------------
if [ -d ".venv" ]; then
    # shellcheck disable=SC1091
    source .venv/bin/activate
fi

# --- apply Django own migrations without recreating game tables -----------
echo "==> Applying Django migrations (--fake-initial)"
if ! python manage.py migrate --fake-initial; then
    echo
    echo "FAILED. See hints below if the error mentions 'table already exists':"
    echo "  * The source DB is missing one of: subjects, topics, questions,"
    echo "    devices, question_shows, device_weights."
    echo "  * In that case use copy_data.py instead (see README)."
    exit 1
fi

echo
echo "Done. Data migrated from $SRC to $DST."