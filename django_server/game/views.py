"""HTTP-вьюхи, повторяющие контракт FastAPI-версии.

Клиент-Android ожидает те же URL, тела запросов и структуры ответов.
Все вьюхи помечены @csrf_exempt — CSRF-защита тут не нужна (нет сессий).

ВРЕМЯ:
  Единственная точка правды по «текущему времени» на сервере — client_now()
  из constants.py. Все времена берутся в зоне клиента (МСК, UTC+3) и
  сохраняются как naïve.

ВЕСА:
  Диапазон — [0, 1000]. 0 допустим и означает «ученик знает назубок».
  Клиент присылает готовое значение weight_after, сервер сохраняет его
  как есть.

СПИСОК ВОПРОСОВ ДЛЯ КЛИЕНТА:
  GET /api/questions/list?fingerprint=...&min_total_weight=200
  Отдаёт вопросы по возрастанию id, пропуская те, у которых вес 0,
  пока сумма весов не наберёт не менее min_total_weight.
"""
from __future__ import annotations

import datetime as dt
import json
from typing import Any, Dict, Optional

from django.db import transaction
from django.db.models import Max
from django.http import HttpRequest, JsonResponse
from django.views.decorators.csrf import csrf_exempt
from django.views.decorators.http import require_http_methods

from .constants import (
    WEIGHT_DEFAULT,
    WEIGHT_MAX,
    WEIGHT_MIN,
    CLIENT_TZ,
    client_now,
)
from .logic import (
    access_minutes,
    cleanup_old_shows,
    default_topic,
    device_fingerprint,
    device_weight,
    failure_weight,
    iso_utc,
    new_question_token,
    normalize_math_answer,
    pick_weighted_question,
    record_question_show,
    set_device_weight,
    success_weight,
)
from .models import (
    Device,
    DeviceWeight,
    Question,
    QuestionShow,
    Topic,
)

# ---------------------------------------------------------------------------
# Хелперы
# ---------------------------------------------------------------------------
def _json(request: HttpRequest) -> Dict[str, Any]:
    try:
        return json.loads(request.body.decode("utf-8") or "{}")
    except (ValueError, UnicodeDecodeError):
        return {}


def _err(status: int, detail: str) -> JsonResponse:
    return JsonResponse({"detail": detail}, status=status)


def _require(body: Dict[str, Any], *fields: str) -> Optional[JsonResponse]:
    for f in fields:
        if f not in body or body[f] is None:
            return _err(422, f"field required: {f}")
    return None


def _get_device(fingerprint: str) -> Optional[Device]:
    return Device.objects.filter(fingerprint=fingerprint).first()


def _get_or_create_device(fingerprint: str) -> Device:
    dev = Device.objects.filter(fingerprint=fingerprint).first()
    if dev is not None:
        return dev

    topic = default_topic()
    dev, _created = Device.objects.get_or_create(
        fingerprint=fingerprint,
        defaults={
            "subject_id": topic.subject_id if topic else None,
            "topic_id": topic.id if topic else None,
        },
    )
    return dev


def _parse_answered_at(item: Dict[str, Any]) -> dt.datetime:
    ms = item.get("answered_at_ms")
    if ms is not None:
        try:
            utc_dt = dt.datetime.fromtimestamp(int(ms) / 1000.0, tz=dt.timezone.utc)
            return utc_dt.astimezone(CLIENT_TZ).replace(tzinfo=None)
        except (TypeError, ValueError, OSError):
            pass

    return client_now()


def _serialize_question(device: Device, q: Question, token: str = "") -> Dict[str, Any]:
    per_w = device_weight(device, q)
    return {
        "question_id": q.id,
        "text": q.text,
        "weight": per_w,
        "minutes": max(1, per_w),
        "answer_token": token,
    }


def _extend_unlock(device: Device, minutes: int) -> None:
    now = client_now()
    base = (
        device.unlocked_until
        if device.unlocked_until and device.unlocked_until > now
        else now
    )
    device.unlocked_until = base + dt.timedelta(minutes=minutes)
    device.save(update_fields=["unlocked_until"])


def _find_show(device: Device, token: str) -> Optional[QuestionShow]:
    return QuestionShow.objects.filter(
        answer_token=token, device_id=device.id
    ).first()


def _apply_answer(device: Device, q: Question, answer_text: str) -> Dict[str, Any]:
    """Пересчёт веса по правилу +1/−1.

    Используется как fallback, если клиент не прислал weight_after.
    """
    correct = normalize_math_answer(answer_text) == normalize_math_answer(q.correct_answer)
    cur = device_weight(device, q)

    minutes = 0
    if correct:
        minutes = access_minutes(device, q)
        new_val = set_device_weight(device, q, success_weight(cur))
        _extend_unlock(device, minutes)
    else:
        new_val = set_device_weight(device, q, failure_weight(cur))

    return {
        "is_correct": correct,
        "correct_answer": q.correct_answer,
        "new_weight": new_val,
        "added_minutes": minutes,
        "unlocked_until": iso_utc(device.unlocked_until),
    }


# ---------------------------------------------------------------------------
# POST /api/register
# ---------------------------------------------------------------------------
@csrf_exempt
@require_http_methods(["POST"])
def api_register(request: HttpRequest) -> JsonResponse:
    body = _json(request)
    android_id = body.get("android_id", "") or ""
    name = body.get("name", "") or ""

    fingerprint = device_fingerprint(android_id)
    dev = _get_device(fingerprint)
    if dev is None:
        topic = default_topic()
        dev = Device.objects.create(
            fingerprint=fingerprint,
            name=name,
            subject_id=topic.subject_id if topic else None,
            topic_id=topic.id if topic else None,
            unlocked_until=None,
        )

    return JsonResponse(
        {
            "fingerprint": dev.fingerprint,
            "registered": True,
            "topic_id": dev.topic_id,
            "topic_name": dev.topic.name if dev.topic else None,
            "subject_name": dev.subject.name if dev.subject else None,
        }
    )


# ---------------------------------------------------------------------------
# GET /api/questions/list
#
# Один запрос — весь рабочий список вопросов для клиента.
#
# Отдаём вопросы текущего предмета устройства по возрастанию id.
# Пропускаем вопросы, у которых вес 0 (ученик знает назубок).
# Набираем, пока сумма весов не достигнет min_total_weight (по умолчанию 200).
#
# Формат ответа:
#   {
#     "questions": [
#       { "question_id": 1, "text": "...", "correct_answer": "...", "weight": 5 },
#       ...
#     ],
#     "total_weight": 215,
#     "min_total_weight": 200,
#     "subject_id": 1,
#     "topic_id": 2,
#   }
# ---------------------------------------------------------------------------
@require_http_methods(["GET"])
def api_questions_list(request: HttpRequest) -> JsonResponse:
    fingerprint = request.GET.get("fingerprint")
    if not fingerprint:
        return _err(422, "field required: fingerprint")

    dev = _get_or_create_device(fingerprint)

    try:
        min_total = int(request.GET.get("min_total_weight", "200"))
    except (TypeError, ValueError):
        min_total = 200
    if min_total <= 0:
        min_total = 200

    if dev.subject_id:
        base_qs = Question.objects.filter(
            enabled=True, topic__subject_id=dev.subject_id
        )
    else:
        base_qs = Question.objects.none()

    # Веса этого устройства по всем вопросам предмета.
    weight_map = {
        r.question_id: max(int(r.weight), WEIGHT_MIN)
        for r in DeviceWeight.objects.filter(device_id=dev.id)
    }

    questions = list(base_qs.order_by("id"))
    payload = []
    total_weight = 0

    for q in questions:
        w = weight_map.get(q.id, WEIGHT_DEFAULT)
        if w <= 0:
            continue
        payload.append(
            {
                "question_id": q.id,
                "text": q.text,
                "correct_answer": q.correct_answer,
                "weight": w,
            }
        )
        total_weight += w
        if total_weight >= min_total:
            break

    return JsonResponse(
        {
            "questions": payload,
            "total_weight": total_weight,
            "min_total_weight": min_total,
            "subject_id": dev.subject_id,
            "topic_id": dev.topic_id,
        }
    )


# ---------------------------------------------------------------------------
# POST /api/questions/start
# ---------------------------------------------------------------------------
@csrf_exempt
@require_http_methods(["POST"])
def api_questions_start(request: HttpRequest) -> JsonResponse:
    body = _json(request)
    err = _require(body, "fingerprint")
    if err:
        return err

    dev = _get_or_create_device(body["fingerprint"])

    topic = Topic.objects.filter(id=dev.topic_id).first() if dev.topic_id else None
    if topic is None or not topic.enabled:
        topic = default_topic()
        if topic is None:
            return _err(400, "Нет доступных тем")
        dev.topic_id = topic.id
        dev.subject_id = topic.subject_id
        dev.save(update_fields=["topic_id", "subject_id"])

    q = pick_weighted_question(dev, topic)
    if q is None:
        return _err(400, "Нет доступных вопросов")

    token = new_question_token()
    record_question_show(dev, q, token)

    return JsonResponse(
        {
            "topic_id": q.topic_id,
            "topic_name": q.topic.name if q.topic else None,
            "question": _serialize_question(dev, q, token),
        }
    )


# ---------------------------------------------------------------------------
# POST /api/questions/answer
# ---------------------------------------------------------------------------
@csrf_exempt
@require_http_methods(["POST"])
def api_questions_answer(request: HttpRequest) -> JsonResponse:
    body = _json(request)
    err = _require(body, "fingerprint")
    if err:
        return err

    dev = _get_or_create_device(body["fingerprint"])

    q: Optional[Question] = None
    show: Optional[QuestionShow] = None

    answer_token = body.get("answer_token") or ""
    question_id = body.get("question_id")

    if answer_token:
        show = _find_show(dev, answer_token)
        if show is not None:
            q = Question.objects.filter(id=show.question_id).first()
            if show.answered_at is not None:
                next_data = _serialize_question(dev, q) if q else None
                return JsonResponse(
                    {
                        "question_id": q.id if q else None,
                        "is_correct": None,
                        "correct_answer": q.correct_answer if q else None,
                        "new_weight": device_weight(dev, q) if q else None,
                        "already_answered": True,
                        "next_question": next_data,
                        "answer_result": {
                            "unlocked_until": iso_utc(dev.unlocked_until),
                            "added_minutes": 0,
                        },
                    }
                )
    elif question_id is not None:
        q = Question.objects.filter(id=question_id).first()

    if q is None:
        return _err(404, "Вопрос не найден")

    answer_text = body.get("answer_text", "") or ""

    with transaction.atomic():
        result = _apply_answer(dev, q, answer_text)

        if show is not None:
            show.answered_at = _parse_answered_at(body)
            show.save(update_fields=["answered_at"])

        next_question = pick_weighted_question(dev)
        next_data = None
        if next_question is not None:
            next_token = new_question_token()
            record_question_show(dev, next_question, next_token)
            next_data = _serialize_question(dev, next_question, next_token)

    return JsonResponse(
        {
            "question_id": q.id,
            "is_correct": result["is_correct"],
            "correct_answer": result["correct_answer"],
            "new_weight": result["new_weight"],
            "already_answered": False,
            "next_question": next_data,
            "answer_result": result,
        }
    )


# ---------------------------------------------------------------------------
# POST /api/questions/sync
# ---------------------------------------------------------------------------
@csrf_exempt
@require_http_methods(["POST"])
def api_questions_sync(request: HttpRequest) -> JsonResponse:
    body = _json(request)
    err = _require(body, "fingerprint")
    if err:
        return err

    dev = _get_or_create_device(body["fingerprint"])

    items = body.get("items") or []

    cleanup_old_shows()

    results = []
    added_minutes = 0

    with transaction.atomic():
        for item in items:
            token = item.get("answer_token") or ""
            item_qid = item.get("question_id")
            answer_text = item.get("answer_text", "") or ""
            weight_after = item.get("weight_after")

            answered_at = _parse_answered_at(item)

            show = _find_show(dev, token) if token else None

            if show is None:
                if item_qid is None:
                    results.append({"answer_token": token, "status": "skipped"})
                    continue
                q_remote = Question.objects.filter(id=item_qid).first()
                if q_remote is None:
                    results.append({"answer_token": token, "status": "skipped"})
                    continue
                show = record_question_show(
                    dev, q_remote, token or new_question_token()
                )
            elif show.answered_at is not None:
                results.append(
                    {"answer_token": show.answer_token or token, "status": "skipped"}
                )
                continue

            q = Question.objects.filter(id=show.question_id).first()
            if q is None:
                results.append({"answer_token": token, "status": "skipped"})
                continue

            result = _apply_answer(dev, q, answer_text)

            if weight_after is not None:
                try:
                    w = int(weight_after)
                    w = min(max(w, WEIGHT_MIN), WEIGHT_MAX)
                    set_device_weight(dev, q, w)
                    result["new_weight"] = w
                except (TypeError, ValueError):
                    pass

            show.answered_at = answered_at
            show.save(update_fields=["answered_at"])

            if result["is_correct"]:
                added_minutes += result["added_minutes"]

            results.append(
                {
                    "answer_token": show.answer_token or token,
                    "status": "applied",
                    "question_id": q.id,
                    "is_correct": result["is_correct"],
                    "correct_answer": result["correct_answer"],
                    "new_weight": result["new_weight"],
                    "answered_at": answered_at.isoformat(sep=" "),
                }
            )

    return JsonResponse(
        {
            "applied": sum(1 for r in results if r["status"] == "applied"),
            "skipped": sum(1 for r in results if r["status"] == "skipped"),
            "added_minutes": added_minutes,
            "unlocked_until": iso_utc(dev.unlocked_until),
            "results": results,
        }
    )


# ---------------------------------------------------------------------------
# GET /api/questions/cache
# ---------------------------------------------------------------------------
@require_http_methods(["GET"])
def api_questions_cache(request: HttpRequest) -> JsonResponse:
    fingerprint = request.GET.get("fingerprint")
    if not fingerprint:
        return _err(422, "field required: fingerprint")

    dev = _get_or_create_device(fingerprint)

    if dev.subject_id:
        base_qs = Question.objects.filter(
            enabled=True, topic__subject_id=dev.subject_id
        )
    else:
        base_qs = Question.objects.none()

    total = base_qs.count()
    max_id = base_qs.aggregate(m=Max("id"))["m"] or 0
    version = f"{total}:{max_id}"

    meta_only = (request.GET.get("meta_only") or "").lower() in ("1", "true", "yes")
    if meta_only:
        return JsonResponse(
            {
                "subject_id": dev.subject_id,
                "topic_id": dev.topic_id,
                "total": total,
                "version": version,
            }
        )

    try:
        offset = int(request.GET.get("offset", "0"))
    except (TypeError, ValueError):
        offset = 0
    try:
        limit = int(request.GET.get("limit", "500"))
    except (TypeError, ValueError):
        limit = 500
    if offset < 0:
        offset = 0
    if limit <= 0:
        limit = 500
    if limit > 1000:
        limit = 1000

    page = list(base_qs.order_by("id")[offset:offset + limit])

    q_ids = [q.id for q in page]
    weight_map = {}
    if q_ids:
        weight_map = {
            r.question_id: max(int(r.weight), WEIGHT_MIN)
            for r in DeviceWeight.objects.filter(
                device_id=dev.id, question_id__in=q_ids
            )
        }

    payload = []
    for q in page:
        w = weight_map.get(q.id, WEIGHT_DEFAULT)
        payload.append(
            {
                "question_id": q.id,
                "text": q.text,
                "correct_answer": q.correct_answer,
                "weight": w,
                "minutes": max(1, w),
                "topic_name": q.topic.name if q.topic else None,
            }
        )

    next_offset = offset + len(page)
    if next_offset >= total:
        next_offset = None

    return JsonResponse(
        {
            "subject_id": dev.subject_id,
            "topic_id": dev.topic_id,
            "total": total,
            "version": version,
            "offset": offset,
            "limit": limit,
            "next_offset": next_offset,
            "questions": payload,
        }
    )


# ---------------------------------------------------------------------------
# GET /api/state
# ---------------------------------------------------------------------------
@require_http_methods(["GET"])
def api_state(request: HttpRequest) -> JsonResponse:
    fingerprint = request.GET.get("fingerprint")
    if not fingerprint:
        return _err(422, "field required: fingerprint")

    dev = _get_or_create_device(fingerprint)

    return JsonResponse(
        {
            "fingerprint": dev.fingerprint,
            "name": dev.name,
            "topic_id": dev.topic_id,
            "topic_name": dev.topic.name if dev.topic else None,
            "subject_name": dev.subject.name if dev.subject else None,
        }
    )


# ---------------------------------------------------------------------------
# GET /api/weights, POST /api/weights
# ---------------------------------------------------------------------------
@csrf_exempt
def api_weights(request: HttpRequest) -> JsonResponse:
    if request.method == "GET":
        return _api_weights_get(request)
    if request.method == "POST":
        return _api_weights_update(request)
    return _err(405, "Method not allowed")


def _api_weights_get(request: HttpRequest) -> JsonResponse:
    fingerprint = request.GET.get("fingerprint")
    if not fingerprint:
        return _err(422, "field required: fingerprint")

    dev = _get_or_create_device(fingerprint)

    ids_param = (request.GET.get("question_ids") or "").strip()
    qids = []
    if ids_param:
        try:
            qids = [int(x) for x in ids_param.split(",") if x.strip()]
        except ValueError:
            return _err(422, "question_ids must be comma-separated integers")

    qs = DeviceWeight.objects.filter(device_id=dev.id)
    if qids:
        qs = qs.filter(question_id__in=qids)

    weights = {r.question_id: max(int(r.weight), WEIGHT_MIN) for r in qs}
    if qids:
        for qid in qids:
            weights.setdefault(qid, WEIGHT_DEFAULT)

    return JsonResponse(
        {
            "weights": weights,
            "default_weight": WEIGHT_DEFAULT,
            "min_weight": WEIGHT_MIN,
        }
    )


def _api_weights_update(request: HttpRequest) -> JsonResponse:
    body = _json(request)
    err = _require(body, "fingerprint")
    if err:
        return err

    dev = _get_or_create_device(body["fingerprint"])

    weights = body.get("weights") or {}
    if isinstance(weights, dict):
        try:
            pairs = [(int(k), int(v)) for k, v in weights.items()]
        except (TypeError, ValueError):
            return _err(422, "weights keys/values must be integers")
    elif isinstance(weights, list):
        try:
            pairs = [
                (int(it.get("question_id")), int(it.get("weight", WEIGHT_DEFAULT)))
                for it in weights
            ]
        except (TypeError, ValueError, AttributeError):
            return _err(422, "weights items must contain question_id/weight")
    else:
        return _err(422, "weights must be a dict or list")

    if not pairs:
        return JsonResponse({"updated": 0})

    incoming_ids = list({qid for qid, _ in pairs})
    valid_ids = set(
        Question.objects.filter(id__in=incoming_ids)
        .values_list("id", flat=True)
    )
    pairs = [(qid, w) for qid, w in pairs if qid in valid_ids]
    if not pairs:
        return JsonResponse({"updated": 0})

    pairs = [(qid, min(max(int(w), WEIGHT_MIN), WEIGHT_MAX)) for qid, w in pairs]

    existing = {
        r.question_id: r
        for r in DeviceWeight.objects.filter(
            device_id=dev.id, question_id__in=[qid for qid, _ in pairs]
        )
    }

    to_create = []
    to_update = []
    now = client_now()
    for qid, w in pairs:
        row = existing.get(qid)
        if row is None:
            to_create.append(DeviceWeight(
                device_id=dev.id,
                question_id=qid,
                weight=w,
                updated_at=now,
            ))
        elif row.weight != w:
            row.weight = w
            row.updated_at = now
            to_update.append(row)

    with transaction.atomic():
        if to_create:
            DeviceWeight.objects.bulk_create(to_create, batch_size=500)
        if to_update:
            DeviceWeight.objects.bulk_update(
                to_update, ["weight", "updated_at"], batch_size=500
            )

    return JsonResponse({"updated": len(to_create) + len(to_update)})


# ---------------------------------------------------------------------------
# GET /api/questions/batch
# ---------------------------------------------------------------------------
@require_http_methods(["GET"])
def api_questions_batch(request: HttpRequest) -> JsonResponse:
    fingerprint = request.GET.get("fingerprint")
    if not fingerprint:
        return _err(422, "field required: fingerprint")

    dev = _get_or_create_device(fingerprint)

    try:
        from_id = int(request.GET.get("from_id", "0"))
    except (TypeError, ValueError):
        from_id = 0
    if from_id < 0:
        from_id = 0

    try:
        count = int(request.GET.get("count", "10"))
    except (TypeError, ValueError):
        count = 10
    if count <= 0:
        count = 10
    if count > 100:
        count = 100

    if dev.subject_id:
        base_qs = Question.objects.filter(
            enabled=True, topic__subject_id=dev.subject_id
        )
    else:
        base_qs = Question.objects.none()

    max_id = base_qs.aggregate(m=Max("id"))["m"] or 0

    page = list(base_qs.filter(id__gte=from_id).order_by("id")[: count + 1])
    has_more = len(page) > count
    if has_more:
        page = page[:count]

    q_ids = [q.id for q in page]
    weight_map = {}
    if q_ids:
        weight_map = {
            r.question_id: max(int(r.weight), WEIGHT_MIN)
            for r in DeviceWeight.objects.filter(
                device_id=dev.id, question_id__in=q_ids
            )
        }

    payload = []
    for q in page:
        w = weight_map.get(q.id, WEIGHT_DEFAULT)
        payload.append(
            {
                "question_id": q.id,
                "text": q.text,
                "correct_answer": q.correct_answer,
                "weight": w,
                "minutes": max(1, w),
                "topic_name": q.topic.name if q.topic else None,
            }
        )

    if page:
        next_from_id = page[-1].id + 1
    else:
        next_from_id = from_id

    return JsonResponse(
        {
            "questions": payload,
            "next_from_id": next_from_id,
            "has_more": has_more,
            "max_id": max_id,
        }
    )


# ---------------------------------------------------------------------------
# GET /api/questions/max_id
# ---------------------------------------------------------------------------
@require_http_methods(["GET"])
def api_questions_max_id(request: HttpRequest) -> JsonResponse:
    fingerprint = request.GET.get("fingerprint")
    if not fingerprint:
        return _err(422, "field required: fingerprint")

    dev = _get_or_create_device(fingerprint)

    if dev.subject_id:
        base_qs = Question.objects.filter(
            enabled=True, topic__subject_id=dev.subject_id
        )
    else:
        base_qs = Question.objects.none()

    max_id = base_qs.aggregate(m=Max("id"))["m"] or 0
    return JsonResponse({"max_id": max_id})