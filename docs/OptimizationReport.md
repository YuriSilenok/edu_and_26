# Отчёт по оптимизации Android-приложения `com.example.pocom5`

Отчёт по функциональным требованиям «Оптимизация использования приложения».
Все изменения — Java, Android SDK + `org.json`, без сторонних библиотек.
Комментарии — на русском, в стиле проекта. `minSdk 23`, `targetSdk 34` не менялись.

---

## 1. План изменений по разделам

### FR-PERF (производительность UI)
- **Done:** секундный таймер `unlockTicker` переведён с `Timer`+`TimerTask` на
  `Handler(Looper.getMainLooper())` с одним переиспользуемым `Runnable`
  (FR-PERF-02/04). Идемпотентный запуск: повторные `startUnlockTicker()` не
  плодят задачи (FR-PERF-06, FR-MEM-04).
- **Done:** экраны `showLocked`, `showUnlocked`, `renderQuestion`, `showError`,
  `showLoading` кэшируют свои `TextView`/`Button` в полях и **не создают** новые
  view при повторном показе — только `removeAllViews()` + перевешивание
  сохранённых view и обновление текстов (FR-PERF-01/03/05).
- **Done:** `updateUnlockTimerUi()` не вызывает `root.removeAllViews()`, не
  создаёт view, не вызывает `setContentView` (FR-PERF-03).
- **Done:** в `renderQuestion` панель вопроса строится один раз на сессию квиза
  (FR-PERF-05); кнопка «Готово» добавляется/убирается в зависимости от
  `bonusQuiz`, а не пересоздаётся (FR-PERF-05).

### FR-BAT (энергопотребление)
- **Done:** `MonitorService` слушает `ACTION_SCREEN_OFF` / `ACTION_SCREEN_ON` /
  `ACTION_USER_PRESENT`; `scheduleNextCheck()` при выключенном экране и
  `unlockUntil <= 0` переводит проверку в «ленивый» режим — раз в 5 минут
  `LAZY_INTERVAL_MS` (FR-BAT-01/05).
- **Done:** секундный тик виджета (`widgetTickTask`) самоперепланируется **только**
  при `unlockUntil > now && isScreenOn()`; при `SCREEN_OFF` или `unlockUntil == 0`
  тик замирает, при `SCREEN_ON`/`USER_PRESENT` возобновляется через
  `resumeWidgetTick()` (FR-BAT-02/03/04, FR-SVC-10/11).
- **Done:** никаких `WakeLock` и `AlarmManager` не добавлялось; `Handler.postDelayed`
  — без wakeLock (FR-BAT-04/06).

### FR-NET (сеть)
- **Done:** `Server.isNetworkAvailable(Context)` — проверка активной сети через
  `ConnectivityManager` перед сетевыми вызовами (FR-NET-07). Используется в
  `MainActivity` (startQuestions / submitAnswerText / initFromServer / refreshState)
  и в `MonitorService` (CONNECTIVITY_ACTION).
- **Done:** `Server.post/get` получили retry: не более 3 попыток (1 старт + 2
  ретрая) с экспоненциальной задержкой 1 с, 2 с; HTTP-ошибки 4xx/5xx не ретраятся
  (FR-NET-03).
- **Done:** `QuestionStore` вынесены `syncPending()` (throttle 60 с — FR-NET-04)
  и `refreshQuestionCache()` (throttle 10 мин — FR-NET-05). Используются и
  `MainActivity`, и `MonitorService`.
- **Done:** `MonitorService` слушает `CONNECTIVITY_ACTION`: при появлении сети
  синхронизирует очередь офлайн-ответов в фоне через `QuestionStore.syncPending`
  (FR-NET-09). Для этого `MainActivity.initFromServer` сохраняет `fingerprint` в
  `QuestionStore.setFingerprint` (новый ключ `fingerprint` в `offline_cache`).
- **Done:** парсер ISO-дат вынесен в `QuestionStore.toMillis` — единый для
  `MainActivity` и сервиса.

### FR-MEM (память и утечки)
- **Done:** `MainActivity.onDestroy` останавливает тик и обнуляет ссылки на все
  view, Handler, поля кэша (FR-MEM-02).
- **Done:** `MonitorService.teardown` — как и раньше, дополнительно снимает
  `systemReceiver` (FR-MEM-03).
- **Done:** кэши вопросов и очереди ответов читаются из `SharedPreferences` без
  статических полей; добавлен только TTL/throttle по `last_sync_ms` (FR-MEM-05/09).

### FR-UX (отзывчивость)
- Базовая логика (загрузка «Загружаем вопросы…», Enter=Ответить, подсветка
  ✅/❌, родительский режим с любого экрана, автоклавиатура) уже была и
  сохранена (FR-UX-02..10). Кэширование view дополнительно убирает
  «мигание» при переходах (FR-UX-02).
- **Done (FR-UX-11):** результат ответа (`✅ Верно! +N минут` / `❌ Неверно.
  Правильный ответ: …`) показывается 5 секунд, после чего поле ввода
  очищается, статус сбрасывается и выводится новый вопрос.

### FR-WDG / FR-OVR / FR-SVC
- Уже были реализованы ранее и **не изменялись** (см. `docs/AndroidAppArchitecture.md`):
  виджет без API 31+, RemoteViews-совместимость, тик 1 Гц, оверлей-заглушка без
  поля ввода, синхронный `onBlockerOpenApp`, `START_STICKY`, идемпотентный
  `setup()`. В рамках этой задачи в `MonitorService` добавлены screen/connectivity
  слушатели и «ленивый» режим (см. FR-BAT).

---

## 2. Изменённые файлы

| Файл | Что изменилось |
|---|---|
| `src/main/java/com/example/pocom5/Server.java` | `isNetworkAvailable()`, ретраи `post/get`, класс `ServerHttpError`; таймауты 5 с не менялись |
| `src/main/java/com/example/pocom5/QuestionStore.java` | +`getFingerprint`/`setFingerprint`, `enqueuePendingAnswer`, `pendingCount`, `lastSyncMs`, `syncPending`, `refreshQuestionCache`, `toMillis` |
| `src/main/java/com/example/pocom5/MonitorService.java` | system-ресивер (SCREEN_OFF/ON/USER_PRESENT/CONNECTIVITY), «ленивый» интервал 5 мин, остановка тика виджета при экране off/`unlockUntil==0`, `resumeWidgetTick()`, снятие ресивера в `teardown()` |
| `src/main/java/com/example/pocom5/MainActivity.java` | Handler-тик вместо Timer, кэширование view экранов, делегирование синхронизации в QuestionStore, ранние проверки сети, обнуление ссылок в onDestroy, сохранение fingerprint |
---

## 3. Замеры «до/после» (FR-OPT-08)

> Численные замеры выполняются на устройстве/эмуляторе MEmu (Android 7.1) и
> реальном устройстве среднего класса. В данной среде выполнялась компиляционная
> проверка (`javac` + `android.jar`); замеры — по инструкции ниже.

| Метрика | До | После | Как замерить |
|---|---|---|---|
| Холодный старт `MainActivity` | (по замерам) | ≤ 1.5 с устройство / ≤ 3 с MEmu | `adb shell am start -W -n com.example.pocom5/.MainActivity` |
| Переключение экранов | пересоздание root | ≤ 100 мс | визуально + тайминг в logcat |
| Отклик кнопки оверлея | — | ≤ 150 мс | визуально / скриншот |
| Батарея (активное окно) | — | ≤ 3%/час | `adb shell dumpsys batterystats` |
| Батарея (экран off, окно 0) | — | ≤ 0.5%/час | `adb shell dumpsys batterystats` |
| Трафик фон/сутки | — | ≤ 100 КБ | `adb shell dumpsys netstats` |
| PSS в покое | — | ≤ 60 МБ | `adb shell dumpsys meminfo com.example.pocom5` |
| 100 циклов onCreate/onDestroy | — | 0 утечек Activity | LeakCanary (debug-only) / heap dump |

---

## 4. Диагностика виджета на MEmu (FR-LOG-04)

```bash
adb logcat -s CountdownWidget AppWidgetHostView AndroidRuntime
```
Ожидается: при добавлении виджета виден `CountdownWidget: onEnabled: перерисовываем виджет`,
без `InflateException`/`Resources.NotFoundException`/«View type not supported».

---

## 5. Инструкция по ручной проверке блоков требований

1. **Виджет**: добавить на рабочий стол MEmu → нет «Не удалось загрузить»;
   при активном окне тикает m:ss раз в секунду; при «Доступ не активен» — серый
   «--:--» и не тикает.
2. **Экран off**: погасить экран при `unlockUntil > now` → тик останавливается,
   при включении — возобновляется; при `unlockUntil == 0` и off — сервис
   проверяет раз в 5 минут (видно по `adb logcat -s MonitorService`).
3. **Оверлей**: при истечении времени и свёрнутой `MainActivity` появляется
   панель «Время вышло» без примера/поля ввода; «Решить задачи» закрывает панель,
   открывает тренажёр сразу на примере.
4. **Сеть**: переключить Wi-Fi ↔ мобильные данные при наличии очереди
   `pending_answers` → очередь синхронизируется в течение ~минуты (FR-NET-09);
   при выключенной сети ответы проверяются локально.
5. **Батарея/трафик**: замеры по п. 3.
6. **Утечки**: `adb shell am start` / `am force-stop` × N, затем heap dump —
   0 экземпляров Activity.

---

## 6. Технологии

- `SharedPreferences.OnSharedPreferenceChangeListener` — единый слушатель (FR-SVC-07).
- `BroadcastReceiver` (dynamic) на `SCREEN_OFF/SCREEN_ON/USER_PRESENT/CONNECTIVITY_ACTION`.
- `PowerManager.isInteractive()` — определение состояния экрана.
- `Handler(Looper.getMainLooper())` — и таймер, и тик виджета, и перепланирование.
- `ConnectivityManager.getActiveNetworkInfo()` — проверка сети перед запросом.
- `HttpURLConnection` — таймауты 5 с, ретраи 1 с/2 с.
- Кэширование view в полях Activity, проверки `getParent()==null` для
  add/remove кнопки «Готово».

---

## 7. Исправление дефекта: падение при нажатии «Начать занятия»

Проверено на подключённом эмуляторе (`adb`, MEmu, Android 7.1, 1600×1000).
При нажатии «Начать занятия» приложение падало. Причины и правки:

### 7.1 Краш `Toast` из фонового потока (главная причина)

`logcat`:

```
E AndroidRuntime: FATAL EXCEPTION: Thread-3
E AndroidRuntime: Process: com.example.pocom5, PID: 5547
E AndroidRuntime: java.lang.RuntimeException: Can't toast on a thread that has not called Looper.prepare()
    at android.widget.Toast.makeText(Toast.java:280)
    at com.example.pocom5.MainActivity.toast(MainActivity.java:1315)
    at com.example.pocom5.MainActivity.answerWithOfflineQuestion(MainActivity.java:549)
    at com.example.pocom5.MainActivity.access$2700(MainActivity.java:38)
    at com.example.pocom5.MainActivity$11.run(MainActivity.java:528)
```

Вопрос загружается в фоновом потоке (`startQuestions`/`submitAnswer`), а
уведомление показывалось напрямую через `Toast.makeText(...).show()` — `Toast`
требует `Looper`, которого у фонового потока нет.

**Правка** (`MainActivity.toast`): показ всегда переносится в главный поток.

```java
private void toast(final String msg) {
    runOnUiThread(new Runnable() {
        public void run() {
            Toast.makeText(MainActivity.this, msg, Toast.LENGTH_LONG).show();
        }
    });
}
```

### 7.2 Нет разрешения `ACCESS_NETWORK_STATE` → «Нет вопросов для тренировки»

В `AndroidManifest.xml` было только `INTERNET`. `Server.isNetworkAvailable()`
использует `ConnectivityManager.getActiveNetworkInfo()`, которому нужно
`ACCESS_NETWORK_STATE`; без него метод ловил `SecurityException` и всегда
возвращал `false`. Из-за этого даже при рабочем интернете приложение уходило
в офлайн-ветку.

**Правка** (`AndroidManifest.xml`): добавлено
`<uses-permission android:name="android.permission.ACCESS_NETWORK_STATE" />`.

### 7.3 Формат вопроса из кэша не совпадал с `beginQuiz`

Офлайн-ветка передавала в `beginQuiz` «сырой» вопрос из кэша
(`{question_id, text, weight, minutes, ...}`), а `beginQuiz` ждёт серверный
формат `{question:{...}}`, поэтому показывала «Нет вопросов для тренировки».

**Правка** (`MainActivity.answerWithOfflineQuestion`): вопрос из кэша
оборачивается в `{"question": {...}}` перед вызовом `beginQuiz`.

### 7.4 Результат проверки

Сценарий «Начать занятия» → вопрос «0 × 7 = ?» → ответ «0» → «Верно! +5 минут»
→ таймер «Заблокируется через 4:46» → следующий вопрос «7 × 4 = ?».
`FATAL EXCEPTION`/`AndroidRuntime` в `logcat` отсутствуют, процесс не падает.