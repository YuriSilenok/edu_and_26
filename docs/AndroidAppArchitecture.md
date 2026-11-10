# Архитектура Android-приложения «Тренажёр математики»

> Документация описывает механизмы работы Android-приложения `com.example.pocom5`.
> Пакет: `com.example.pocom5` · Сборка: AGP 8.7.1, minSdk 23, targetSdk 34.

---

## 1. Общее назначение

Приложение — «родительский контроль + тренажёр математики». Пока ребёнок имеет доступ
к телефону, он может использовать его свободно до истечения таймера. Когда время
выйдет — телефон блокируется полноэкранным оверлеем, и доступ возвращается только
после правильного ответа на математический пример.

Ключевые функциональные требования, реализованные в этом коде:

| Код | Требование |
|---|---|
| **FR-WDG-01** | Виджет на рабочем столе «Обратный отсчёт до блокировки» |
| **FR-OVR-01** | Полноэкранный оверлей-блокировщик, показывающийся, когда время вышло |
| **FR-OVR-02** | Поведение оверлея: отсутствие поля ввода/вопроса, кнопки «Решить задачи» и «Родительский режим» |
| — | Офлайн-режим: кэш вопросов, локальная проверка ответов, очередь синхронизации |

---

## 2. Карта исходного кода

```
android/src/main/
├── AndroidManifest.xml                  # Манифест: права, activity, сервис, виджет, приёмники
├── java/com/example/pocom5/
│   ├── MainActivity.java                # Главный экран (блокировка/вопросы/доступ/таймеры)
│   ├── MonitorService.java              # Foreground-сервис: фоновая проверка доступа
│   ├── BlockerOverlay.java              # Полноэкранный оверлей-блокировщик (WindowManager)
│   ├── CountdownWidgetProvider.java     # AppWidgetProvider виджета «обратный отсчёт»
│   ├── AccessState.java                 # SharedPreferences: единственный источник правды
│   ├── QuestionStore.java               # Офлайн-кэш вопросов, 24ч-правило, очередь ответов
│   ├── ReminderNotifier.java            # Системные уведомления (status-bar)
│   ├── ParentGuard.java                 # Пароль, Device Admin, Device Owner
│   ├── AdminReceiver.java               # Приёмник команд администратора устройства
│   ├── BootReceiver.java                # Перезапуск MonitorService после BOOT_COMPLETED
│   ├── Server.java                      # Мини HTTP-клиент (HttpURLConnection)
│   └── Storage.java                     # ANDROID_ID устройства
└── res/
    ├── layout/countdown_widget.xml      # Раскладка виджета (плейсхолдеры)
    ├── xml/countdown_widget_info.xml    # Метаданные виджета (updatePeriodMillis=0)
    ├── xml/device_admin.xml             # Политики Device Admin (force-lock)
    └── drawable/widget_bg.xml           # Тёмный скруглённый фон виджета
```

---

## 3. Жизненный цикл запуска

### 3.1 Холодный запуск (первый раз после установки)

1. Пользователь открывает **MainActivity** (лаунчер, `android.intent.action.MAIN`).
2. `MainActivity.onCreate()`:
   - получает/создаёт `ANDROID_ID` (`Storage.getAndroidId`) и сохраняет в SharedPreferences;
   - строит корневой `LinearLayout` (тёмный фон `#181A24`);
   - создаёт `BlockerOverlay` с колбэками (см. §5.2);
   - **если пароль ещё не задан** (`!ParentGuard.hasPassword`) — показывает экран
     установки пароля (`showParentSetup`), **иначе** — запускает `startServerFlow()`;
   - вызывает `ensureOverlayPermission()` (см. §5.4).
3. Родитель задаёт пароль (мин. 4 символа, двойной ввод):
   - `ParentGuard.setPassword()` сохраняет соль + `SHA-256(соль|пароль)` в prefs `parent_guard`;
   - `ParentGuard.requestAdmin()` открывает системный диалог **добавления приложения
     как администратора устройства** (Device Admin) — это защита от штатного удаления;
   - после установки запускается `startServerFlow()`.
4. `startServerFlow()`: в отдельном потоке вызывает `initFromServer()`.

### 3.2 Регистрация и проверка доступа (`initFromServer` → `refreshState`)

```java
POST /api/register            тело: { "android_id": "<ANDROID_ID>" }
        →  ответ: { "fingerprint": "..." }        // хранится в поле fingerprint

GET  /api/questions/sync      синхронизация накопленных офлайн-ответов (см. §7)
GET  /api/questions/cache?fingerprint=...   обновление офлайн-кэша вопросов
GET  /api/state?fingerprint=...             → { "unlocked_until": "<ISO-8601>" }
```

- `unlocked_until` парсится кастомным парсером `ISO8601ToMillis()` (учитывает
  часовой пояс, чтобы на эмуляторе с зоной Asia/Shanghai не было ложной блокировки).
- **Если сервер вернул значение больше текущего** — обновляется `unlockUntil` и
  дублируется в `AccessState.setUnlockUntil()`.
- После этого вызывается `applyAccessScreen()` и **запускается `MonitorService`**.
- Если сервер недоступен, но есть ещё не истёкшее локальное время — показываем
  экран «Доступ разрешён», иначе — экран ошибки с кнопкой «Повторить».

### 3.3 Повторные запуски

- Пароль уже есть → сразу `startServerFlow()`.

### 3.4 После перезагрузки устройства

1. Android посылает broadcast **`BOOT_COMPLETED`**.
2. `BootReceiver.onReceive()` вызывает `MonitorService.start(context)`.
3. Сервис сам читает `AccessState` и, если `unlockUntil` уже истёк, показывает
   оверлей. Это защищает от «ребут = сброс блокировки».

---

## 4. Единый источник правды: AccessState

| Компонент | Читает | Пишет |
|---|---|---|
| `MainActivity` | кэш `unlockUntil` в памяти | `AccessState.setUnlockUntil` / `clear` |
| `MonitorService` | `AccessState.getUnlockUntil` | — |
| `CountdownWidgetProvider` | `AccessState.getUnlockUntil` | — |
| `BootReceiver` | — | запуск `MonitorService` |

- **Ключ хранения:** prefs `access_state` → `unlock_until_ms` (мс эпохи; `0` = нет окна).
- Все записи из MainActivity идут через `AccessState`, чтобы фоновый сервис и виджет
  видели одно и то же значение, даже когда Activity убита/свёрнута/перезагружена.
- SharedPreferences-слушатель в `MonitorService` перепланирует проверку **сразу**
  при изменении ключа (см. §6.4).

---

## 5. MainActivity — главный экран

### 5.1 Экраны (состояния UI)

| Экран | Когда | Что показывает |
|---|---|---|
| `showParentSetup` | первый запуск | два поля пароля + кнопка «Установить защиту» |
| `showLocked` | `unlockUntil` в прошлом | «Телефон заблокирован», кнопка «Начать занятия» |
| `renderQuestion` | во время ответа | таймер доступа + вопрос + поле ответа + «Ответить» |
| `showUnlocked` | `unlockUntil` в будущем | «🎉 Доступ разрешён!» + таймер + «Решать задачи» / «Пользоваться телефоном» |
| `showParentalPanel` | вход по паролю родителя | статус защиты, смена пароля, блокировка экрана, снятие защиты |
| `showError` | нет связи с сервером | сообщение + «Повторить» |

### 5.2 Оверлей-блокировщик (`BlockerOverlay`)

- Создаётся один раз в `onCreate` с колбэками:
  - `onBlockerOpenApp()` — запускает новую `MainActivity`
    (`FLAG_ACTIVITY_NEW_TASK | SINGLE_TOP | CLEAR_TOP`);
  - `onBlockerParentMode()` — запрашивает пароль родителя и открывает
    панель родительского режима.
- `maybeShowBlockerOnResume()` — при возврате в приложение, если время истекло,
  показывает панель заново.
- Детали окна оверлея — в §11 (BlockerOverlay как класс).

### 5.3 Жизненный цикл вопросов

1. **`startQuestions(bonus)`** — грузит вопрос:
   - онлайн: `POST /api/questions/start` → `{ question: {...} }`;
   - офлайн (нет сети): `QuestionStore.pickNext()` из кэша.
2. **`renderQuestion()`** — строит экран: таймер, текст вопроса (44px), награду
   («+N мин за верный ответ»), `EditText` с белым текстом и подсказкой, кнопку
   «Ответить». `IME_ACTION_GO` = Enter отправляет ответ. Автоматически открывает
   мягкую клавиатуру (`InputMethodManager.showSoftInput`).
3. **`submitAnswerText()`**:
   - онлайн: `POST /api/questions/answer` с `fingerprint`, `question_id`,
     `answer_token` (если есть), `answer_text`, `seconds`;
   - при ошибке сети: `answerOffline()` → локальная проверка + очередь (см. §7);
   - блокировка двойных нажатий через флаг `answering`.
4. **`handleAnswer(res)`**:
   - показывает результат («✅ Верно! +N минут» / «❌ Неверно…»);
   - при правильном ответе продлевает `unlockUntil` (из `answer_result.unlocked_until`
     или локальный расчёт) и пишет в `AccessState`;
   - показывает результат 5 секунд, затем `renderQuestion()` очищает поле ввода
     и статус и выводит `next_question` (или возвращает к доступному/блок-экрану);
   - в bonus-тренировке («Готово») — просто возврат к таймеру.

### 5.4 Право «Поверх других приложений»

- `ensureOverlayPermission()`:
  - если `Build.VERSION.SDK_INT >= 23 && !Settings.canDrawOverlays(this)` —
    запускает системный экран `Settings.ACTION_MANAGE_OVERLAY_PERMISSION`.
- Без этого права оверлей не показывается и используется **системное уведомление**
  (см. §8).

### 5.5 Жизненный цикл Activity

| Метод | Действие |
|---|---|
| `onCreate` | инициализация, пароль/сервер-флоу, оверлей, `ensureOverlayPermission` |
| `onResume` | `isActivityVisible = true`; `MonitorService.start`; перезапуск тикера; `maybeShowBlockerOnResume` |
| `onPause` | `isActivityVisible = false`; стоп тикера; скрыть панель (дальше — сервис) |
| `onDestroy` | то же + `AccessState` не трогается (сервис продолжает работать) |

---

## 6. MonitorService — фоновый сторож

### 6.1 Запуск и жизненный цикл

- Запускается из трёх мест: `MainActivity.onResume`, `MainActivity.refreshState`,
  `BootReceiver`. Повторные вызовы безопасны (идемпотентны).
- `start()`: на Android 8+ (`SDK_INT >= 26`) через `startForegroundService()`
  (иначе system exception), на Android 6/7 — через `startService()`.
- `onStartCommand()` возвращает **`START_STICKY`** — ОС перезапустит сервис, если
  его попытаются остановить без согласия приложения.
- `startForegroundWithNotification()` вызывает `startForeground(42, ...)` и создаёт
  постоянное (`setOngoing(true)`) уведомление «Тренажёр активен» — это маркер
  foreground-сервиса в статус-баре. Ссылку на Activity сервис **не хранит**.

### 6.2 Потоки работы

В `setup()` на главном looper (Handler) создаются три задачи:

| Задача | Период | Что делает |
|---|---|---|
| `checkTask` | динамический (≤45 с, точнее — см. §6.4) | `checkOnce()` → самоперепланирование `scheduleNextCheck()` |
| `widgetTickTask` | 1000 мс | `CountdownWidgetProvider.updateAll()` |
| `prefsListener` | событие | перепланирование проверки + перерисовка виджета |

### 6.3 `checkOnce()` — решение о блокировке

```
until = AccessState.getUnlockUntil(...)
now   = System.currentTimeMillis()

если MainActivity.isActivityVisible:
    оверлей скрыть (не дублируем панель Activity) → return

если until > 0 и now >= until:                 # время вышло
    если !QuestionStore.hasQuestions:          # нечего показать
        ReminderNotifier.show(...)             # только уведомление
        оверлей скрыть → return
    если BlockerOverlay.canDrawOverlays:
        overlay.show("")                       # текст игнорируется (FR-OVR-01.2.7)
    иначе:
        ReminderNotifier.show(...)             # нет права — уведомление
иначе:                                          # время есть / окна нет
    оверлей скрыть
```

Любое исключение гасится — «сервис никогда не падает».

### 6.4 Динамическое перепланирование

`scheduleNextCheck()`:

- если до истечения меньше `CHECK_INTERVAL_MS` (45 с) — ставит пост **ровно на
  момент истечения** (`postDelayed(checkTask, until - now)`);
- иначе — обычный `CHECK_INTERVAL_MS`.
- Слушатель `unlock_until_ms` в `access_state` вызывает `scheduleNextCheck()` +
  `updateAll()` + немедленный `post(checkTask)` — задержки реакции на продление нет.

### 6.5 Tear-down

`teardown()` при `onDestroy`: снимается `prefsListener`, скрывается оверлей,
`removeCallbacksAndMessages(null)` останавливает все задачи, ссылки обнуляются
(повторный `onStartCommand` не создаст вторую копию).

---

## 7. Офлайн-режим (QuestionStore + MainActivity)

### 7.1 Хранилище (prefs `offline_cache`)

| Ключ | Что хранит |
|---|---|
| `questions_cache` | JSON-массив вопросов с `correct_answer` (и `weight`/`minutes`) |
| `shown_question_ids` | карта `question_id → ms` последнего показа (только диагностика на экране «Кэш» родительской панели; выбор вопроса не ограничивает) |
| `pending_answers` | очередь неотправленных ответов |
| `last_sync_ms` | время последней синхронизации |
| `local_unlock_until` | локальная «продлёнка» (не синхронизированные с сервером минуты) |

### 7.2 Выбор вопроса (`QuestionStore.pickNext`)

1. Кандидаты — **все вопросы кэша** с весом `> 0`. Ограничения по времени показа
   **нет**: вопрос может выпасть снова сразу после ответа.
2. Выбор с вероятностью, пропорциональной весу (`random.choices`).
3. Показанный вопрос помечается в `shown_question_ids` (время последнего показа
   используется только для колонки «shown» на отладочном экране «Кэш»).

### 7.3 Локальный ответ (`MainActivity.answerOffline`)

- Сверка с `correct_answer` после нормализации (`' 7 '`→`7`, `'07'`→`7`, `'7.0'`→`7`,
  запятая→точка).
- Ответ кладётся в очередь `pending_answers` (без дублей по `answer_token`; токен
  генерируется локально, если его нет).
- При верном ответе доступ продлевается **от текущего конца** сессии
  (`max(unlockUntil, local_unlock_until, now)`), а не от `now` — иначе 5 ответов
  подряд дали бы 5 минут вместо 25.

### 7.4 Синхронизация (`syncPendingAnswers`)

- Вызывается из `refreshState()` (в `initFromServer`).
- `POST /api/questions/sync` с `{ fingerprint, items: [...] }`.
- Ответ сервера содержит `results[]` со статусом **`applied`** или **`skipped`**:
  - `applied` — ответ принят и применён;
  - `skipped` — повтор/вопрос удалён: очередь тоже чистится, чтобы ответ не
    «улетал» вечно и не давал двойную награду через 7 дней.
- Если сервер вернул новый `unlocked_until >= local` — локальная продлёнка
  обнуляется (серверная версия приоритетнее).

---

## 8. Уведомления (ReminderNotifier)

- Используется, когда **оверлей невозможен**: нет права «поверх окон», нет вопросов
  для показа, сервис не смог показать панель.
- `show()`:
  - создаёт канал `trainer_reminders` (Android 8+, `SDK_INT >= 26`);
  - `Notification.Builder` → «Пора пройти тест» в статус-баре с high-приоритетом;
  - `PendingIntent` на `MainActivity` (`SINGLE_TOP | CLEAR_TOP`,
    `FLAG_UPDATE_CURRENT` + `FLAG_IMMUTABLE` на API 23+);
  - клик по уведомлению открывает тренажёр.
- Любая ошибка молча игнорируется.

---

## 9. Родительский контроль (ParentGuard / AdminReceiver)

### 9.1 Пароль

- Хранится как `SHA-256(salt|password)` в prefs `parent_guard` (`salt`, `hash`).
- Открытым текстом не хранится. Проверка — константного времени (`constantTimeEquals`).
- Функции: `setPassword`, `checkPassword`, `hasPassword`, `clear`.

### 9.2 Device Admin (администратор устройства)

- `requestAdmin()` открывает системный диалог `DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN`.
- Пока приложение — активный администратор, **Android не позволит удалить его
  штатно**: в диалоге удаления система сначала требует отключить админа.
- `AdminReceiver.onDisableRequested()` показывает предупреждение (нельзя обойти
  без отключения админа); `onDisabled()` — toast «Защита снята…».
- Политики (`device_admin.xml`): `force-lock` (кнопка «Заблокировать экран сейчас»).
- Кнопка «Заблокировать экран сейчас» в панели родителя вызывает `ParentGuard.lockScreen()`.

### 9.3 Device Owner (полный контроль, назначается через adb)

- `onProfileProvisioningComplete()`: если приложение — Device Owner, вызывается
  `DevicePolicyManager.setUninstallBlocked(admin, package, true)` — блокировка
  удаления **без диалогов**.
- `isDeviceOwner()` / `isAdmin()` показывают статус в панели родителя.
- Назначение через adb — см. README (`android/README.md`).

### 9.4 Снятие защиты

В `showParentalPanel()` → кнопка «Снять защиту…» (с подтверждением):

1. `MonitorService.stop()` — останавливаем фонового сторожа;
2. `AccessState.clear()` — сброс окна доступа;
3. `ParentGuard.unblockUninstall()` — снять блокировку удаления (если Device Owner);
4. `ParentGuard.disableAdmin()` — отключить администратора;
5. `ParentGuard.clear()` — удалить salt/hash.

После этого приложение удаляется обычным способом.

---

## 10. Виджет «Обратный отсчёт до блокировки» (CountdownWidgetProvider)

### 10.1 Регистрация

Манифест объявляет `<receiver android:name=".CountdownWidgetProvider">` с
`android.appwidget.action.APPWIDGET_UPDATE`. Метаданные — `countdown_widget_info.xml`:

- `minWidth=110dp`, `minHeight=40dp`, `resizeMode=horizontal|vertical`;
- `widgetCategory="home_screen"`;
- `updatePeriodMillis="0"` — **системного обновления нет**: перерисовку делает
  `MonitorService` (1 Гц) и событие изменения `unlock_until_ms`.

### 10.2 Раскладка (`countdown_widget.xml`)

Вертикальный `LinearLayout` на `@drawable/widget_bg` (тёмный скруглённый прямоугольник):

| id (стабильный ресурс) | Элемент |
|---|---|
| `widget_root` | корень |
| `widget_title` | заголовок (10dip) |
| `widget_time` | крупный счётчик (20dip) |
| `widget_status` | подпись (10dip) |

Числовые ID берутся из `stableIds.txt` AGP (детерминированы от имён).

### 10.3 Три состояния (`buildViews`)

| Условие | title | time | status | цвет time |
|---|---|---|---|---|
| `until>0 && left>0` | ⏳ Доступ разрешён | `m:ss` | Заблокируется через… | оранжевый |
| `until>0` (время вышло) | 🔒 Телефон заблокирован | `00:00` | Реши пример… | красный |
| `until==0` | Доступ не активен | `--:--` | Тренажёр на связи | серый |

### 10.4 Обновление

1. **`onEnabled`** — при добавлении на рабочий стол сразу рисует актуальное
   состояние (не ждёт тик сервиса — лаунчер на MEmu иначе покажет «Не удалось
   загрузить»).
2. **`widgetTickTask`** (MonitorService) — 1 Гц: `updateAll()`.
3. **prefsListener** — при изменении `unlock_until_ms` перерисовка немедленно.
4. `updateAll()` обходит `AppWidgetManager.getAppWidgetIds`, каждый id —
   `updateAppWidget(rv)`; ошибка одного экземпляра не роняет остальные;
   любой сбой логируется с тегом `CountdownWidget` (для logcat).

### 10.5 Клик по виджету

`rv.setOnClickPendingIntent(VIEW_ROOT, pi)` — открывает `MainActivity`
(`FLAG_ACTIVITY_NEW_TASK | SINGLE_TOP | CLEAR_TOP`; `FLAG_IMMUTABLE` на API 23+).
Ошибка настройки клика не мешает виджету работать как дисплей.

### 10.6 Отказоустойчивость

- `buildViews` при сбое возвращает пустой `RemoteViews` (инфлейтится без ошибок);
---

## 11. BlockerOverlay — устройство окна

### 11.1 Тип окна и флаги (`makeLayoutParams`)

```java
type = SDK_INT >= 26 ? TYPE_APPLICATION_OVERLAY : TYPE_PHONE;
LayoutParams(
    MATCH_PARENT, MATCH_PARENT,          // полный экран
    type,
    FLAG_NOT_FOCUSABLE
        | FLAG_LAYOUT_IN_SCREEN
        | FLAG_KEEP_SCREEN_ON,
    PixelFormat.TRANSLUCENT);
lp.gravity = Gravity.TOP | Gravity.START;
```

- **`FLAG_NOT_FOCUSABLE`** (FR-OVR-02.3.1/02.3.2): окно не принимает фокус ввода —
  клавиатура не вызывается, касания идут сразу в кнопки, минуя IME.
- **`FLAG_NOT_TOUCHABLE` намеренно НЕ ставится** — панель должна перехватывать касания.
- `FLAG_LAYOUT_NO_LIMITS` убран после опыта на MEmu (замедлял hit-testing).
- `PixelFormat.TRANSLUCENT` — оверлей полупрозрачный.

### 11.2 Потокобезопасность

- `show()`/`hide()` выполняют работу через `Handler(Looper.getMainLooper())`
  (`onMainThread`); если постинг падает — выполняется напрямую (fallback).
- Панель строится заново при каждом `show()`.

### 11.3 UI панели (FR-OVR-01.2.1–01.2.5, FR-OVR-02.3.6/02.3.7)

На панели **нет** поля ввода, текста вопроса и проверки ответа — это заглушка:

1. Заголовок «⏰ Время вышло» (32px, оранжевый).
2. Пояснение «Реши пример, чтобы вернуть доступ к телефону.» (20px).
3. Кнопка **«Решить задачи»** — `hide()` синхронно, затем
   `callbacks.onBlockerOpenApp()` (без Thread/Handler.post/Thread.sleep).
4. Кнопка **«Родительский режим»** — `callbacks.onBlockerParentMode()`.

Колбэк `onBlockerOpenApp` открывает `MainActivity` с
`EXTRA_START_QUIZ` (`NEW_TASK | SINGLE_TOP | CLEAR_TOP`), поэтому после
закрытия панели приложение сразу переходит к решению примера.

Решение примера происходит уже в открытой `MainActivity`.

### 11.4 Право на оверлей

- `canDrawOverlays(ctx)` = `SDK_INT < 23 || Settings.canDrawOverlays(ctx)`.
- `requestOverlayPermission()` — открывает системный экран выдачи права.

---

## 12. Сетевой слой (Server)

- Чистый `HttpURLConnection` (без внешних HTTP-библиотек), JSON — `org.json`.
- `BASE_URL = "http://xn--e1afhclgq.xn--p1ai:4499"` (punycode домена `силенок.рф` —
  `HttpURLConnection` не умеет сам преобразовывать юникод-домены).
- `post()`/`get()` c таймаутами 5 с, HTTP-код >= 400 → исключение с `detail`.
- `usesCleartextTraffic="true"` в манифесте — разрешён http:// (иначе Android 9+
  блокирует cleartext).

---

## 13. Хранилище (SharedPreferences)

| Prefs-файл | Ключи | Кто-пишет |
|---|---|---|
| `access_state` | `unlock_until_ms` | MainActivity (AccessState) |
| `parent_guard` | `salt`, `hash` | ParentGuard |
| `offline_cache` | `questions_cache`, `shown_question_ids`, `pending_answers`, `last_sync_ms`, `local_unlock_until` | MainActivity / QuestionStore |
| (default prefs Activity) | `android_id` | Storage |

---

## 14. Манифест и права (AndroidManifest.xml)

| Разрешение | Зачем |
|---|---|
| `INTERNET` | HTTP-запросы к серверу |
| `SYSTEM_ALERT_WINDOW` | полноэкранная панель поверх всех окон (Android 6+) |
| `FOREGROUND_SERVICE` | фоновый сервис (Android 7+) |
| `FOREGROUND_SERVICE_SPECIAL_USE` | тип foreground-сервиса (Android 14/API 34) |
| `POST_NOTIFICATIONS` | уведомления статус-бара |
| `RECEIVE_BOOT_COMPLETED` | автозапуск после перезагрузки |
| `BIND_DEVICE_ADMIN` | администратор устройства (на AdminReceiver) |

Объявленные компоненты:

| Компонент | exported | Роль |
|---|---|---|
| `MainActivity` | true (LAUNCHER) | главный экран |
| `MonitorService` | false (specialUse) | фоновый мониторинг; `screen_time_parental_monitor` |
| `CountdownWidgetProvider` | true | виджет |
| `BootReceiver` | false | BOOT_COMPLETED → старт MonitorService |
| `AdminReceiver` | true | Device Admin (BIND_DEVICE_ADMIN) |

---

## 15. Ключевые сценарии «от и до»

### 15.1 Нормальный день

1. Ребёнок открывает тренажёр → `onCreate` → сервер → сервер отдаёт
   `unlocked_until = +30 мин` → экран «🎉 Доступ разрешён!» с таймером.
2. Кнопка «Пользоваться телефоном» → `finish()` → рабочий стол.
3. `MonitorService` крутится (foreground, START_STICKY): `checkOnce` раз в ≤45 с.
4. Время истекло → сервис видит `until` в прошлом → `overlay.show("")` →
   экран блокировки. Виджет на рабочем столе показывает «🔒 Телефон заблокирован».
5. Ребёнок жмёт «Решить задачи» → оверлей скрывается → `MainActivity` открывается
   с `EXTRA_START_QUIZ` → после инициализации сразу открывается пример
   (без промежуточного экрана «Телефон заблокирован»).
6. Верный ответ → `+N минут` → `unlockUntil`/`AccessState` обновлены →
   оверлей больше не показывается; тикер/виджет показывают новое «m:ss».
7. Выход из приложения → снова работает фон.

### 15.2 Свернули приложение, время вышло

- `onPause` → `isActivityVisible=false`, панель Activity скрыта.
- `MonitorService.checkOnce` → панель сервиса поверх всего (та же `BlockerOverlay`).
- Back не закрывает оверлей (окно `NOT_FOCUSABLE` полноэкранное);
  единственные действия — кнопки на панели.

### 15.3 Перезагрузка устройства

- `BootReceiver` → `MonitorService.start` → `checkOnce` сразу (без 45 с):
  если `unlockUntil` истёк и есть кэш вопросов — оверлей мгновенно.

### 15.4 Нет сети, время вышло, кэша нет

- `QuestionStore.hasQuestions() == false` → оверлей не показываем:
  `ReminderNotifier` (статус-бар «Пора пройти тест»).

### 15.5 Родитель снимает защиту

- Пароль → панель родителя → «Снять защиту…» → подтверждение →
  остановка сервиса → сброс состояния → отключение Device Admin →
  удаление пароля → приложение можно удалить.

---

## 16. Отладка (adb / logcat)

| Что смотреть | Тег/ключ |
|---|---|
| Почему виджет не грузится | `CountdownWidget` (`InflateException`, `NotFoundException`) |
| Падения Activity | `AndroidRuntime`, `FATAL EXCEPTION` |
| Запуск сервиса | `MonitorService` (startForeground), «Тренажёр активен» |
| Сеть | `SecurityException` (нет INTERNET/cleartext) |

Полезные команды:

```bash
adb logcat -s CountdownWidget MonitorService AndroidRuntime
adb shell dumpsys window | grep NOT_FOCUSABLE   # окно оверлея
adb install -r build/outputs/apk/debug/pocom5-hello-world-debug.apk
```