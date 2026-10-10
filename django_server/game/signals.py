"""post_migrate-хук: наполняет БД стартовыми данными (как init_db() в FastAPI)."""
from django.db.models.signals import post_migrate
from django.dispatch import receiver


@receiver(post_migrate)
def seed_initial_data(sender, **kwargs):
    if sender.name != "game":
        return

    from .models import Question, Subject, Topic

    subject = Subject.objects.filter(name="Математика").first()
    if subject is not None:
        return

    subject = Subject.objects.create(name="Математика", order_index=0)

    mul = Topic.objects.create(
        subject=subject,
        name="Таблица умножения",
        order_index=0,
        enabled=True,
    )

    # 11 × 11 = 121 пример (0..10, обе стороны)
    bulk = []
    for a in range(0, 11):
        for b in range(0, 11):
            bulk.append(
                Question(
                    topic=mul,
                    text=f"{a} × {b} = ?",
                    correct_answer=str(a * b),
                    enabled=True,
                )
            )
    Question.objects.bulk_create(bulk)
    print(f"[init] Создан предмет «Математика», тема «Таблица умножения», вопросов: {len(bulk)}")