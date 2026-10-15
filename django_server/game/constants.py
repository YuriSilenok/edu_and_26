"""Константы проекта.

Единственное место, где задаются числовые правила веса и часовой пояс
клиента. Импортируется из models.py, logic.py, views.py — чтобы одна и
та же цифра не расползалась по проекту в нескольких местах.

Модуль НЕ импортирует ничего из game.* — иначе появится циклический
импорт (models ← views ← models и т.п.).
"""
from __future__ import annotations

import datetime as dt

# Диапазон веса вопроса.
#   WEIGHT_MIN = 0    — ученик знает вопрос назубок, вопрос больше не показывается;
#   WEIGHT_MAX = 1000 — совсем не знает;
#   WEIGHT_DEFAULT    — стартовый вес нового вопроса.
WEIGHT_MIN = 0
WEIGHT_MAX = 1000
WEIGHT_DEFAULT = 5

# Часовой пояс, в котором хранятся времена в БД.
# Все ученики — в одной зоне. При USE_TZ=False в БД лежат naïve datetime,
# и админка показывает их ровно так, как видел ученик.
CLIENT_TZ = dt.timezone(dt.timedelta(hours=3))   # МСК, UTC+3


def client_now() -> dt.datetime:
    """Текущее время в зоне клиента (МСК), naïve — как хранит БД."""
    return dt.datetime.now(CLIENT_TZ).replace(tzinfo=None)