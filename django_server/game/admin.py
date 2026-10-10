"""Админка Django — заменяет самописную веб-панель FastAPI-версии.

Разделы и поля отображаются по-русски благодаря verbose_name в моделях;
здесь мы добавляем заголовки колонок, фильтры, поиск и группировку полей.
"""
from django.contrib import admin

from .models import (
    Device,
    DeviceWeight,
    Question,
    QuestionShow,
    Subject,
    Topic,
)


# ---------------------------------------------------------------------------
# Инлайны
# ---------------------------------------------------------------------------
class TopicInline(admin.TabularInline):
    model = Topic
    extra = 0
    fields = ("name", "order_index", "enabled")
    verbose_name = "Тема"
    verbose_name_plural = "Темы предмета"
    ordering = ("order_index",)


class QuestionInline(admin.TabularInline):
    model = Question
    extra = 0
    fields = ("text", "correct_answer", "enabled")
    verbose_name = "Вопрос"
    verbose_name_plural = "Вопросы темы"
    show_change_link = True


class DeviceWeightInline(admin.TabularInline):
    model = DeviceWeight
    extra = 0
    fields = ("question", "weight", "updated_at")
    readonly_fields = ("updated_at",)
    autocomplete_fields = ("question",)
    verbose_name = "Вес"
    verbose_name_plural = "Персональные веса вопросов"


# ---------------------------------------------------------------------------
# Предметы
# ---------------------------------------------------------------------------
@admin.register(Subject)
class SubjectAdmin(admin.ModelAdmin):
    list_display = ("id", "name", "order_index", "topics_count")
    list_display_links = ("id", "name")
    list_editable = ("order_index",)
    search_fields = ("name",)
    ordering = ("order_index", "id")
    inlines = [TopicInline]

    @admin.display(description="Тем")
    def topics_count(self, obj):
        return obj.topics.count()


# ---------------------------------------------------------------------------
# Темы
# ---------------------------------------------------------------------------
@admin.register(Topic)
class TopicAdmin(admin.ModelAdmin):
    list_display = ("id", "name", "subject", "order_index", "enabled", "questions_count")
    list_display_links = ("id", "name")
    list_filter = ("enabled", "subject")
    list_editable = ("order_index", "enabled")
    search_fields = ("name",)
    autocomplete_fields = ("subject",)
    ordering = ("subject_id", "order_index")
    inlines = [QuestionInline]
    fieldsets = (
        (None, {"fields": ("subject", "name", "order_index", "enabled")}),
    )

    @admin.display(description="Вопросов")
    def questions_count(self, obj):
        return obj.questions.count()


# ---------------------------------------------------------------------------
# Вопросы
# ---------------------------------------------------------------------------
@admin.register(Question)
class QuestionAdmin(admin.ModelAdmin):
    list_display = ("id", "text", "correct_answer", "topic", "enabled", "created_at")
    list_display_links = ("id", "text")
    list_filter = ("enabled", "topic__subject", "topic")
    list_editable = ("enabled",)
    search_fields = ("text", "correct_answer")
    autocomplete_fields = ("topic",)
    readonly_fields = ("created_at",)
    ordering = ("id",)
    fieldsets = (
        (None, {"fields": ("topic", "text", "correct_answer", "enabled")}),
        ("Служебное", {"fields": ("created_at",), "classes": ("collapse",)}),
    )


# ---------------------------------------------------------------------------
# Устройства
# ---------------------------------------------------------------------------
@admin.register(Device)
class DeviceAdmin(admin.ModelAdmin):
    list_display = (
        "id",
        "name",
        "short_fingerprint",
        "subject",
        "topic",
        "unlocked_until",
        "created_at",
    )
    list_display_links = ("id", "name")
    list_filter = ("subject", "topic")
    search_fields = ("name", "fingerprint")
    autocomplete_fields = ("subject", "topic")
    readonly_fields = ("fingerprint", "created_at")
    ordering = ("-id",)
    inlines = [DeviceWeightInline]
    fieldsets = (
        (None, {
            "fields": ("name", "fingerprint", "created_at"),
        }),
        ("Текущее состояние", {
            "fields": ("subject", "topic", "unlocked_until"),
        }),
    )

    @admin.display(description="Отпечаток", ordering="fingerprint")
    def short_fingerprint(self, obj):
        return obj.fingerprint[:12]


# ---------------------------------------------------------------------------
# Показы вопросов
# ---------------------------------------------------------------------------
@admin.register(QuestionShow)
class QuestionShowAdmin(admin.ModelAdmin):
    list_display = (
        "id",
        "device",
        "question",
        "shown_at",
        "answered_at",
        "answer_token",
    )
    list_display_links = ("id",)
    list_filter = ("device", "answered_at")
    search_fields = ("answer_token",)
    autocomplete_fields = ("device", "question")
    readonly_fields = ("shown_at", "answered_at")
    date_hierarchy = "shown_at"
    ordering = ("-shown_at",)


# ---------------------------------------------------------------------------
# Веса вопросов
# ---------------------------------------------------------------------------
@admin.register(DeviceWeight)
class DeviceWeightAdmin(admin.ModelAdmin):
    list_display = ("id", "device", "question", "weight", "updated_at")
    list_display_links = ("id",)
    list_filter = ("device",)
    list_editable = ("weight",)
    search_fields = ("device__name", "question__text")
    autocomplete_fields = ("device", "question")
    readonly_fields = ("updated_at",)
    ordering = ("-updated_at",)