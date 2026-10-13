"""Добавляет в предмет «Математика» темы умножения, деления и сложения.

Запуск:
    python manage.py add_addition_topics

Идемпотентно: если тема с таким именем уже существует, вопросы в неё не
добавляются. order_index вычисляется автоматически как следующий свободный
среди тем предмета — повторный запуск не сломает unique_together.
"""
from django.core.management.base import BaseCommand
from django.db import transaction

from game.models import Question, Subject, Topic

# Размер батча для bulk_create. SQLite ограничен ~999 параметрами на запрос,
# но Django сам разбивает большие bulk_create на подзапросы, так что 500 —
# безопасное и быстрое значение.
BATCH_SIZE = 500


class Command(BaseCommand):
    help = (
        "Добавляет темы: таблица умножения, деление (обратные примеры), "
        "сложение двузначного с однозначным и двузначного с двузначным"
    )

    def handle(self, *args, **options):
        subject = Subject.objects.filter(name="Математика").first()
        if subject is None:
            self.stderr.write(self.style.ERROR(
                "Предмет «Математика» не найден. Сначала создайте его "
                "(обычно он создаётся автоматически при migrate)."
            ))
            return

        # 1) Таблица умножения: множители 1..9 → 81 вопрос
        self._ensure_topic(
            subject=subject,
            name="Таблица умножения",
            questions=(
                (f"{a} × {b} =", str(a * b))
                for a in range(1, 10)
                for b in range(1, 10)
            ),
        )

        # 2) Деление — обратные примеры к таблице умножения.
        # Для каждого a × b = c генерируем c : a = b.
        # Второй обратный пример c : b = a получится при паре (b, a).
        self._ensure_topic(
            subject=subject,
            name="Деление (таблица умножения)",
            questions=(
                (f"{a * b} : {a} =", str(b))
                for a in range(1, 10)
                for b in range(1, 10)
            ),
        )

        # 3) Двузначное + однозначное: 10..99 + 1..9 → 810 вопросов
        self._ensure_topic(
            subject=subject,
            name="Сложение двузначного и однозначного",
            questions=(
                (f"{a} + {b} =", str(a + b))
                for a in range(10, 100)
                for b in range(1, 10)
            ),
        )

        # 4) Двузначное + двузначное: 10..99 + 10..99 → 8100 вопросов
        self._ensure_topic(
            subject=subject,
            name="Сложение двузначного и двузначного",
            questions=(
                (f"{a} + {b} =", str(a + b))
                for a in range(10, 100)
                for b in range(10, 100)
            ),
        )

    # ------------------------------------------------------------------
    # Внутренние хелперы
    # ------------------------------------------------------------------
    def _next_order_index(self, subject) -> int:
        last = (
            Topic.objects.filter(subject=subject)
            .order_by("-order_index")
            .first()
        )
        return (last.order_index + 1) if last else 0

    def _ensure_topic(self, subject, name: str, questions) -> None:
        if Topic.objects.filter(subject=subject, name=name).exists():
            self.stdout.write(f"Тема «{name}» уже существует — пропускаем")
            return

        order_index = self._next_order_index(subject)

        with transaction.atomic():
            topic = Topic.objects.create(
                subject=subject,
                name=name,
                order_index=order_index,
                enabled=True,
            )

            batch = []
            total = 0
            for text, correct_answer in questions:
                batch.append(
                    Question(
                        topic=topic,
                        text=text,
                        correct_answer=correct_answer,
                        enabled=True,
                    )
                )
                if len(batch) >= BATCH_SIZE:
                    Question.objects.bulk_create(batch)
                    total += len(batch)
                    batch = []

            if batch:
                Question.objects.bulk_create(batch)
                total += len(batch)

        self.stdout.write(self.style.SUCCESS(
            f"Тема «{name}» создана "
            f"(id={topic.id}, order_index={order_index}), "
            f"вопросов добавлено: {total}"
        ))