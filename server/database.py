"""База данных приложения «Тренажёр по математике».

SQLite + SQLAlchemy 2.0. Все модели и вспомогательные функции.
"""
from __future__ import annotations

import datetime as dt
import hashlib
import os
import random

from sqlalchemy import (
    Boolean,
    Column,
    DateTime,
    ForeignKey,
    Integer,
    String,
    UniqueConstraint,
    create_engine,
    func,
    inspect,
    text,
)
from sqlalchemy.orm import declarative_base, relationship, sessionmaker

# Путь к файлу БД (лежит рядом с этим файлом)
BASE_DIR = os.path.dirname(os.path.abspath(__file__))
DB_PATH = os.path.join(BASE_DIR, "trainer.db")

engine = create_engine(
    f"sqlite:///{DB_PATH}",
    connect_args={"check_same_thread": False},
    future=True,
)
SessionLocal = sessionmaker(bind=engine, autoflush=False, autocommit=False, future=True)
Base = declarative_base()


# --------------------------------------------------------------------------
# Модели
# --------------------------------------------------------------------------
class Subject(Base):
    """Учебный предмет: «Математика», «Русский язык» и т.п."""

    __tablename__ = "subjects"

    id = Column(Integer, primary_key=True)
    name = Column(String(120), unique=True, nullable=False)
    # Порядок следования предметов (для автоматического открытия следующего)
    order_index = Column(Integer, default=0)

    topics = relationship(
        "Topic", back_populates="subject", cascade="all, delete-orphan", order_by="Topic.order_index"
    )


class Topic(Base):
    """Тема внутри предмета: «Таблица умножения», «Деление» и т.п."""

    __tablename__ = "topics"

    id = Column(Integer, primary_key=True)
    subject_id = Column(Integer, ForeignKey("subjects.id"), nullable=False)
    name = Column(String(120), nullable=False)
    order_index = Column(Integer, default=0)
    # Если True — тема доступна для тренировки
    enabled = Column(Boolean, default=True)

    subject = relationship("Subject", back_populates="topics")
    questions = relationship("Question", back_populates="topic")

    __table_args__ = (UniqueConstraint("subject_id", "order_index", name="uq_topic_order"),)


class Question(Base):
    """Вопрос (пример). Ответ ученик набирает вручную, вариантов нет."""

    __tablename__ = "questions"

    id = Column(Integer, primary_key=True)
    topic_id = Column(Integer, ForeignKey("topics.id"), nullable=False)
    # Текст вопроса, например «3 × 7 = ?»
    text = Column(String(200), nullable=False)
    # Единственный верный ответ (ученик вводит его в поле ввода)
    correct_answer = Column(String(50), nullable=False)
    enabled = Column(Boolean, default=True)
    created_at = Column(DateTime, default=func.now())

    topic = relationship("Topic", back_populates="questions")


class Device(Base):
    """Зарегистрированное устройство (телефон ученика)."""

    __tablename__ = "devices"

    id = Column(Integer, primary_key=True)
    # Отпечаток устройства (hash от ANDROID_ID) — единственный идентификатор
    fingerprint = Column(String(64), unique=True, nullable=False)
    # Имя устройства / ученика (заполняется при желании)
    name = Column(String(120), default="")
    created_at = Column(DateTime, default=func.now())
    # Текущее состояние ученика
    subject_id = Column(Integer, ForeignKey("subjects.id"), nullable=True)
    topic_id = Column(Integer, ForeignKey("topics.id"), nullable=True)
    # Уровень доступа
    unlocked_until = Column(DateTime, nullable=True)

    subject = relationship("Subject", foreign_keys=[subject_id])
    topic = relationship("Topic", foreign_keys=[topic_id])
    weights = relationship("DeviceWeight", back_populates="device")

    def __repr__(self):  # pragma: no cover
        return f"<Device {self.fingerprint[:8]} topic={self.topic_id}>"


class QuestionShow(Base):
    """Запись о том, что вопрос был показан конкретному устройству.

    Используется для правила «не чаще раза в 24 часа» и для защиты
    синхронизации офлайн-ответов от повторной отправки.
    """

    __tablename__ = "question_shows"

    id = Column(Integer, primary_key=True)
    question_id = Column(Integer, ForeignKey("questions.id"), nullable=False, index=True)
    device_id = Column(Integer, ForeignKey("devices.id"), nullable=False, index=True)
    shown_at = Column(DateTime, default=func.now(), index=True)
    # Уникальный токен показа — при повторной синхронизации ответа с тем же
    # токеном сервер игнорирует дубликат (идемпотентность офлайн-отправки).
    answer_token = Column(String(36), unique=True, index=True, nullable=True)
    # Момент получения ответа на этот показ (заполняется при ответе/синхронизации)
    answered_at = Column(DateTime, nullable=True)


# Константы весов (целочисленная шкала)
DEFAULT_WEIGHT = 5   # вес только что добавленного/нового вопроса
MIN_WEIGHT = 1       # вес не может быть меньше 1 (даже после серии верных ответов)


class DeviceWeight(Base):
    """Персональный вес вопроса для конкретного устройства.

    Раньше вес хранился на самом вопросе (questions.weight) и менялся глобально
    от ответов любого устройства. Теперь каждый ученик «учит» вопрос независимо:
    запись (device_id, question_id) существует только после первого ответа или
    показа; если записи нет — действует вес по умолчанию (DEFAULT_WEIGHT).
    """

    __tablename__ = "device_weights"

    id = Column(Integer, primary_key=True)
    device_id = Column(Integer, ForeignKey("devices.id"), nullable=False, index=True)
    question_id = Column(Integer, ForeignKey("questions.id"), nullable=False, index=True)
    # Персональный вес (целое число, не меньше MIN_WEIGHT)
    weight = Column(Integer, default=DEFAULT_WEIGHT, nullable=False)
    updated_at = Column(DateTime, default=func.now(), onupdate=func.now())

    device = relationship("Device", foreign_keys=[device_id])
    question = relationship("Question", foreign_keys=[question_id])

    __table_args__ = (UniqueConstraint("device_id", "question_id", name="uq_device_question"),)


# --------------------------------------------------------------------------
# Персональные веса (вес вопроса для конкретного устройства)
# --------------------------------------------------------------------------
def device_weight(db: Session, device: Device, question: Question) -> int:
    """Персональный вес вопроса для устройства (по умолчанию DEFAULT_WEIGHT).

    Ленивая инициализация: если записи (device_id, question_id) ещё нет —
    считаем вес базовым (опрос по умолчанию), как только ученик отвечает
    на вопрос, запись создаётся и дальше вес ведёт только его историю.
    """
    if device is None or device.id is None or question is None or question.id is None:
        return DEFAULT_WEIGHT
    row = (
        db.query(DeviceWeight)
        .filter(
            DeviceWeight.device_id == device.id,
            DeviceWeight.question_id == question.id,
        )
        .first()
    )
    if row is None:
        return int(DEFAULT_WEIGHT)
    return max(int(row.weight or DEFAULT_WEIGHT), MIN_WEIGHT)


def set_device_weight(db: Session, device: Device, question: Question, value: int) -> None:
    """Создаёт/обновляет персональный вес вопроса для устройства."""
    if device is None or question is None:
        return
    db.flush()  # чтобы увидеть уже добавленную в этой транзакции запись
    row = (
        db.query(DeviceWeight)
        .filter(
            DeviceWeight.device_id == device.id,
            DeviceWeight.question_id == question.id,
        )
        .first()
    )
    weight = min(max(int(value), MIN_WEIGHT), 1000)
    if row is None:
        row = DeviceWeight(device_id=device.id, question_id=question.id, weight=weight)
        db.add(row)
    else:
        row.weight = weight


def reset_device_weights(db: Session, device: Device, question: Optional[Question] = None) -> None:
    """Сброс персональных весов устройства (всех или одного вопроса) к DEFAULT_WEIGHT.

    Для «чистого старта» ученика: удаляем историю весов, дальше вопросы
    снова выдаются по умолчанию (5), пока ученик не начнёт отвечать.
    """
    q = db.query(DeviceWeight).filter(DeviceWeight.device_id == device.id)
    if question is not None:
        q = q.filter(DeviceWeight.question_id == question.id)
    q.delete(synchronize_session=False)


# --------------------------------------------------------------------------
# Хелперы
# --------------------------------------------------------------------------
def device_fingerprint(android_id: str) -> str:
    """Надёжный отпечаток устройства по ANDROID_ID (хеш, чтобы не хранить сырое значение)."""
    return hashlib.sha256((android_id or "").encode("utf-8")).hexdigest()


def normalize_math_answer(text: str) -> str:
    """Нормализация числового ответа: ' 7 ' → '7', '07' → '7', '7.0' → '7'."""
    t = (text or "").strip()
    if not t:
        return ""
    try:
        num = float(t.replace(",", "."))
    except ValueError:
        return t.lower()
    # целые числа не показываем с дробной частью
    if num == int(num):
        return str(int(num))
    return repr(num)


# --------------------------------------------------------------------------
# Создание таблиц + начальные данные
# --------------------------------------------------------------------------
def _migrate_legacy_schema() -> None:
    """Лёгкая миграция старой схемы БД (без потери данных).

    Устаревшая таблица answer_options больше не используется: ученик вводит
    ответ вручную, в БД остаётся только correct_answer. Ловим её и удаляем.
    """
    if "questions" not in set(inspect(engine).get_table_names()):
        return  # свежая БД — create_all создаст полную схему

    # Варианты ответов (answer_options) больше не используются.
    with engine.begin() as conn:
        conn.execute(text("DROP TABLE IF EXISTS answer_options"))



def init_db() -> None:
    _migrate_legacy_schema()
    # Новая таблица показов (24-часовое правило) для уже существующих баз
    ensure_question_shows_table()
    # Новая таблица персональных весов (вес на устройство) для старых баз
    ensure_device_weights_table()
    Base.metadata.create_all(engine)
    db = SessionLocal()
    try:
        subject = db.query(Subject).filter_by(name="Математика").first()
        if subject is None:
            subject = Subject(name="Математика", order_index=0)
            db.add(subject)
            db.flush()

            mul = Topic(subject_id=subject.id, name="Таблица умножения", order_index=0, enabled=True)
            db.add(mul)
            db.flush()
            mul_id = mul.id

            # Генерация вопросов таблицы умножения 0..10
            # a × b и b × a считаются разными, поэтому идём по всем парам (121 вопрос)
            added = 0
            for a in range(0, 11):
                for b in range(0, 11):
                    qtext = f"{a} × {b} = ?"
                    correct = str(a * b)
                    q = Question(
                        topic_id=mul_id,
                        text=qtext,
                        correct_answer=correct,
                        enabled=True,
                    )
                    db.add(q)
                    added += 1

            db.commit()
            print(f"[init] Создан предмет «Математика», тема «Таблица умножения», вопросов: {added}")
        else:
            print("[init] База уже проинициализирована")
    finally:
        db.close()


def success_weight(cur: int) -> int:
    """Новый вес после правильного ответа: −1, но не меньше MIN_WEIGHT."""
    return max(MIN_WEIGHT, int(cur or DEFAULT_WEIGHT) - 1)


def failure_weight(cur: int) -> int:
    """Новый вес после ошибки/таймаута: +1 (не больше 1000)."""
    return min(1000, int(cur or DEFAULT_WEIGHT) + 1)
# --------------------------------------------------------------------------
# Показы вопросов (правило «не чаще раза в 24 часа» + токены синхронизации)
# --------------------------------------------------------------------------
def ensure_device_weights_table() -> None:
    """Создаёт таблицу device_weights для уже существующих баз."""
    if "device_weights" not in set(inspect(engine).get_table_names()):
        DeviceWeight.__table__.create(engine)


def ensure_question_shows_table() -> None:
    """Создаёт таблицу question_shows для уже существующих баз."""
    if "question_shows" not in set(inspect(engine).get_table_names()):
        QuestionShow.__table__.create(engine)
        return
    # Старые версии создавали UNIQUE-ограничение (question_id, device_id, shown_at).
    # Оно мешало, когда один и тот же вопрос синхронизировался несколько раз
    # в пределах одной секунды. SQLite хранит его как автоиндекс sqlite_autoindex_*,
    # который нельзя удалить командой DROP INDEX — пересоздаём таблицу без него.
    with engine.begin() as conn:
        has_auto = conn.execute(
            text(
                "SELECT 1 FROM sqlite_master WHERE type='index' "
                "AND name LIKE 'sqlite_autoindex_question_shows_%'"
            )
        ).fetchone()
    if not has_auto:
        return
    with engine.begin() as conn:
        conn.execute(text(
            "CREATE TABLE question_shows_new ("
            "id INTEGER PRIMARY KEY, "
            "question_id INTEGER NOT NULL, "
            "device_id INTEGER NOT NULL, "
            "shown_at DATETIME, "
            "answer_token VARCHAR(36), "
            "answered_at DATETIME"
            ")"
        ))
        conn.execute(text(
            "INSERT INTO question_shows_new (id, question_id, device_id, shown_at, answer_token, answered_at) "
            "SELECT id, question_id, device_id, shown_at, answer_token, answered_at FROM question_shows"
        ))
        conn.execute(text("DROP TABLE question_shows"))
        conn.execute(text("ALTER TABLE question_shows_new RENAME TO question_shows"))
    # создаём индексы заново
    with engine.begin() as conn:
        conn.execute(text("CREATE INDEX ix_question_shows_device_id ON question_shows (device_id)"))
        conn.execute(text("CREATE INDEX ix_question_shows_answer_token ON question_shows (answer_token)"))
        conn.execute(text("CREATE INDEX ix_question_shows_shown_at ON question_shows (shown_at)"))
        conn.execute(text("CREATE INDEX ix_question_shows_question_id ON question_shows (question_id)"))


def record_question_show(db: Session, device: Device, question: Question, token: str) -> QuestionShow:
    """Фиксирует факт показа вопроса ученику и возвращает запись показа."""
    show = QuestionShow(question_id=question.id, device_id=device.id, answer_token=token)
    db.add(show)
    db.flush()
    return show


def mark_show_answered(db: Session, show: QuestionShow) -> None:
    """Помечает показ как «отвеченный» (используется при синхронизации)."""
    show.answered_at = func.now()


def cleanup_old_shows(db: Session, days: int = 30) -> None:
    """Удаляет показы старше `days` дней, чтобы таблица не разрасталась."""
    cutoff = dt.datetime.now() - dt.timedelta(days=days)
    db.query(QuestionShow).filter(QuestionShow.shown_at < cutoff).delete(synchronize_session=False)


def pick_weighted_question(db: Session, device: Device, topic: Optional[Topic] = None):
    """Выбор следующего вопроса по весам (как random.choices) с правилом 24 часов.

    Берутся все включённые вопросы предмета (не только активного списка)
    — это даёт полный пул для случайного выбора. Исключаются вопросы,
    показанные устройству за последние 24 часа. Если таких не осталось —
    допустимо показать вопрос с самым старым показом (24-часовое правило
    становится «мягким», но равномерность распределения сохраняется).

    Вес для каждого вопроса берётся из индивидуальной таблицы устройства
    (device_weights); если записи нет — вес по умолчанию DEFAULT_WEIGHT.
    """
    if topic is None:
        if device.topic_id:
            topic = db.query(Topic).get(device.topic_id)
    if topic is None:
        return None

    subject_id = topic.subject_id
    cutoff = dt.datetime.now() - dt.timedelta(hours=24)

    # Все включённые вопросы предмета
    questions = (
        db.query(Question)
        .join(Topic)
        .filter(Topic.subject_id == subject_id, Question.enabled.is_(True))
        .all()
    )
    if not questions:
        return None

    # Персональные веса устройства (для вопросов этого предмета)
    weight_rows = (
        db.query(DeviceWeight)
        .filter(
            DeviceWeight.device_id == device.id,
            DeviceWeight.question_id.in_([q.id for q in questions]),
        )
        .all()
    )
    wmap = {r.question_id: max(int(r.weight), MIN_WEIGHT) for r in weight_rows}

    def weights(qs):
        # Веса целые и не меньше MIN_WEIGHT; нет записи → DEFAULT_WEIGHT
        return [wmap.get(q.id, DEFAULT_WEIGHT) for q in qs]

    # Какие вопросы показывались за 24 часа
    shown_ids = set(
        db.query(QuestionShow.question_id)
        .join(Device)
        .filter(Device.id == device.id, QuestionShow.shown_at >= cutoff)
        .all()
    )
    shown_ids = {qid for (qid,) in shown_ids}

    candidates = [q for q in questions if q.id not in shown_ids]
    if candidates:
        return random.choices(candidates, weights=weights(candidates), k=1)[0]

    # Все вопросы показаны за 24 часа (правило 24ч «исчерпано»).
    # Чтобы не зацикливаться на одном и том же вопросе (самый старый показ),
    # выбираем по весам из всех, но штрафуем тех, кто показывался чаще.
    # Чем больше показов за последние 24 часа, тем ниже шанс выпасть снова.
    shown_counts = (
        db.query(QuestionShow.question_id, func.count(QuestionShow.id))
        .filter(QuestionShow.device_id == device.id, QuestionShow.shown_at >= cutoff)
        .group_by(QuestionShow.question_id)
        .all()
    )
    counts = {qid: cnt for qid, cnt in shown_counts}

    # Вес с учётом «свежести»: целочисленный базовый вес, уменьшенный на число
    # показов за 24 часа, но не меньше 1 (штраф повторно показанным вопросам).
    def fallback_weights(qs):
        w = []
        for q in qs:
            c = counts.get(q.id, 0)
            base = wmap.get(q.id, DEFAULT_WEIGHT)
            w.append(max(MIN_WEIGHT, base - c))
        return w

    fallback_candidates = [q for q in questions if q.enabled]
    if fallback_candidates:
        # Защита от вырождения в один и тот же вопрос при пустом наборе:
        # если суммарный вес всех кандидатов почти нулевой (все «заучены»),
        # даём каждому хотя бы мизерный шанс.
        return random.choices(
            fallback_candidates, weights=fallback_weights(fallback_candidates), k=1
        )[0]
    return None