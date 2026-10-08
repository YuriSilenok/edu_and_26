# Тренажёр по математике — Android-приложение

Блокирует телефон ученика и даёт доступ за правильные ответы по математике.
Серверная часть — FastAPI (в соседней папке `server/`).

## Как работает

1. При запуске приложение автоматически **регистрирует устройство** на сервере
   по отпечатку (ANDROID_ID, генерируется при первом запуске и хранится в
   `SharedPreferences`).
2. Если сервер сообщил, что доступ разрешён (`unlocked_until` в будущем) —
   показывается экран «Доступ разрешён» с обратным отсчётом.
3. Если доступ заблокирован — ученик вводит ответ в поле ввода (белый текст
   на тёмном фоне) и отправляет его; время на каждый вопрос индивидуальное
   (`√вес + 10` секунд).
4. Каждый верный ответ продлевает доступ к телефону на **N минут**, где N —
   вес вопроса на момент ответа (целое число, по умолчанию 5; после ошибки +1,
   после успеха −1, но не меньше 1). Под вопросом показывается, сколько минут
   он принесёт.
5. **Случайный выбор вопросов**: сервер выбирает следующий вопрос по весам
   (аналог `random.choices`), но не чаще одного раза в 24 часа на устройство.
6. **Офлайн-режим**: вопросы (включая правильные ответы) кэшируются на
   устройстве; при отсутствии сети ученик может отвечать — ответы локально
   проверяются, копятся в очереди и отправляются на сервер при появлении сети
   (`/api/questions/sync`). Ответы защищены от повторов через `answer_token`.
7. **Напоминание**: раз в минуту приложение проверяет, не закончилось ли
   разрешённое время, и показывает сообщение «Пора пройти тест» поверх других
   окон (диалог в активном приложении или уведомление в статус-баре).

## Файлы

| Файл | Назначение |
|---|---|
| `src/main/java/com/example/pocom5/MainActivity.java` | Главный экран: блокировка, вопросы, доступ, таймеры, офлайн-кэш |
| `src/main/java/com/example/pocom5/Server.java` | Мини HTTP-клиент (HttpURLConnection + org.json) |
| `src/main/java/com/example/pocom5/Storage.java` | ANDROID_ID в SharedPreferences |
| `src/main/AndroidManifest.xml` | Манифест: activity `com.example.pocom5.MainActivity` |
| `build.gradle` | Сборка AGP 8.7.1, `minSdk 23` / `targetSdk 34` |

## Настройка адреса сервера

Откройте `src/main/java/com/example/pocom5/Server.java` и поменяйте:

```java
public static String BASE_URL = "http://xn--e1afhclgq.xn--p1ai:4499";
```

(домен `xn--e1afhclgq.xn--p1ai` — punycode-запись `силенок.рф` в коде:
`httpURLConnection` не умеет сам преобразовывать юникод-домены).
После изменения пересоберите APK.

## Сборка

Системные требования: JDK 17, Android SDK 34, Gradle 8.10.2 (см. wrapper).

```bash
# укажите путь к вашему Android SDK (или пропишите в android/local.properties)
export ANDROID_HOME="/path/to/android-sdk"
export ANDROID_SDK_ROOT="$ANDROID_HOME"

cd android
./gradlew clean assembleDebug
```

**Версия** берётся из git: тег `v1.2.3` → `1.2.3`; без тега —
`0.<число коммитов>.0+<sha>`. Принудительно:

```bash
./gradlew assembleDebug -Pversion.override=1.2.3
```

**Имя APK** по умолчанию `pocom5-hello-world-debug.apk`
(`android/build/outputs/apk/debug/`). Чтобы включить версию в имя:

```bash
./gradlew assembleDebug -Pset.apk.names=true
# → pocom5-hello-world-1.2.3-debug.apk (или pocom5-hello-world-0.42.0-debug.apk)
```

**Печать версии** без сборки:

```bash
./gradlew -q printVersion
```

### Windows (build.bat)

Из корня проекта: `build.bat` собирает `assembleDebug`. Ключевые флаги:

| Флаг | Действие |
|---|---|
| `--clean` | Полная пересборка (`clean assembleDebug`) |
| `--set-apk-names` | Версия в имени APK |
| `--version 1.2.3` | Принудительная версия |
| `-- <args>` | Доп. аргументы Gradle |

Пример: `build.bat --clean --set-apk-names --version 0.1.0`.

## Публикация релизов (GitHub Actions)

Воркфлоу `.github/workflows/release.yml` (в корне репозитория):

- **Пуш тега** `vX.Y.Z` — автоматический стабильный релиз.
- **workflow_dispatch** — ручная сборка с указанием версии и пометкой prerelease.

Release создаётся с APK вида `pocom5-hello-world-<версия>-debug.apk`.

## Установка на POCO M5

1. Включите режим разработчика: **Настройки → О телефоне → Версия MIUI** (7 тапов),
   затем **Параметры разработчика → USB-отладка**.
2. Подключите телефон по USB.
3. `$ANDROID_HOME/platform-tools/adb.exe install -r <путь к apk>`