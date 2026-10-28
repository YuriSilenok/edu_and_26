"""ORM-модели Django, повторяющие схему SQLAlchemy-версии.

Все `db_table` и имена колонок совпадают с прежней схемой, поэтому
существующий файл trainer.db от FastAPI-версии подхватывается без
переделки данных (см. migrate --fake-initial в setup-скриптах).

Русские verbose_name нужны, чтобы в админке всё отображалось по-русски.

КОНСТАНТЫ:
  Числовые правила веса и часовой пояс клиента живут в game/constants.py.

ВРЕМЯ:
  Все «текущие» времена по умолчанию берутся в зоне клиента (МСК, UTC+3)
  и сохраняются как naïve (USE_TZ=False).

ИНТЕРАКТИВНЫЕ ВОПРОСЫ:
  Поле html_content у Question хранит HTML-страницу со стилями и JS.
  Если оно непустое — клиент показывает вопрос через WebView, а не
  через TextView. Правильный ответ по-прежнему в correct_answer
  (например, "0,3" для «выберите два квадрата»).
"""
from __future__ import annotations

from django.db import models

from .constants import WEIGHT_DEFAULT, client_now


class Subject(models.Model):
    """Учебный предмет: «Математика», «Русский язык» и т.п."""

    name = models.CharField(
        max_length=120,
        unique=True,
        verbose_name="Название",
        help_text="Например: Математика, Русский язык",
    )
    order_index = models.IntegerField(
        default=0,
        verbose_name="Порядок",
        help_text="Чем меньше число, тем выше предмет в списке",
    )

    class Meta:
        db_table = "subjects"
        verbose_name = "Предмет"
        verbose_name_plural = "Предметы"
        ordering = ("order_index", "id")

    def __str__(self):
        return self.name


class Topic(models.Model):
    """Тема внутри предмета."""

    subject = models.ForeignKey(
        Subject,
        on_delete=models.CASCADE,
        related_name="topics",
        verbose_name="Предмет",
    )
    name = models.CharField(max_length=120, verbose_name="Название")
    order_index = models.IntegerField(
        default=0,
        verbose_name="Порядок",
        help_text="Чем меньше число, тем выше тема внутри предмета",
    )
    enabled = models.BooleanField(
        default=True,
        verbose_name="Включена",
        help_text="Снимите галочку, чтобы скрыть тему от учеников",
    )

    class Meta:
        db_table = "topics"
        verbose_name = "Тема"
        verbose_name_plural = "Темы"
        unique_together = [("subject", "order_index")]
        ordering = ("subject_id", "order_index", "id")

    def __str__(self):
        return self.name


class Question(models.Model):
    """Вопрос (пример). Ученик вводит ответ вручную или через HTML."""

    topic = models.ForeignKey(
        Topic,
        on_delete=models.CASCADE,
        related_name="questions",
        verbose_name="Тема",
    )
    text = models.CharField(
        max_length=200,
        verbose_name="Текст вопроса",
        help_text="Например: 3 × 7 = ?",
    )
    correct_answer = models.CharField(
        max_length=200,
        verbose_name="Правильный ответ",
        help_text="Для HTML-вопросов — строка, которую вернёт JS, "
                  "например «0,3» для выбранных индексов.",
    )
    html_content = models.TextField(
        blank=True,
        default="",
        verbose_name="HTML-контент",
        help_text="Если заполнено — клиент показывает этот HTML вместо текста. "
                  "JS должен вызвать Android.onAnswer(ответ).",
    )
    enabled = models.BooleanField(
        default=True,
        verbose_name="Включён",
        help_text="Снимите галочку, чтобы временно не показывать вопрос",
    )
    created_at = models.DateTimeField(
        default=client_now,
        verbose_name="Создан",
    )

    class Meta:
        db_table = "questions"
        verbose_name = "Вопрос"
        verbose_name_plural = "Вопросы"

    def __str__(self):
        return self.text


class Device(models.Model):
    """Зарегистрированное устройство ученика."""

    fingerprint = models.CharField(
        max_length=64,
        unique=True,
        verbose_name="Отпечаток устройства",
        help_text="SHA-256 от ANDROID_ID; заполняется автоматически",
    )
    name = models.CharField(
        max_length=120,
        default="",
        blank=True,
        verbose_name="Имя ученика / устройства",
    )
    created_at = models.DateTimeField(
        default=client_now,
        verbose_name="Зарегистрировано",
    )

    subject = models.ForeignKey(
        Subject,
        on_delete=models.SET_NULL,
        null=True,
        blank=True,
        related_name="devices",
        verbose_name="Предмет",
    )
    topic = models.ForeignKey(
        Topic,
        on_delete=models.SET_NULL,
        null=True,
        blank=True,
        related_name="devices_by_topic",
        verbose_name="Активная тема",
    )
    unlocked_until = models.DateTimeField(
        null=True,
        blank=True,
        verbose_name="Доступ открыт до",
    )

    class Meta:
        db_table = "devices"
        verbose_name = "Устройство"
        verbose_name_plural = "Устройства"
        ordering = ("-id",)

    def __repr__(self):  # pragma: no cover
        return f"<Device {self.fingerprint[:8]} topic={self.topic_id}>"

    def __str__(self):
        return self.name or self.fingerprint[:12]


class QuestionShow(models.Model):
    """Факт показа вопроса устройству (24-часовое правило + токены)."""

    question = models.ForeignKey(
        Question,
        on_delete=models.CASCADE,
        related_name="shows",
        verbose_name="Вопрос",
    )
    device = models.ForeignKey(
        Device,
        on_delete=models.CASCADE,
        related_name="shows",
        verbose_name="Устройство",
    )
    shown_at = models.DateTimeField(
        default=client_now,
        db_index=True,
        verbose_name="Показан",
    )
    answer_token = models.CharField(
        max_length=36,
        unique=True,
        null=True,
        blank=True,
        db_index=True,
        verbose_name="Токен ответа",
        help_text="Используется для идемпотентной синхронизации офлайн-ответов",
    )
    answered_at = models.DateTimeField(
        null=True,
        blank=True,
        verbose_name="Отвечен",
    )

    class Meta:
        db_table = "question_shows"
        verbose_name = "Показ вопроса"
        verbose_name_plural = "Показы вопросов"
        ordering = ("-shown_at",)

    def __str__(self):
        return f"#{self.pk} — {self.question_id} → {self.device_id}"


class DeviceWeight(models.Model):
    """Персональный вес вопроса для конкретного устройства.

    Диапазон — [0, 1000]. 0 означает «ученик знает вопрос назубок»;
    клиент перестаёт его показывать.
    """

    device = models.ForeignKey(
        Device,
        on_delete=models.CASCADE,
        related_name="weights",
        verbose_name="Устройство",
    )
    question = models.ForeignKey(
        Question,
        on_delete=models.CASCADE,
        related_name="weights",
        verbose_name="Вопрос",
    )
    weight = models.IntegerField(
        default=WEIGHT_DEFAULT,
        verbose_name="Вес",
        help_text="0 — ученик знает вопрос назубок, 1000 — совсем не знает",
    )
    updated_at = models.DateTimeField(
        default=client_now,
        verbose_name="Обновлён",
    )

    class Meta:
        db_table = "device_weights"
        verbose_name = "Вес вопроса"
        verbose_name_plural = "Веса вопросов"
        unique_together = [("device", "question")]
        ordering = ("-updated_at",)

    def __str__(self):
        return f"{self.device_id} / {self.question_id} = {self.weight}"