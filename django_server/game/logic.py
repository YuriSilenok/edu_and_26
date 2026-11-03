"""Игровая логика."""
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

# Сколько последних ответов учитываем в среднем времени.
AVG_WINDOW = 20
# Значение по умолчанию для недостающих ответов.
AVG_DEFAULT_SECONDS = 5.0
# Множители для отметок времени.
TIME_MARK_1 = 1.1   # среднее + 10%
TIME_MARK_2 = 2.0   # среднее × 2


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
    return max(WEIGHT_MIN, int(cur or WEIGHT_DEFAULT) - 1)


def failure_weight(cur: int) -> int:
    return min(WEIGHT_MAX, int(cur or WEIGHT_DEFAULT) + 1)


def iso_utc(value: Optional[dt.datetime]) -> Optional[str]:
    if value is None:
        return None
    if value.tzinfo is None:
        value = value.astimezone()
    return value.astimezone(dt.timezone.utc).isoformat()


def device_weight(device: Device, question: Question) -> int:
    if device is None or device.id is None or question is None or question.id is None:
        return WEIGHT_DEFAULT
    row = DeviceWeight.objects.filter(
        device_id=device.id, question_id=question.id
    ).first()
    if row is None:
        return WEIGHT_DEFAULT
    w = row.weight if row.weight is not None else WEIGHT_DEFAULT
    return max(int(w), WEIGHT_MIN)


def set_device_weight(device: Device, question: Question, value: int) -> int:
    if device is None or question is None:
        return WEIGHT_DEFAULT
    weight = min(max(int(value), WEIGHT_MIN), WEIGHT_MAX)
    DeviceWeight.objects.update_or_create(
        device_id=device.id,
        question_id=question.id,
        defaults={"weight": weight, "updated_at": client_now()},
    )
    return weight


def reset_device_weights(device: Device, question: Optional[Question] = None) -> None:
    qs = DeviceWeight.objects.filter(device_id=device.id)
    if question is not None:
        qs = qs.filter(question_id=question.id)
    qs.delete()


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
# Среднее время ответа
# ---------------------------------------------------------------------------
def recompute_avg_answer_seconds(device: Device) -> float:
    """Пересчитать среднее время ответа по 20 последним ответам.

    Берём последние 20 QuestionShow с непустым answer_seconds.
    Если таких меньше 20 — недостающие считаются как AVG_DEFAULT_SECONDS (5с).
    Сохраняем результат в Device.avg_answer_seconds.
    """
    rows = (
        QuestionShow.objects.filter(
            device_id=device.id,
            answer_seconds__isnull=False,
        )
        .order_by("-answered_at")
        .values_list("answer_seconds", flat=True)[:AVG_WINDOW]
    )
    values = [float(v) for v in rows if v is not None]
    missing = AVG_WINDOW - len(values)
    if missing > 0:
        values.extend([AVG_DEFAULT_SECONDS] * missing)
    avg = sum(values) / AVG_WINDOW if values else AVG_DEFAULT_SECONDS
    device.avg_answer_seconds = avg
    device.save(update_fields=["avg_answer_seconds"])
    return avg


def get_avg_answer_seconds(device: Device) -> float:
    if device is None:
        return AVG_DEFAULT_SECONDS
    v = device.avg_answer_seconds
    if v is None or v <= 0:
        return AVG_DEFAULT_SECONDS
    return float(v)


def time_marks(avg_seconds: float) -> tuple:
    """Отметки времени: (t1, t2).

    t1 = avg * 1.1 — до этой границы вес не корректируется по времени.
    t2 = avg * 2.0 — после этой границы ответ считается просроченным.
    """
    t1 = max(0.1, avg_seconds * TIME_MARK_1)
    t2 = max(t1 + 0.1, avg_seconds * TIME_MARK_2)
    return t1, t2


# ---------------------------------------------------------------------------
# Применение ответа
# ---------------------------------------------------------------------------
def apply_answer_with_time(
    device: Device,
    question: Question,
    answer_text: str,
    answer_seconds: Optional[float],
    expired: bool = False,
) -> dict:
    """Применить ответ с учётом времени.

    Возвращает dict с полями:
      is_correct, correct_answer, new_weight, added_minutes, unlocked_until,
      time_penalty (0 / +1), expired.
    """
    correct = normalize_math_answer(answer_text) == normalize_math_answer(question.correct_answer)
    cur = device_weight(device, question)

    avg = get_avg_answer_seconds(device)
    t1, t2 = time_marks(avg)

    time_penalty = 0
    if expired:
        # Время вышло: считаем ответ неверным по времени, вес +1.
        time_penalty = 1
        correct = False
    elif answer_seconds is not None:
        if answer_seconds <= t1:
            time_penalty = 0
        elif answer_seconds <= t2:
            time_penalty = 1
        else:
            time_penalty = 1
            correct = False
            expired = True

    # Базовое изменение по верности: верно → −1, неверно → +1.
    if correct:
        minutes = max(1, cur)
        new_val = success_weight(cur)
    else:
        minutes = 0
        new_val = failure_weight(cur)

    # Дополнительный +1 за медленный ответ.
    new_val = min(WEIGHT_MAX, new_val + time_penalty)

    set_device_weight(device, question, new_val)

    if correct and not expired:
        now = client_now()
        base = (
            device.unlocked_until
            if device.unlocked_until and device.unlocked_until > now
            else now
        )
        device.unlocked_until = base + dt.timedelta(minutes=minutes)
        device.save(update_fields=["unlocked_until"])

    return {
        "is_correct": correct,
        "correct_answer": question.correct_answer,
        "new_weight": new_val,
        "added_minutes": minutes if correct and not expired else 0,
        "unlocked_until": iso_utc(device.unlocked_until),
        "time_penalty": time_penalty,
        "expired": expired,
    }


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
        return random.choice(candidates)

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