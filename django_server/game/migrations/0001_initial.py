import datetime

import django.db.models.deletion
from django.db import migrations, models


class Migration(migrations.Migration):

    initial = True

    dependencies = []

    operations = [
        migrations.CreateModel(
            name="Subject",
            fields=[
                ("id", models.AutoField(auto_created=True, primary_key=True, serialize=False, verbose_name="ID")),
                ("name", models.CharField(max_length=120, unique=True)),
                ("order_index", models.IntegerField(default=0)),
            ],
            options={"db_table": "subjects"},
        ),
        migrations.CreateModel(
            name="Topic",
            fields=[
                ("id", models.AutoField(auto_created=True, primary_key=True, serialize=False, verbose_name="ID")),
                ("name", models.CharField(max_length=120)),
                ("order_index", models.IntegerField(default=0)),
                ("enabled", models.BooleanField(default=True)),
                ("subject", models.ForeignKey(
                    on_delete=django.db.models.deletion.CASCADE,
                    related_name="topics",
                    to="game.subject",
                )),
            ],
            options={
                "db_table": "topics",
                "unique_together": {("subject", "order_index")},
            },
        ),
        migrations.CreateModel(
            name="Question",
            fields=[
                ("id", models.AutoField(auto_created=True, primary_key=True, serialize=False, verbose_name="ID")),
                ("text", models.CharField(max_length=200)),
                ("correct_answer", models.CharField(max_length=50)),
                ("enabled", models.BooleanField(default=True)),
                ("created_at", models.DateTimeField(default=datetime.datetime.now)),
                ("topic", models.ForeignKey(
                    on_delete=django.db.models.deletion.CASCADE,
                    related_name="questions",
                    to="game.topic",
                )),
            ],
            options={"db_table": "questions"},
        ),
        migrations.CreateModel(
            name="Device",
            fields=[
                ("id", models.AutoField(auto_created=True, primary_key=True, serialize=False, verbose_name="ID")),
                ("fingerprint", models.CharField(max_length=64, unique=True)),
                ("name", models.CharField(blank=True, default="", max_length=120)),
                ("created_at", models.DateTimeField(default=datetime.datetime.now)),
                ("unlocked_until", models.DateTimeField(blank=True, null=True)),
                ("subject", models.ForeignKey(
                    blank=True, null=True,
                    on_delete=django.db.models.deletion.SET_NULL,
                    related_name="devices",
                    to="game.subject",
                )),
                ("topic", models.ForeignKey(
                    blank=True, null=True,
                    on_delete=django.db.models.deletion.SET_NULL,
                    related_name="devices_by_topic",
                    to="game.topic",
                )),
            ],
            options={"db_table": "devices"},
        ),
        migrations.CreateModel(
            name="QuestionShow",
            fields=[
                ("id", models.AutoField(auto_created=True, primary_key=True, serialize=False, verbose_name="ID")),
                ("shown_at", models.DateTimeField(db_index=True, default=datetime.datetime.now)),
                ("answer_token", models.CharField(blank=True, db_index=True, max_length=36, null=True, unique=True)),
                ("answered_at", models.DateTimeField(blank=True, null=True)),
                ("device", models.ForeignKey(
                    on_delete=django.db.models.deletion.CASCADE,
                    related_name="shows",
                    to="game.device",
                )),
                ("question", models.ForeignKey(
                    on_delete=django.db.models.deletion.CASCADE,
                    related_name="shows",
                    to="game.question",
                )),
            ],
            options={"db_table": "question_shows"},
        ),
        migrations.CreateModel(
            name="DeviceWeight",
            fields=[
                ("id", models.AutoField(auto_created=True, primary_key=True, serialize=False, verbose_name="ID")),
                ("weight", models.IntegerField(default=5)),
                ("updated_at", models.DateTimeField(default=datetime.datetime.now)),
                ("device", models.ForeignKey(
                    on_delete=django.db.models.deletion.CASCADE,
                    related_name="weights",
                    to="game.device",
                )),
                ("question", models.ForeignKey(
                    on_delete=django.db.models.deletion.CASCADE,
                    related_name="weights",
                    to="game.question",
                )),
            ],
            options={
                "db_table": "device_weights",
                "unique_together": {("device", "question")},
            },
        ),
    ]