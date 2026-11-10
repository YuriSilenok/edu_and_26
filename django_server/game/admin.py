"""Админка Django — заменяет самописную веб-панель FastAPI-версии.

Разделы и поля отображаются по-русски благодаря verbose_name в моделях;
здесь добавляем заголовки колонок, фильтры, поиск и группировку полей.

ИНТЕРАКТИВНЫЕ ВОПРОСЫ:
  У Question есть поле html_content. Если оно непустое — рядом
  показывается предпросмотр в iframe, чтобы родитель видел вопрос
  ровно так, как его увидит ученик. Песочница iframe разрешает
  выполнение JS, но не даёт доступа к родительской странице админки.
"""
from django.contrib import admin
from django.db.models import OuterRef, Subquery
from django.utils.safestring import mark_safe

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
    list_display = ("id", "text", "correct_answer", "topic", "enabled",
                    "is_html", "created_at")
    list_display_links = ("id", "text")
    list_filter = ("enabled", "topic__subject", "topic")
    list_editable = ("enabled",)
    search_fields = ("text", "correct_answer")
    autocomplete_fields = ("topic",)
    readonly_fields = ("created_at", "html_preview")
    ordering = ("id",)
    fieldsets = (
        (None, {"fields": ("topic", "text", "correct_answer", "enabled")}),
        ("Интерактивный вопрос (HTML)", {
            "fields": ("html_content", "html_preview"),
            "classes": ("collapse",),
            "description": (
                "Если поле заполнено, клиент покажет вопрос через WebView. "
                "JS внутри HTML должен в нужный момент вызвать "
                "<code>Android.onAnswer('ваш_ответ')</code>. "
                "Строка ответа должна совпадать с полем «Правильный ответ»."
            ),
        }),
        ("Служебное", {"fields": ("created_at",), "classes": ("collapse",)}),
    )

    @admin.display(description="HTML", boolean=True)
    def is_html(self, obj):
        return bool((obj.html_content or "").strip())

    @admin.display(description="Предпросмотр HTML")
    def html_preview(self, obj):
        if obj is None:
            return "—"
        html = (obj.html_content or "").strip()
        if not html:
            return "—"
        # Экранируем спецсимволы, чтобы безопасно вставить в srcdoc.
        safe = (
            html.replace("&", "&amp;")
                .replace('"', "&quot;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
        )
        # В srcdoc содержимое уже экранировано — браузер сам его раскодирует.
        return mark_safe(
            f'<iframe sandbox="allow-scripts" '
            f'style="width:100%;height:400px;border:1px solid #555;'
            f'background:#181a24;border-radius:6px;" '
            f'srcdoc="{safe}"></iframe>'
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
    fieldsets = (
        (None, {"fields": ("name", "fingerprint", "created_at")}),
        ("Текущее состояние", {"fields": ("subject", "topic", "unlocked_until")}),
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
        "is_correct",
        "answer_seconds",
        "answer_token",
    )
    list_display_links = ("id",)
    list_filter = ("device", "is_correct", "answered_at")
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
    list_display = ("id", "device", "question", "last_answer", "weight", "updated_at")
    list_display_links = ("id",)
    list_filter = ("device",)
    list_editable = ("weight",)
    search_fields = ("device__name", "question__text")
    autocomplete_fields = ("device", "question")
    readonly_fields = ("updated_at",)
    ordering = ("-updated_at",)

    def get_queryset(self, request):
        # Подтягиваем верность ПОСЛЕДНЕГО отвеченного показа для каждой пары
        # «устройство — вопрос», чтобы колонка «Последний ответ» не делала
        # отдельный запрос на каждую строку таблицы.
        latest_show = (
            QuestionShow.objects.filter(
                device_id=OuterRef("device_id"),
                question_id=OuterRef("question_id"),
                answered_at__isnull=False,
            )
            .order_by("-answered_at")
            .values("is_correct")[:1]
        )
        return (
            super()
            .get_queryset(request)
            .annotate(last_show_is_correct=Subquery(latest_show))
        )

    @admin.display(description="Последний ответ")
    def last_answer(self, obj):
        v = getattr(obj, "last_show_is_correct", None)
        if v is None:
            return mark_safe("<span style='color:#8a8f98'>—</span>")
        if v:
            return mark_safe(
                "<span title='Верный ответ' "
                "style='color:#2e7d32;font-weight:700;font-size:16px'>✔</span>"
            )
        return mark_safe(
            "<span title='Неверный ответ' "
            "style='color:#c62828;font-weight:700;font-size:16px'>✖</span>"
        )