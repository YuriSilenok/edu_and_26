"""ORM-модели Django."""
from __future__ import annotations

from django.db import models

from .constants import WEIGHT_DEFAULT, client_now


class Subject(models.Model):
    name = models.CharField(max_length=120, unique=True, verbose_name="Название")
    order_index = models.IntegerField(default=0, verbose_name="Порядок")

    class Meta:
        db_table = "subjects"
        verbose_name = "Предмет"
        verbose_name_plural = "Предметы"
        ordering = ("order_index", "id")

    def __str__(self):
        return self.name


class Topic(models.Model):
    subject = models.ForeignKey(
        Subject, on_delete=models.CASCADE, related_name="topics",
        verbose_name="Предмет",
    )
    name = models.CharField(max_length=120, verbose_name="Название")
    order_index = models.IntegerField(default=0, verbose_name="Порядок")
    enabled = models.BooleanField(default=True, verbose_name="Включена")

    class Meta:
        db_table = "topics"
        verbose_name = "Тема"
        verbose_name_plural = "Темы"
        unique_together = [("subject", "order_index")]
        ordering = ("subject_id", "order_index", "id")

    def __str__(self):
        return self.name


class Question(models.Model):
    topic = models.ForeignKey(
        Topic, on_delete=models.CASCADE, related_name="questions",
        verbose_name="Тема",
    )
    text = models.CharField(max_length=200, verbose_name="Текст вопроса")
    correct_answer = models.CharField(max_length=200, verbose_name="Правильный ответ")
    html_content = models.TextField(
        blank=True, default="", verbose_name="HTML-контент",
        help_text="Если заполнено — клиент показывает этот HTML вместо текста.",
    )
    enabled = models.BooleanField(default=True, verbose_name="Включён")
    created_at = models.DateTimeField(default=client_now, verbose_name="Создан")

    class Meta:
        db_table = "questions"
        verbose_name = "Вопрос"
        verbose_name_plural = "Вопросы"

    def __str__(self):
        return self.text


class Device(models.Model):
    fingerprint = models.CharField(
        max_length=64, unique=True, verbose_name="Отпечаток устройства",
    )
    name = models.CharField(
        max_length=120, default="", blank=True,
        verbose_name="Имя ученика / устройства",
    )
    created_at = models.DateTimeField(default=client_now, verbose_name="Зарегистрировано")

    subject = models.ForeignKey(
        Subject, on_delete=models.SET_NULL, null=True, blank=True,
        related_name="devices", verbose_name="Предмет",
    )
    topic = models.ForeignKey(
        Topic, on_delete=models.SET_NULL, null=True, blank=True,
        related_name="devices_by_topic", verbose_name="Активная тема",
    )
    unlocked_until = models.DateTimeField(
        null=True, blank=True, verbose_name="Доступ открыт до",
    )
    avg_answer_seconds = models.FloatField(
        default=5.0,
        verbose_name="Среднее время ответа, сек",
        help_text="Среднее по последним 20 ответам. Если ответов меньше — "
                  "недостающие считаются как 5 секунд.",
    )

    class Meta:
        db_table = "devices"
        verbose_name = "Устройство"
        verbose_name_plural = "Устройства"
        ordering = ("-id",)

    def __str__(self):
        return self.name or self.fingerprint[:12]


class QuestionShow(models.Model):
    question = models.ForeignKey(
        Question, on_delete=models.CASCADE, related_name="shows",
        verbose_name="Вопрос",
    )
    device = models.ForeignKey(
        Device, on_delete=models.CASCADE, related_name="shows",
        verbose_name="Устройство",
    )
    shown_at = models.DateTimeField(default=client_now, db_index=True, verbose_name="Показан")
    answer_token = models.CharField(
        max_length=36, unique=True, null=True, blank=True, db_index=True,
        verbose_name="Токен ответа",
    )
    answered_at = models.DateTimeField(null=True, blank=True, verbose_name="Отвечен")
    answer_seconds = models.FloatField(
        null=True, blank=True,
        verbose_name="Время ответа, сек",
        help_text="Сколько секунд прошло от показа до ответа. "
                  "null — просрочено (ответ не пришёл за 2×среднего).",
    )
    is_correct = models.BooleanField(
        null=True, blank=True,
        verbose_name="Ответ верный",
        help_text="Верность ответа на этот показ. "
                  "null — ответа ещё не было или статус неизвестен.",
    )

    class Meta:
        db_table = "question_shows"
        verbose_name = "Показ вопроса"
        verbose_name_plural = "Показы вопросов"
        ordering = ("-shown_at",)

    def __str__(self):
        return f"#{self.pk} — {self.question_id} → {self.device_id}"


class DeviceWeight(models.Model):
    device = models.ForeignKey(
        Device, on_delete=models.CASCADE, related_name="weights",
        verbose_name="Устройство",
    )
    question = models.ForeignKey(
        Question, on_delete=models.CASCADE, related_name="weights",
        verbose_name="Вопрос",
    )
    weight = models.IntegerField(default=WEIGHT_DEFAULT, verbose_name="Вес")
    updated_at = models.DateTimeField(default=client_now, verbose_name="Обновлён")

    class Meta:
        db_table = "device_weights"
        verbose_name = "Вес вопроса"
        verbose_name_plural = "Веса вопросов"
        unique_together = [("device", "question")]
        ordering = ("-updated_at",)

    def __str__(self):
        return f"{self.device_id} / {self.question_id} = {self.weight}"