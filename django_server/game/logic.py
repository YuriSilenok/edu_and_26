"""Игровая логика: веса, отпечатки, нормализация ответов, выбор вопроса."""
from __future__ import annotations

import datetime as dt
import hashlib
import random
import uuid
from typing import List, Optional

from django.db.models import Count

from .models import (
    CLIENT_TZ,
    DEFAULT_WEIGHT,
    MIN_WEIGHT,
    Device,
    DeviceWeight,
    Question,
    QuestionShow,
    Subject,
    Topic,
)

# ---------------------------------------------------------------------------
# Пользовательские константы (совместимы с SQLAlchemy-версией)
# ---------------------------------------------------------------------------
MAX_WEIGHT = 1000


def client_now() -> dt.datetime:
    """Текущее время в зоне клиента (МСК), naïve — как хранит БД.

    Используется везде, где нужно «сейчас»: и в дефолтах моделей, и в
    сравнениях cutoff. Единственная точка правды по «текущему времени» —
    чтобы всё в проекте было в одной зоне и не требовало конвертаций.
    """
    return dt.datetime.now(CLIENT_TZ).replace(tzinfo=None)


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
    return max(MIN_WEIGHT, int(cur or DEFAULT_WEIGHT) - 1)


def failure_weight(cur: int) -> int:
    return min(MAX_WEIGHT, int(cur or DEFAULT_WEIGHT) + 1)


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
    if device is None or device.id is None or question is None or question.id is None:
        return DEFAULT_WEIGHT
    row = (
        DeviceWeight.objects.filter(
            device_id=device.id, question_id=question.id
        ).first()
    )
    if row is None:
        return int(DEFAULT_WEIGHT)
    return max(int(row.weight or DEFAULT_WEIGHT), MIN_WEIGHT)


def set_device_weight(device: Device, question: Question, value: int) -> int:
    if device is None or question is None:
        return DEFAULT_WEIGHT
    weight = min(max(int(value), MIN_WEIGHT), MAX_WEIGHT)
    # updated_at проставляем ЯВНО: update_or_create не применяет default
    # к полям, которых нет в defaults, — без этого при обновлении старой
    # записи осталась бы старая отметка времени.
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
# Выбор вопроса по весам (аналог random.choices) с правилом 24 часов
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
    wmap = {r.question_id: max(int(r.weight), MIN_WEIGHT) for r in weight_rows}

    def weights(qs: List[Question]) -> List[int]:
        return [wmap.get(q.id, DEFAULT_WEIGHT) for q in qs]

    shown_ids = set(
        QuestionShow.objects.filter(
            device_id=device.id, shown_at__gte=cutoff
        ).values_list("question_id", flat=True)
    )

    candidates = [q for q in questions if q.id not in shown_ids]
    if candidates:
        return random.choices(candidates, weights=weights(candidates), k=1)[0]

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
            max(MIN_WEIGHT, wmap.get(q.id, DEFAULT_WEIGHT) - counts.get(q.id, 0))
            for q in qs
        ]

    fallback_candidates = [q for q in questions if q.enabled]
    if not fallback_candidates:
        return None
    return random.choices(
        fallback_candidates, weights=fallback_weights(fallback_candidates), k=1
    )[0]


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
    if question is None:
        return 0
    return max(1, device_weight(device, question))


def new_question_token() -> str:
    return str(uuid.uuid4())