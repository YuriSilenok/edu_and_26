"""Игровая логика: веса, отпечатки, нормализация ответов, выбор вопроса.

ВЕСА:
  Диапазон веса — [0, 1000]. 0 означает «ученик знает вопрос назубок».
  Клиент — источник правды: он присылает готовое значение weight_after,
  а не «+1/−1». Сервер сохраняет его без пересчёта.
"""
from __future__ import annotations

import datetime as dt
import hashlib
import random
import uuid
from typing import List, Optional

from django.db.models import Count

from .constants import (
    WEIGHT_DEFAULT,
    WEIGHT_MAX,
    WEIGHT_MIN,
    client_now,
)
from .models import (
    Device,
    DeviceWeight,
    Question,
    QuestionShow,
    Subject,
    Topic,
)


def device_fingerprint(android_id: str) -> str:
    return hashlib.sha256((android_id or "").encode("utf-8")).hexdigest()


def normalize_math_answer(text: str) -> str:
    t = (text or "").strip()
    if not t:
        return ""
    try:
        num = float(t.replace(",", "."))
    except ValueError:
        return t.lower()
    if num == int(num):
        return str(int(num))
    return repr(num)


def success_weight(cur: int) -> int:
    """Вес после верного ответа: −1, но не ниже WEIGHT_MIN."""
    return max(WEIGHT_MIN, int(cur or WEIGHT_DEFAULT) - 1)


def failure_weight(cur: int) -> int:
    """Вес после неверного ответа: +1, но не выше WEIGHT_MAX."""
    return min(WEIGHT_MAX, int(cur or WEIGHT_DEFAULT) + 1)


def iso_utc(value: Optional[dt.datetime]) -> Optional[str]:
    if value is None:
        return None
    if value.tzinfo is None:
        value = value.astimezone()
    return value.astimezone(dt.timezone.utc).isoformat()


# ---------------------------------------------------------------------------
# Персональные веса
# ---------------------------------------------------------------------------
def device_weight(device: Device, question: Question) -> int:
    """Текущий вес вопроса для устройства.

    Если записи нет — WEIGHT_DEFAULT. Если в записи вес 0 — возвращаем 0
    (это валидное значение, «знает назубок»).
    """
    if device is None or device.id is None or question is None or question.id is None:
        return WEIGHT_DEFAULT
    row = (
        DeviceWeight.objects.filter(
            device_id=device.id, question_id=question.id
        ).first()
    )
    if row is None:
        return WEIGHT_DEFAULT
    w = row.weight if row.weight is not None else WEIGHT_DEFAULT
    return max(int(w), WEIGHT_MIN)


def set_device_weight(device: Device, question: Question, value: int) -> int:
    """Записать вес. Диапазон [0, 1000] — 0 допустим.

    updated_at проставляется явно, потому что update_or_create не применяет
    default к полям, которых нет в defaults.
    """
    if device is None or question is None:
        return WEIGHT_DEFAULT
    weight = min(max(int(value), WEIGHT_MIN), WEIGHT_MAX)
    DeviceWeight.objects.update_or_create(
        device_id=device.id,
        question_id=question.id,
        defaults={
            "weight": weight,
            "updated_at": client_now(),
        },
    )
    return weight


def reset_device_weights(device: Device, question: Optional[Question] = None) -> None:
    qs = DeviceWeight.objects.filter(device_id=device.id)
    if question is not None:
        qs = qs.filter(question_id=question.id)
    qs.delete()


# ---------------------------------------------------------------------------
# Показы вопросов
# ---------------------------------------------------------------------------
def record_question_show(
    device: Device, question: Question, token: str
) -> QuestionShow:
    return QuestionShow.objects.create(
        question_id=question.id,
        device_id=device.id,
        answer_token=token,
    )


def cleanup_old_shows(days: int = 30) -> None:
    cutoff = client_now() - dt.timedelta(days=days)
    QuestionShow.objects.filter(shown_at__lt=cutoff).delete()


# ---------------------------------------------------------------------------
# Выбор вопроса по весам с правилом 24 часов.
# Используется в /api/questions/start и /api/questions/answer —
# как fallback для клиентов, которые не держат локальный кэш.
# ---------------------------------------------------------------------------
def pick_weighted_question(
    device: Device, topic: Optional[Topic] = None
) -> Optional[Question]:
    if topic is None and device.topic_id:
        topic = Topic.objects.filter(id=device.topic_id).first()
    if topic is None:
        return None

    subject_id = topic.subject_id
    cutoff = client_now() - dt.timedelta(hours=24)

    questions: List[Question] = list(
        Question.objects.filter(topic__subject_id=subject_id, enabled=True)
    )
    if not questions:
        return None

    q_ids = [q.id for q in questions]
    weight_rows = DeviceWeight.objects.filter(
        device_id=device.id, question_id__in=q_ids
    )
    # 0 — валидный вес. random.choices корректно обрабатывает нулевые веса
    # (такие вопросы никогда не выбираются). Если сумма весов нулевая,
    # random.choices выбросит ошибку — предусматриваем fallback ниже.
    wmap = {r.question_id: max(int(r.weight), WEIGHT_MIN) for r in weight_rows}

    def weights(qs: List[Question]) -> List[int]:
        return [wmap.get(q.id, WEIGHT_DEFAULT) for q in qs]

    shown_ids = set(
        QuestionShow.objects.filter(
            device_id=device.id, shown_at__gte=cutoff
        ).values_list("question_id", flat=True)
    )

    candidates = [q for q in questions if q.id not in shown_ids]
    if candidates:
        ws = weights(candidates)
        if sum(ws) > 0:
            return random.choices(candidates, weights=ws, k=1)[0]
        # Все веса 0 — выбираем любой равновероятно.
        return random.choice(candidates)

    # Fallback: правило 24ч исчерпано — штрафуем самые частые показы
    counts = {
        row["question_id"]: row["cnt"]
        for row in (
            QuestionShow.objects.filter(
                device_id=device.id, shown_at__gte=cutoff
            )
            .values("question_id")
            .annotate(cnt=Count("id"))
        )
    }

    def fallback_weights(qs: List[Question]) -> List[int]:
        return [
            max(0, wmap.get(q.id, WEIGHT_DEFAULT) - counts.get(q.id, 0))
            for q in qs
        ]

    fallback_candidates = [q for q in questions if q.enabled]
    if not fallback_candidates:
        return None
    ws = fallback_weights(fallback_candidates)
    if sum(ws) > 0:
        return random.choices(fallback_candidates, weights=ws, k=1)[0]
    return random.choice(fallback_candidates)


# ---------------------------------------------------------------------------
# Хелперы для вьюх
# ---------------------------------------------------------------------------
def default_topic() -> Optional[Topic]:
    subj = Subject.objects.order_by("order_index").first()
    if not subj:
        return None
    return (
        Topic.objects.filter(subject_id=subj.id, enabled=True)
        .order_by("order_index")
        .first()
    )


def access_minutes(device: Device, question: Question) -> int:
    """Сколько минут даёт верный ответ. Минимум 1, даже если вес 0."""
    if question is None:
        return 0
    return max(1, device_weight(device, question))


def new_question_token() -> str:
    return str(uuid.uuid4())