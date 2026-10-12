"""Настройки Django-проекта «Тренажёр по математике».

Сохраняем поведение FastAPI-версии:
  * тот же файл БД trainer.db рядом с manage.py;
  * USE_TZ=False, чтобы datetime-семантика совпадала с SQLAlchemy/SQLite;
  * APPEND_SLASH=False — API-роуты зарегистрированы без слеша.
"""
import os
from pathlib import Path

BASE_DIR = Path(__file__).resolve().parent.parent

SECRET_KEY = os.environ.get(
    "DJANGO_SECRET_KEY", "trainer-math-insecure-key-change-me-in-production"
)
DEBUG = os.environ.get("DJANGO_DEBUG", "1") == "1"
ALLOWED_HOSTS = ["*"]

INSTALLED_APPS = [
    "django.contrib.admin",
    "django.contrib.auth",
    "django.contrib.contenttypes",
    "django.contrib.sessions",
    "django.contrib.messages",
    "django.contrib.staticfiles",
    "game",
]

MIDDLEWARE = [
    "django.middleware.security.SecurityMiddleware",
    "django.contrib.sessions.middleware.SessionMiddleware",
    "django.middleware.common.CommonMiddleware",
    "django.middleware.csrf.CsrfViewMiddleware",
    "django.contrib.auth.middleware.AuthenticationMiddleware",
    "django.contrib.messages.middleware.MessageMiddleware",
    "django.middleware.clickjacking.XFrameOptionsMiddleware",
]

ROOT_URLCONF = "trainer.urls"
WSGI_APPLICATION = "trainer.wsgi.application"
ASGI_APPLICATION = "trainer.asgi.application"

TEMPLATES = [
    {
        "BACKEND": "django.template.backends.django.DjangoTemplates",
        "DIRS": [],
        "APP_DIRS": True,
        "OPTIONS": {
            "context_processors": [
                "django.template.context_processors.request",
                "django.contrib.auth.context_processors.auth",
                "django.contrib.messages.context_processors.messages",
            ],
        },
    },
]

DATABASES = {
    "default": {
        "ENGINE": "django.db.backends.sqlite3",
        "NAME": BASE_DIR / "trainer.db",
        "OPTIONS": {
            # Увеличенный таймаут: если база занята другим писателем, ждём
            # до 30 секунд, а не падаем сразу.
            "timeout": 30,
            # transaction_mode=IMMEDIATE заставляет каждую транзакцию сразу
            # захватывать write-lock, а не ждать до первой записи. Это
            # устраивает конкурентов в очередь вместо мгновенного падения
            # с "database is locked".
            "transaction_mode": "IMMEDIATE",
        },
    }
}

# Как в SQLAlchemy-версии: наивные локальные datetime (без UTC-конвертации)
USE_TZ = False
TIME_ZONE = os.environ.get("TZ", "UTC")

LANGUAGE_CODE = "ru-ru"
STATIC_URL = "static/"
STATIC_ROOT = BASE_DIR / "staticfiles"
DEFAULT_AUTO_FIELD = "django.db.models.AutoField"

# API-роуты без слеша, как в FastAPI
APPEND_SLASH = False

# CSRF отключим точечно для API через декоратор csrf_exempt,
# сессии всё равно нужны для админки.
SESSION_COOKIE_SAMESITE = "Lax"