"""FastAPI-сервер тренажёра по математике для ученика 4 класса.

API:
  POST /api/register            — авторегистрация по отпечатку устройства
  POST /api/questions/start     — получить вопрос активного списка ученика
  POST /api/questions/answer    — ответить на вопрос
  GET  /api/state               — состояние устройства

Админ-панель (веб): предметы, темы, вопросы, устройства, статистика.
"""
from __future__ import annotations

import datetime as dt
import uuid
from typing import List, Optional

from fastapi import Depends, FastAPI, HTTPException, Request
from fastapi.responses import HTMLResponse, RedirectResponse
from fastapi.templating import Jinja2Templates
from pydantic import BaseModel
from sqlalchemy import func as sqlfunc
from sqlalchemy.orm import Session

import database as dbmod
from database import (
    DEFAULT_WEIGHT,
    Device,
    DeviceWeight,
    Question,
    QuestionShow,
    Subject,
    Topic,
    cleanup_old_shows,
    device_fingerprint,
    device_weight,
    failure_weight,
    mark_show_answered,
    normalize_math_answer,
    pick_weighted_question,
    record_question_show,
    reset_device_weights,
    set_device_weight,
    success_weight,
)

app = FastAPI(title="Тренажёр по математике", version="2.1")
templates = Jinja2Templates(directory="templates")
templates.env.globals["now"] = dt.datetime.now


# ==========================================================================
# Общие хелперы
# ==========================================================================
def access_minutes(db: Session, device: Device, q: Question) -> int:
    """Сколько минут доступа добавляет верный ответ на этот вопрос."""
    if q is None:
        return 0
    w = device_weight(db, device, q)
    return max(1, w)


def _iso_utc(value: Optional[dt.datetime]) -> Optional[str]:
    """Сериализует момент времени в ISO-8601 с явным часовым поясом UTC."""
    if value is None:
        return None
    if value.tzinfo is None:
        value = value.astimezone()
    return value.astimezone(dt.timezone.utc).isoformat()


def get_db():
    db = dbmod.SessionLocal()
    try:
        yield db
    finally:
        db.close()


def get_device(db: Session, fingerprint: str) -> Device:
    dev = db.query(Device).filter_by(fingerprint=fingerprint).first()
    if dev is None:
        raise HTTPException(status_code=404, detail="Устройство не зарегистрировано")
    return dev


def compute_stats(db: Session) -> dict:
    """Общая статистика для дашборда и страницы /admin/stats."""
    now = dt.datetime.now()
    c24 = now - dt.timedelta(hours=24)
    c7d = now - dt.timedelta(days=7)

    total_subjects = db.query(Subject).count()
    total_topics = db.query(Topic).count()
    total_questions = db.query(Question).count()
    enabled_questions = db.query(Question).filter(Question.enabled.is_(True)).count()
    total_devices = db.query(Device).count()
    active_devices = (
        db.query(Device).filter(Device.unlocked_until > now).count()
    )
    total_shows = db.query(QuestionShow).count()
    answered_shows = (
        db.query(QuestionShow).filter(QuestionShow.answered_at.isnot(None)).count()
    )
    total_weights = db.query(DeviceWeight).count()
    shows_24h = db.query(QuestionShow).filter(QuestionShow.shown_at >= c24).count()
    answers_24h = (
        db.query(QuestionShow).filter(QuestionShow.answered_at >= c24).count()
    )
    shows_7d = db.query(QuestionShow).filter(QuestionShow.shown_at >= c7d).count()
    answers_7d = (
        db.query(QuestionShow).filter(QuestionShow.answered_at >= c7d).count()
    )

    avg_w = db.query(sqlfunc.avg(DeviceWeight.weight)).scalar()
    avg_w = round(float(avg_w), 2) if avg_w is not None else float(DEFAULT_WEIGHT)

    answer_rate = round(100.0 * answered_shows / total_shows, 1) if total_shows else 0.0

    return {
        "total_subjects": total_subjects,
        "total_topics": total_topics,
        "total_questions": total_questions,
        "enabled_questions": enabled_questions,
        "total_devices": total_devices,
        "active_devices": active_devices,
        "total_shows": total_shows,
        "answered_shows": answered_shows,
        "total_weights": total_weights,
        "shows_24h": shows_24h,
        "answers_24h": answers_24h,
        "shows_7d": shows_7d,
        "answers_7d": answers_7d,
        "avg_weight": avg_w,
        "answer_rate": answer_rate,
    }


# --------------------------------------------------------------------------
# Схемы запросов
# --------------------------------------------------------------------------
class RegisterIn(BaseModel):
    android_id: str = ""
    name: str = ""


class QuestionStartIn(BaseModel):
    fingerprint: str


class AnswerIn(BaseModel):
    fingerprint: str
    question_id: Optional[int] = None
    answer_text: str = ""
    seconds: Optional[float] = None
    answer_token: Optional[str] = None


class SyncItem(BaseModel):
    answer_token: str = ""
    answer_text: str = ""
    seconds: Optional[float] = None
    question_id: Optional[int] = None


class SyncIn(BaseModel):
    fingerprint: str
    items: Optional[List[SyncItem]] = []


# --------------------------------------------------------------------------
# Игровые хелперы
# --------------------------------------------------------------------------
def default_topic(db: Session) -> Optional[Topic]:
    """Первая включённая тема первого предмета."""
    subj = db.query(Subject).order_by(Subject.order_index).first()
    if not subj:
        return None
    return (
        db.query(Topic)
        .filter(Topic.subject_id == subj.id, Topic.enabled.is_(True))
        .order_by(Topic.order_index)
        .first()
    )


# --------------------------------------------------------------------------
# API устройства
# --------------------------------------------------------------------------
@app.post("/api/register")
def register(body: RegisterIn, db: Session = Depends(get_db)):
    fingerprint = device_fingerprint(body.android_id)
    dev = db.query(Device).filter_by(fingerprint=fingerprint).first()
    if dev is None:
        topic = default_topic(db)
        dev = Device(
            fingerprint=fingerprint,
            name=body.name or "",
            subject_id=topic.subject_id if topic else None,
            topic_id=topic.id if topic else None,
            unlocked_until=None,
        )
        db.add(dev)
        db.commit()
        db.refresh(dev)
    return {
        "fingerprint": dev.fingerprint,
        "registered": True,
        "topic_id": dev.topic_id,
        "topic_name": dev.topic.name if dev.topic else None,
        "subject_name": dev.subject.name if dev.subject else None,
    }


def serialize_question(db: Session, device: Device, q: Question, token: str = ""):
    per_w = device_weight(db, device, q)
    return {
        "question_id": q.id,
        "text": q.text,
        "weight": per_w,
        "minutes": max(1, per_w),
        "answer_token": token,
    }


@app.post("/api/questions/start")
def questions_start(body: QuestionStartIn, db: Session = Depends(get_db)):
    dev = get_device(db, body.fingerprint)
    topic = db.query(Topic).get(dev.topic_id) if dev.topic_id else None
    if topic is None or not topic.enabled:
        topic = default_topic(db)
        if topic is None:
            raise HTTPException(status_code=400, detail="Нет доступных тем")
        dev.topic_id = topic.id
        dev.subject_id = topic.subject_id
        db.commit()

    q = pick_weighted_question(db, dev, topic)
    if q is None:
        raise HTTPException(status_code=400, detail="Нет доступных вопросов")

    token = str(uuid.uuid4())
    record_question_show(db, dev, q, token)
    db.commit()

    return {
        "topic_id": q.topic_id,
        "topic_name": q.topic.name if q.topic else None,
        "question": serialize_question(db, dev, q, token),
    }


def _extend_unlock(db: Session, dev: Device, minutes: int) -> None:
    base = (
        dev.unlocked_until
        if dev.unlocked_until and dev.unlocked_until > dt.datetime.now()
        else dt.datetime.now()
    )
    dev.unlocked_until = base + dt.timedelta(minutes=minutes)


def _find_show(db: Session, dev: Device, token: str) -> Optional[QuestionShow]:
    return (
        db.query(QuestionShow)
        .filter(QuestionShow.answer_token == token, QuestionShow.device_id == dev.id)
        .first()
    )


def _has_recent_answer(db: Session, dev: Device, question_id: int, days: int = 7) -> bool:
    cutoff = dt.datetime.now() - dt.timedelta(days=days)
    return (
        db.query(QuestionShow)
        .filter(
            QuestionShow.device_id == dev.id,
            QuestionShow.question_id == question_id,
            QuestionShow.answered_at.isnot(None),
            QuestionShow.answered_at >= cutoff,
        )
        .first()
        is not None
    )


def _is_answered(show: QuestionShow) -> bool:
    return show.answered_at is not None


def apply_answer(db: Session, dev: Device, q: Question, answer_text: str):
    correct = normalize_math_answer(answer_text) == normalize_math_answer(q.correct_answer)
    cur = device_weight(db, dev, q)

    minutes = 0
    if correct:
        minutes = access_minutes(db, dev, q)
        set_device_weight(db, dev, q, success_weight(cur))
        _extend_unlock(db, dev, minutes)
    else:
        set_device_weight(db, dev, q, failure_weight(cur))

    db.commit()
    new_w = device_weight(db, dev, q)

    return {
        "is_correct": correct,
        "correct_answer": q.correct_answer,
        "new_weight": new_w,
        "added_minutes": minutes,
        "unlocked_until": _iso_utc(dev.unlocked_until),
    }


@app.post("/api/questions/answer")
def questions_answer(body: AnswerIn, db: Session = Depends(get_db)):
    dev = get_device(db, body.fingerprint)

    q = None
    show = None

    if body.answer_token:
        show = _find_show(db, dev, body.answer_token)
        if show is not None:
            q = db.query(Question).get(show.question_id)
            if _is_answered(show):
                next_data = serialize_question(db, dev, q) if q else None
                return {
                    "question_id": q.id if q else None,
                    "is_correct": None,
                    "correct_answer": q.correct_answer if q else None,
                    "new_weight": device_weight(db, dev, q) if q else None,
                    "already_answered": True,
                    "next_question": next_data,
                    "answer_result": {
                        "unlocked_until": _iso_utc(dev.unlocked_until),
                        "added_minutes": 0,
                    },
                }
    elif body.question_id is not None:
        q = db.query(Question).get(body.question_id)

    if q is None:
        raise HTTPException(status_code=404, detail="Вопрос не найден")

    result = apply_answer(db, dev, q, body.answer_text)

    if show is not None:
        show.answered_at = dt.datetime.now()
        db.commit()

    next_question = pick_weighted_question(db, dev)
    next_data = None
    if next_question is not None:
        next_token = str(uuid.uuid4())
        record_question_show(db, dev, next_question, next_token)
        db.commit()
        next_data = serialize_question(db, dev, next_question, next_token)

    return {
        "question_id": q.id,
        "is_correct": result["is_correct"],
        "correct_answer": result["correct_answer"],
        "new_weight": result["new_weight"],
        "already_answered": False,
        "next_question": next_data,
        "answer_result": result,
    }


@app.post("/api/questions/sync")
def questions_sync(body: SyncIn, db: Session = Depends(get_db)):
    dev = get_device(db, body.fingerprint)
    cleanup_old_shows(db)
    results = []
    added_minutes = 0

    for item in body.items:
        show = _find_show(db, dev, item.answer_token) if item.answer_token else None
        if show is None:
            if item.question_id is not None and not _has_recent_answer(db, dev, item.question_id):
                q_remote = db.query(Question).get(item.question_id)
                if q_remote is None:
                    results.append({"answer_token": item.answer_token or "", "status": "skipped"})
                    continue
                show = record_question_show(
                    db, dev, q_remote, item.answer_token or str(uuid.uuid4())
                )
                db.commit()
            else:
                results.append({"answer_token": item.answer_token or "", "status": "skipped"})
                continue

        if _is_answered(show):
            results.append(
                {
                    "answer_token": item.answer_token or str(show.answer_token),
                    "status": "skipped",
                }
            )
            continue

        q = db.query(Question).get(show.question_id)
        if q is None:
            results.append({"answer_token": item.answer_token or "", "status": "skipped"})
            continue

        result = apply_answer(db, dev, q, item.answer_text)
        show.answered_at = dt.datetime.now()
        db.commit()
        if result["is_correct"]:
            added_minutes += result["added_minutes"]

        results.append(
            {
                "answer_token": show.answer_token or item.answer_token or "",
                "status": "applied",
                "question_id": q.id,
                "is_correct": result["is_correct"],
                "correct_answer": result["correct_answer"],
                "new_weight": result["new_weight"],
            }
        )

    return {
        "applied": sum(1 for r in results if r["status"] == "applied"),
        "skipped": sum(1 for r in results if r["status"] == "skipped"),
        "added_minutes": added_minutes,
        "unlocked_until": _iso_utc(dev.unlocked_until),
        "results": results,
    }


@app.get("/api/questions/cache")
def questions_cache(fingerprint: str, db: Session = Depends(get_db)):
    dev = get_device(db, fingerprint)
    questions = db.query(Question).filter(Question.enabled.is_(True)).all()
    return {
        "subject_id": dev.subject_id,
        "topic_id": dev.topic_id,
        "questions": [
            {
                "question_id": q.id,
                "text": q.text,
                "correct_answer": q.correct_answer,
                "weight": device_weight(db, dev, q),
                "minutes": access_minutes(db, dev, q),
                "topic_name": q.topic.name if q.topic else None,
            }
            for q in questions
        ],
    }


@app.get("/api/state")
def state(fingerprint: str, db: Session = Depends(get_db)):
    dev = get_device(db, fingerprint)
    return {
        "fingerprint": dev.fingerprint,
        "name": dev.name,
        "topic_id": dev.topic_id,
        "topic_name": dev.topic.name if dev.topic else None,
        "subject_name": dev.subject.name if dev.subject else None,
        "unlocked": bool(dev.unlocked_until and dev.unlocked_until > dt.datetime.now()),
        "unlocked_until": _iso_utc(dev.unlocked_until),
    }


# ==========================================================================
# Админ-панель
# ==========================================================================
def _all_subjects(db: Session):
    return db.query(Subject).order_by(Subject.order_index).all()


@app.get("/admin", response_class=HTMLResponse)
def admin_index(request: Request, db: Session = Depends(get_db)):
    """Дашборд: ключевые метрики + последние устройства."""
    subjects = _all_subjects(db)
    stats = compute_stats(db)
    recent_devices = db.query(Device).order_by(Device.id.desc()).limit(10).all()
    recent_topics = (
        db.query(Topic).order_by(Topic.subject_id, Topic.order_index).limit(20).all()
    )
    return templates.TemplateResponse(
        "admin.html",
        {
            "request": request,
            "subjects": subjects,
            "active_tab": "dashboard",
            "stats": stats,
            "recent_devices": recent_devices,
            "recent_topics": recent_topics,
        },
    )


@app.get("/admin/devices", response_class=HTMLResponse)
def admin_devices(request: Request, db: Session = Depends(get_db)):
    subjects = _all_subjects(db)
    devices = db.query(Device).order_by(Device.id.desc()).all()
    return templates.TemplateResponse(
        "admin.html",
        {
            "request": request,
            "subjects": subjects,
            "devices": devices,
            "active_tab": "devices",
        },
    )


@app.get("/admin/stats", response_class=HTMLResponse)
def admin_stats(request: Request, db: Session = Depends(get_db)):
    subjects = _all_subjects(db)
    stats = compute_stats(db)

    topics_stats = []
    for t in db.query(Topic).order_by(Topic.subject_id, Topic.order_index).all():
        q_count = db.query(Question).filter(Question.topic_id == t.id).count()
        topics_stats.append(
            {
                "id": t.id,
                "name": t.name,
                "subject": t.subject.name if t.subject else "—",
                "subject_id": t.subject_id,
                "questions": q_count,
                "enabled": t.enabled,
            }
        )

    devices_stats = []
    for d in db.query(Device).order_by(Device.id.desc()).limit(20).all():
        shows = db.query(QuestionShow).filter(QuestionShow.device_id == d.id).count()
        answers = (
            db.query(QuestionShow)
            .filter(
                QuestionShow.device_id == d.id,
                QuestionShow.answered_at.isnot(None),
            )
            .count()
        )
        devices_stats.append(
            {
                "id": d.id,
                "name": d.name or "—",
                "fingerprint": d.fingerprint[:12],
                "subject": d.subject.name if d.subject else "—",
                "topic": d.topic.name if d.topic else "—",
                "shows": shows,
                "answers": answers,
                "weights": len(d.weights),
                "unlocked": bool(
                    d.unlocked_until and d.unlocked_until > dt.datetime.now()
                ),
            }
        )

    recent_shows = (
        db.query(QuestionShow, Device, Question)
        .join(Device, QuestionShow.device_id == Device.id)
        .join(Question, QuestionShow.question_id == Question.id)
        .order_by(QuestionShow.shown_at.desc())
        .limit(30)
        .all()
    )

    return templates.TemplateResponse(
        "admin.html",
        {
            "request": request,
            "subjects": subjects,
            "active_tab": "stats",
            "stats": stats,
            "topics_stats": topics_stats,
            "devices_stats": devices_stats,
            "recent_shows": recent_shows,
        },
    )


@app.get("/admin/topics/{subject_id}", response_class=HTMLResponse)
def admin_topics(subject_id: int, request: Request, db: Session = Depends(get_db)):
    subject = db.query(Subject).get(subject_id)
    if not subject:
        raise HTTPException(status_code=404)
    subjects = _all_subjects(db)
    return templates.TemplateResponse(
        "admin.html",
        {
            "request": request,
            "subjects": subjects,
            "active_subject": subject,
            "active_tab": "topics",
        },
    )


@app.get("/admin/questions/{topic_id}", response_class=HTMLResponse)
def admin_questions(topic_id: int, request: Request, db: Session = Depends(get_db)):
    topic = db.query(Topic).get(topic_id)
    if not topic:
        raise HTTPException(status_code=404)
    subjects = _all_subjects(db)
    return templates.TemplateResponse(
        "admin.html",
        {
            "request": request,
            "subjects": subjects,
            "active_topic": topic,
            "active_subject": topic.subject,
            "active_tab": "questions",
        },
    )


# --------------------------------------------------------------------------
# Subject CRUD
# --------------------------------------------------------------------------
@app.post("/admin/subjects/add")
def admin_subject_add(
    name: str = ..., order_index: int = 0, db: Session = Depends(get_db)
):
    subj = Subject(name=name, order_index=order_index)
    db.add(subj)
    db.commit()
    return RedirectResponse(url="/admin", status_code=303)


@app.post("/admin/subjects/{sid}/edit")
def admin_subject_edit(
    sid: int, name: str = ..., order_index: int = 0, db: Session = Depends(get_db)
):
    s = db.query(Subject).get(sid)
    if s:
        s.name = name
        s.order_index = order_index
        db.commit()
    return RedirectResponse(url="/admin", status_code=303)


@app.post("/admin/subjects/{sid}/delete")
def admin_subject_delete(sid: int, db: Session = Depends(get_db)):
    s = db.query(Subject).get(sid)
    if s:
        db.query(Device).filter(Device.subject_id == sid).update(
            {"subject_id": None, "topic_id": None}, synchronize_session=False
        )
        topic_ids = [t.id for t in s.topics]
        if topic_ids:
            q_ids = [
                qid
                for (qid,) in db.query(Question.id)
                .filter(Question.topic_id.in_(topic_ids))
                .all()
            ]
            if q_ids:
                db.query(DeviceWeight).filter(
                    DeviceWeight.question_id.in_(q_ids)
                ).delete(synchronize_session=False)
                db.query(QuestionShow).filter(
                    QuestionShow.question_id.in_(q_ids)
                ).delete(synchronize_session=False)
                db.query(Question).filter(Question.id.in_(q_ids)).delete(
                    synchronize_session=False
                )
        for t in list(s.topics):
            db.delete(t)
        db.delete(s)
        db.commit()
    return RedirectResponse(url="/admin", status_code=303)


# --------------------------------------------------------------------------
# Topic CRUD
# --------------------------------------------------------------------------
@app.post("/admin/topics/add")
def admin_topic_add(
    subject_id: int,
    name: str = ...,
    order_index: int = 0,
    enabled: int = 1,
    db: Session = Depends(get_db),
):
    topic = Topic(
        subject_id=subject_id,
        name=name,
        order_index=order_index,
        enabled=bool(enabled),
    )
    db.add(topic)
    db.commit()
    return RedirectResponse(url=f"/admin/topics/{subject_id}", status_code=303)


@app.post("/admin/topics/{tid}/edit")
def admin_topic_edit(
    tid: int,
    name: str = ...,
    order_index: int = 0,
    enabled: int = 1,
    db: Session = Depends(get_db),
):
    t = db.query(Topic).get(tid)
    if t:
        t.name = name
        t.order_index = order_index
        t.enabled = bool(enabled)
        db.commit()
        return RedirectResponse(url=f"/admin/topics/{t.subject_id}", status_code=303)
    return RedirectResponse(url="/admin", status_code=303)


@app.post("/admin/topics/{tid}/delete")
def admin_topic_delete(tid: int, db: Session = Depends(get_db)):
    t = db.query(Topic).get(tid)
    if t:
        sid = t.subject_id
        db.query(Device).filter(Device.topic_id == tid).update(
            {"topic_id": None}, synchronize_session=False
        )
        q_ids = [
            qid
            for (qid,) in db.query(Question.id).filter(Question.topic_id == tid).all()
        ]
        if q_ids:
            db.query(DeviceWeight).filter(
                DeviceWeight.question_id.in_(q_ids)
            ).delete(synchronize_session=False)
            db.query(QuestionShow).filter(
                QuestionShow.question_id.in_(q_ids)
            ).delete(synchronize_session=False)
            db.query(Question).filter(Question.id.in_(q_ids)).delete(
                synchronize_session=False
            )
        db.delete(t)
        db.commit()
        return RedirectResponse(url=f"/admin/topics/{sid}", status_code=303)
    return RedirectResponse(url="/admin", status_code=303)


# --------------------------------------------------------------------------
# Question CRUD
# --------------------------------------------------------------------------
@app.post("/admin/questions/add")
def admin_question_add(
    topic_id: int,
    text: str = ...,
    correct_answer: str = ...,
    enabled: int = 1,
    db: Session = Depends(get_db),
):
    q = Question(
        topic_id=topic_id,
        text=text,
        correct_answer=correct_answer,
        enabled=bool(enabled),
    )
    db.add(q)
    db.commit()
    return RedirectResponse(url=f"/admin/questions/{topic_id}", status_code=303)


@app.post("/admin/questions/{qid}/edit")
def admin_question_edit(
    qid: int,
    text: str = ...,
    correct_answer: str = ...,
    enabled: int = 1,
    db: Session = Depends(get_db),
):
    q = db.query(Question).get(qid)
    if q:
        q.text = text
        q.correct_answer = correct_answer
        q.enabled = bool(enabled)
        db.commit()
        return RedirectResponse(url=f"/admin/questions/{q.topic_id}", status_code=303)
    return RedirectResponse(url="/admin", status_code=303)


@app.post("/admin/questions/{qid}/set-enabled/{value}")
def admin_question_set_enabled(qid: int, value: int, db: Session = Depends(get_db)):
    q = db.query(Question).get(qid)
    if q:
        q.enabled = bool(value)
        topic_id = q.topic_id
        db.commit()
        return RedirectResponse(url=f"/admin/questions/{topic_id}", status_code=303)
    return RedirectResponse(url="/admin", status_code=303)


@app.post("/admin/questions/{qid}/reset-weight")
def admin_question_reset_weight(qid: int, db: Session = Depends(get_db)):
    q = db.query(Question).get(qid)
    if q:
        db.query(DeviceWeight).filter(DeviceWeight.question_id == qid).delete(
            synchronize_session=False
        )
        topic_id = q.topic_id
        db.commit()
        return RedirectResponse(url=f"/admin/questions/{topic_id}", status_code=303)
    return RedirectResponse(url="/admin", status_code=303)


@app.post("/admin/questions/{qid}/delete")
def admin_question_delete(qid: int, db: Session = Depends(get_db)):
    q = db.query(Question).get(qid)
    if q:
        topic_id = q.topic_id
        db.query(DeviceWeight).filter(DeviceWeight.question_id == qid).delete(
            synchronize_session=False
        )
        db.query(QuestionShow).filter(QuestionShow.question_id == qid).delete(
            synchronize_session=False
        )
        db.delete(q)
        db.commit()
        return RedirectResponse(url=f"/admin/questions/{topic_id}", status_code=303)
    return RedirectResponse(url="/admin", status_code=303)


# --------------------------------------------------------------------------
# Device CRUD
# --------------------------------------------------------------------------
@app.post("/admin/devices/{did}/edit")
def admin_device_edit(
    did: int,
    name: str = "",
    subject_id: Optional[int] = None,
    topic_id: Optional[int] = None,
    db: Session = Depends(get_db),
):
    dev = db.query(Device).get(did)
    if dev:
        dev.name = name or ""
        if topic_id:
            t = db.query(Topic).get(topic_id)
            if t:
                dev.topic_id = t.id
                dev.subject_id = t.subject_id
        elif subject_id:
            dev.subject_id = subject_id
        db.commit()
        return RedirectResponse(url=f"/admin/devices/{did}/weights", status_code=303)
    return RedirectResponse(url="/admin/devices", status_code=303)


@app.post("/admin/devices/{did}/reset")
def admin_device_reset(did: int, db: Session = Depends(get_db)):
    dev = db.query(Device).get(did)
    if dev:
        topic = default_topic(db)
        dev.topic_id = topic.id if topic else None
        dev.subject_id = topic.subject_id if topic else None
        dev.unlocked_until = None
        reset_device_weights(db, dev)
        db.commit()
    return RedirectResponse(url="/admin/devices", status_code=303)


@app.post("/admin/devices/{did}/delete")
def admin_device_delete(did: int, db: Session = Depends(get_db)):
    dev = db.query(Device).get(did)
    if dev:
        db.query(DeviceWeight).filter(DeviceWeight.device_id == did).delete(
            synchronize_session=False
        )
        db.query(QuestionShow).filter(QuestionShow.device_id == did).delete(
            synchronize_session=False
        )
        db.delete(dev)
        db.commit()
    return RedirectResponse(url="/admin/devices", status_code=303)


# --------------------------------------------------------------------------
# DeviceWeight CRUD
# --------------------------------------------------------------------------
@app.get("/admin/devices/{device_id}/weights", response_class=HTMLResponse)
def admin_device_weights(device_id: int, request: Request, db: Session = Depends(get_db)):
    dev = db.query(Device).get(device_id)
    if not dev:
        raise HTTPException(status_code=404)
    subjects = _all_subjects(db)

    topic_ids = [t.id for t in (dev.subject.topics if dev.subject else [])]
    questions = (
        db.query(Question)
        .filter(Question.topic_id.in_(topic_ids))
        .order_by(Question.id)
        .all()
        if topic_ids
        else []
    )

    rows = [
        {
            "id": q.id,
            "text": q.text,
            "correct_answer": q.correct_answer,
            "enabled": q.enabled,
            "weight": device_weight(db, dev, q),
            "topic_id": q.topic_id,
            "topic_name": q.topic.name if q.topic else None,
        }
        for q in questions
    ]

    return templates.TemplateResponse(
        "admin.html",
        {
            "request": request,
            "subjects": subjects,
            "active_tab": "device_weights",
            "device": dev,
            "device_weight_rows": rows,
        },
    )


@app.post("/admin/devices/{did}/weights/{qid}/set")
def admin_device_question_weight_set(
    did: int, qid: int, weight: int = DEFAULT_WEIGHT, db: Session = Depends(get_db)
):
    dev = db.query(Device).get(did)
    q = db.query(Question).get(qid)
    if dev and q:
        set_device_weight(db, dev, q, weight)
        db.commit()
    return RedirectResponse(url=f"/admin/devices/{did}/weights", status_code=303)


@app.post("/admin/devices/{did}/weights/{qid}/reset")
def admin_device_question_weight_reset(did: int, qid: int, db: Session = Depends(get_db)):
    dev = db.query(Device).get(did)
    if dev:
        db.query(DeviceWeight).filter(
            DeviceWeight.device_id == did,
            DeviceWeight.question_id == qid,
        ).delete(synchronize_session=False)
        db.commit()
        return RedirectResponse(url=f"/admin/devices/{did}/weights", status_code=303)
    return RedirectResponse(url="/admin", status_code=303)


# --------------------------------------------------------------------------
# QuestionShow (bulk admin)
# --------------------------------------------------------------------------
@app.post("/admin/shows/cleanup")
def admin_shows_cleanup(days: int = 30, db: Session = Depends(get_db)):
    cutoff = dt.datetime.now() - dt.timedelta(days=days)
    db.query(QuestionShow).filter(QuestionShow.shown_at < cutoff).delete(
        synchronize_session=False
    )
    db.commit()
    return RedirectResponse(url="/admin/stats", status_code=303)


@app.on_event("startup")
def on_startup():
    dbmod.init_db()