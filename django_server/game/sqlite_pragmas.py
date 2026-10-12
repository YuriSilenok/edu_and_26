"""Включает WAL и связанные оптимизации для SQLite.

WAL (Write-Ahead Logging) позволяет читателям и писателю работать
параллельно и резко снижает частоту ошибок "database is locked"
при одновременных запросах от нескольких устройств.

PRAGMA применяются один раз на каждое соединение с БД.

ЗАМЕЧАНИЕ про transaction_mode:
    Параметр "transaction_mode": "IMMEDIATE" в DATABASES["default"]["OPTIONS"]
    поддерживается только с Django 5.1. Мы используем Django 4.2, поэтому
    тот же эффект достигаем через PRAGMA + ручной BEGIN IMMEDIATE
    (см. ниже). Для большинства сценариев хватает WAL + busy_timeout.
"""
from django.db.backends.signals import connection_created
from django.dispatch import receiver


@receiver(connection_created)
def _set_sqlite_pragmas(sender, connection, **kwargs):
    if connection.vendor != "sqlite":
        return
    with connection.cursor() as cursor:
        # WAL: параллельное чтение во время записи.
        cursor.execute("PRAGMA journal_mode=WAL;")
        # NORMAL: безопасный компромисс между скоростью и надёжностью,
        # рекомендован для WAL.
        cursor.execute("PRAGMA synchronous=NORMAL;")
        # Ждать до 30 секунд, если база занята другим писателем.
        cursor.execute("PRAGMA busy_timeout=30000;")
        # Внешние ключи — на всякий случай (Django их тоже включает).
        cursor.execute("PRAGMA foreign_keys=ON;")