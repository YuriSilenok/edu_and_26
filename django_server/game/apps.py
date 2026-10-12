from django.apps import AppConfig


class GameConfig(AppConfig):
    default_auto_field = "django.db.models.AutoField"
    name = "game"
    verbose_name = "Тренажёр"

    def ready(self):
        # регистрируем post_migrate-хук для наполнения стартовыми данными
        from . import signals  # noqa: F401
        # включаем WAL для SQLite
        from . import sqlite_pragmas  # noqa: F401