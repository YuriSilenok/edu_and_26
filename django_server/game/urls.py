from django.urls import path

from . import views

urlpatterns = [
    path("register", views.api_register),
    path("questions/start", views.api_questions_start),
    path("questions/answer", views.api_questions_answer),
    path("questions/sync", views.api_questions_sync),
    path("questions/cache", views.api_questions_cache),
    path("questions/next", views.api_questions_next),   # ← новое
    path("weights", views.api_weights),
    path("state", views.api_state),
]