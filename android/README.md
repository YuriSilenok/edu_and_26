# Android-приложение

Автономная таблица умножения 0–100: SQLite, первый запуск без сети, родительский режим и настройка фоновой работы. Сервера и HTTP-клиента нет.

Установка, правила весов, аналитика и публикация APK описаны в [корневом README](../README.md).

- `QuestionStore.java`: SQLite, генерация вопросов, миграция кэша, выбор и статистика.
- `MainActivity.java`: вопросы, настройка, родительская аналитика.
- `MonitorService.java`: foreground-монитор доступа с однократной инициализацией обработчиков.
- `BootReceiver.java`: восстановление сервиса после загрузки и обновления.
- `ParentGuard.java`: пароль, Device Admin и Device Owner.

Отладочная сборка: `gradlew.bat assembleDebug`. Релиз: `gradlew.bat assembleRelease -Pset.apk.names=true` с переменными подписи из корневого README. Требуются JDK 17 и SDK 34. Сборка APK не запускает тесты.
