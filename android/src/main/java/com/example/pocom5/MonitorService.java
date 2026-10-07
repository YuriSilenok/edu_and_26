package com.example.pocom5;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

/**
 * Foreground-сервис «монитор доступа к телефону».
 *
 * Задача — проверять, не истёк ли unlockUntil, и показывать оверлей-блокировщик
 * НЕЗАВИСИМО от того, открыта ли MainActivity:
 *  - приложение свернуто / закрыто / процесс убит системой / после перезагрузки —
 *    сервис продолжает работать и блокирует телефон, когда время вышло.
 *
 * Как это работает:
 *  - Запускается через startForeground() (см. MainActivity.start(...) и BootReceiver).
 *  - onStartCommand возвращает START_STICKY — Android перезапустит сервис, если
 *    его попытаются остановить без нашего согласия.
 *  - Внутри Handler(Looper.getMainLooper()) + периодическая задача
 *    (динамическое планирование: следующая проверка — не позднее
 *    CHECK_INTERVAL_MS или момента истечения unlockUntil, если он ближе):
 *      * если now >= unlockUntil (из AccessState) — показываем BlockerOverlay
 *        (если есть право «поверх окон» И в кэше/на сервере есть вопрос,
 *        иначе — уведомление в статус-баре через ReminderNotifier);
 *      * если now < unlockUntil — оверлей скрываем.
 *  - При изменении unlock_until_ms в SharedPreferences "access_state"
 *    (продление/сброс из MainActivity) проверка перепланируется немедленно,
 *    поэтому оверлей появляется в момент истечения, а не с задержкой 45с.
 *  - Ссылку на Activity не держит: только application context.
 *
 * Останавливается ОДНОМ месте: когда родитель в «Родительском режиме» нажимает
 * «Снять защиту» (перед ParentGuard.clear) — см. MainActivity.showParentalPanel().
 */
public class MonitorService extends Service {

    private static final String CHANNEL_ID = "monitor";

    // Имя prefs, куда AccessState пишет unlock_until_ms: слушаем изменения,
    // чтобы перепланировать проверку сразу при продлении/сбросе времени.
    private static final String PREFS_ACCESS = "access_state";
    private static final String KEY_UNLOCK_UNTIL = "unlock_until_ms";

    // Проверяем раз в 45 секунд: достаточно быстро, чтобы не пропустить
    // момент истечения, и не грузит систему. Если до истечения осталось
    // меньше — ставим проверку точно на момент истечения (см. scheduleNextCheck).
    private static final long CHECK_INTERVAL_MS = 45 * 1000;

    private Handler handler;
    private BlockerOverlay overlay;
    private Runnable checkTask;

    // Тик виджета «обратный отсчёт»: раз в секунду перерисовывает
    // CountdownWidgetProvider. Живёт, пока жив сервис, и не зависит от того,
    // истёк ли таймер доступа.
    private Runnable widgetTickTask;

    // Слушатель изменений unlock_until_ms: MainActivity пишет в AccessState
    // при продлении/сбросе, и нам нужно перепланировать проверку немедленно.
    private SharedPreferences.OnSharedPreferenceChangeListener prefsListener;

    /** Запустить сервис. Безопасно вызывать повторно: лишний раз не стартуем. */
    public static void start(Context context) {
        try {
            Intent svc = new Intent(context, MonitorService.class);
            if (Build.VERSION.SDK_INT >= 26) {
                // Android 8+: сервис, запущенный из фона, обязан быть
                // foreground (иначе system exception). startForegroundService
                // требует, чтобы сервис в течение 5с вызвал startForeground().
                context.startForegroundService(svc);
            } else {
                // Android 6/7: обычный запуск; startForeground() внутри
                // onStartCommand всё равно выполняется.
                context.startService(svc);
            }
        } catch (Exception e) {
            // Не критично: если сервис не запустился (например, на старых
            // Android или нет права), тренажёр продолжит работать как раньше.
        }
    }

    /** Остановить сервис (используется при «Снять защиту»). */
    public static void stop(Context context) {
        try {
            Intent svc = new Intent(context, MonitorService.class);
            context.stopService(svc);
        } catch (Exception e) {
            // Игнорируем
        }
    }

    /** Связывание не используем — сервис работает сам по себе. */
    @Override
    public android.os.IBinder onBind(Intent intent) {
        return null;
    }

    /** Возвращает START_STICKY: сервис должен переживать попытки остановки. */
    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        setup();
        // Foreground-сервис: постоянное уведомление в статус-баре.
        // Без startForeground() на Android 8+ сервис быстро убьют, и
        // оверлей-блокировщик перестанет работать при свёрнутом приложении.
        startForegroundWithNotification();
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        teardown();
    }
/**
     * Подготовка: создаём handler и запускаем периодическую проверку.
     * Повторные вызовы (Android может перезапускать onStartCommand, не убивая
     * сервис) НЕ создают второй overlay и второй слушатель prefs.
     */
    private void setup() {
        try {
            handler = new Handler(Looper.getMainLooper());
        } catch (Exception e) {
            // Крайне маловероятно: main-looper всегда есть.
            handler = null;
        }
        // Уже настроены ранее (повторный onStartCommand) — не дублируем ничего.
        if (checkTask != null) return;

        overlay = new BlockerOverlay(this, new BlockerOverlay.Callbacks() {
            @Override
            public void onBlockerOpenApp() {
                // Activity может быть не открыта (свёрнута/закрыта) — открываем
                // MainActivity через Intent (FLAG_ACTIVITY_NEW_TASK), где ребёнок
                // решит пример в обычном тренажёре. Сама панель скрывается,
                // когда MainActivity становится видимой (см. checkOnce).
                try {
                    Intent open = new Intent(MonitorService.this, MainActivity.class);
                    open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(open);
                } catch (Exception e) {
                    // Игнорируем
                }
            }

            @Override
            public void onBlockerParentMode() {
                // Activity может быть не открыта — открываем MainActivity
                // через Intent (FLAG_ACTIVITY_NEW_TASK), чтобы показать
                // диалог входа в родительский режим.
                try {
                    Intent open = new Intent(MonitorService.this, MainActivity.class);
                    open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(open);
                } catch (Exception e) {
                    // Игнорируем
                }
            }
        });

        // Периодическая проверка: перепланируем себя динамически —
        // следующий запуск не позже CHECK_INTERVAL_MS или момента истечения
        // unlockUntil, если он ближе (см. scheduleNextCheck).
        checkTask = new Runnable() {
            @Override
            public void run() {
                checkOnce();
                // Перезапускаем сами себя через тот же handler.
                scheduleNextCheck();
            }
        };

        // Тик виджета «обратный отсчёт»: раз в секунду перерисовываем
        // CountdownWidgetProvider.updateAll. Самоперепланирование через тот же
        // handler — никакой тяжёлой логики, только чтение AccessState и
        // updateAppWidget (который сам отсекает пустой список id).
        widgetTickTask = new Runnable() {
            @Override
            public void run() {
                CountdownWidgetProvider.updateAll(MonitorService.this);
                if (handler != null) {
                    try { handler.postDelayed(widgetTickTask, 1000); } catch (Exception e) { }
                }
            }
        };

        // Слушаем изменения unlock_until_ms: MainActivity продлевает/сбрасывает
        // время через AccessState.setUnlockUntil/clear — перепланируем проверку
        // немедленно, чтобы оверлей появлялся точно в момент истечения.
        // Заодно здесь же перерисовываем виджет: продление/сброс видно сразу,
        // без ожидания ближайшего секундного тика.
        try {
            prefsListener = new SharedPreferences.OnSharedPreferenceChangeListener() {
                @Override
                public void onSharedPreferenceChanged(SharedPreferences sp, String key) {
                    if (KEY_UNLOCK_UNTIL.equals(key)) {
                        // Ключевое время изменилось — обновляем расписание и
                        // сразу проверяем (вдруг время уже истекло/сброшено).
                        scheduleNextCheck();
                        // Виджет: показываем новое время незамедлительно.
                        CountdownWidgetProvider.updateAll(MonitorService.this);
                        try { handler.post(checkTask); } catch (Exception e) { }
                    }
                }
            };
            getSharedPreferences(PREFS_ACCESS, Context.MODE_PRIVATE)
                    .registerOnSharedPreferenceChangeListener(prefsListener);
        } catch (Exception e) {
            // Не критично: без слушателя работаем по обычному интервалу.
        }

        // Первый запуск — сразу (без 45с задержки), чтобы после ребута или
        // запуска приложения блокировка появлялась мгновенно.
        if (handler != null) {
            try { handler.post(checkTask); } catch (Exception e) { }
            // Первый тик виджета — тоже сразу (без секунды ожидания).
            try { handler.post(widgetTickTask); } catch (Exception e) { }
        }
    }

    /**
     * Планирование следующей проверки.
     *
     * Динамическая задержка: если unlockUntil ещё не истёк и до него меньше
     * CHECK_INTERVAL_MS — проверяем ровно в момент истечения (точность
     * планировщика Handler), а не ждём полные 45 секунд.
     * Если unlockUntil == 0 (нет активного окна) — обычный CHECK_INTERVAL_MS.
     */
    private void scheduleNextCheck() {
        if (handler == null) return;
        try {
            long until = AccessState.getUnlockUntil(this);
            long now = System.currentTimeMillis();
            long delay = (until > now) ? Math.min(until - now, CHECK_INTERVAL_MS)
                                       : CHECK_INTERVAL_MS;
            handler.postDelayed(checkTask, delay);
        } catch (Exception e) {
            // Сервис умирает — выходим тихо.
        }
    }

    /** Убрать все колбэки, снять слушатель prefs и скрыть оверлей. */
    private void teardown() {
        // Снимаем слушатель, чтобы не текло: сервис больше не работает.
        if (prefsListener != null) {
            try {
                getSharedPreferences(PREFS_ACCESS, Context.MODE_PRIVATE)
                        .unregisterOnSharedPreferenceChangeListener(prefsListener);
            } catch (Exception e) {
                // Игнорируем
            }
            prefsListener = null;
        }
        if (overlay != null) {
            try { overlay.hide(); } catch (Exception e) { }
        }
        if (handler != null) {
            try { handler.removeCallbacksAndMessages(null); } catch (Exception e) { }
        }
        handler = null;
        overlay = null;
        checkTask = null;
        // Тик виджета останавливается тем же removeCallbacksAndMessages;
        // обнуляем ссылку, чтобы повторный setup() не оживил старую задачу.
        widgetTickTask = null;
    }

    /** Создаёт постоянное уведомление foreground-сервиса. */
    private void startForegroundWithNotification() {
        try {
            String channelId = CHANNEL_ID;
            if (Build.VERSION.SDK_INT >= 26) {
                NotificationChannel ch = new NotificationChannel(
                        channelId, "Тренажёр активен", NotificationManager.IMPORTANCE_LOW);
                ch.setDescription("Фоновый мониторинг доступа к телефону");
                NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
                if (nm != null) nm.createNotificationChannel(ch);
            }
            Intent open = new Intent(this, MainActivity.class);
            open.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            PendingIntent pi = PendingIntent.getActivity(
                    this, 1, open,
                    Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
                                                : PendingIntent.FLAG_UPDATE_CURRENT);
            Notification.Builder b = Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(this, channelId)
                    : new Notification.Builder(this);
            b.setSmallIcon(android.R.drawable.ic_popup_reminder)
                    .setContentTitle("Тренажёр активен")
                    .setContentText("Защита от безлимитного телефона включена")
                    .setContentIntent(pi)
                    .setPriority(Notification.PRIORITY_LOW)
                    .setOngoing(true);
            startForeground(42, b.build());
        } catch (Exception e) {
            // Не критично: если уведомление не создалось, сервис всё равно живёт.
        }
    }

    /** Одна проверка состояния доступа. */
    private void checkOnce() {
        try {
            long until = AccessState.getUnlockUntil(this);
            long now = System.currentTimeMillis();
            // MainActivity открыта и сама показывает свой оверлей — не дублируем.
            if (MainActivity.isActivityVisible) {
                try { overlay.hide(); } catch (Exception e) { }
                return;
            }
            if (until > 0 && now >= until) {
                // Время вышло — блокируем телефон, но только если есть что
                // показать: без вопроса оверлей бесполезен, поэтому в этом
                // случае (пустой офлайн-кэш и нет сети) — лишь уведомление.
                if (!QuestionStore.hasQuestions(this)) {
                    // Нет вопросов — оверлей не показываем, только уведомление.
                    ReminderNotifier.show(this);
                    try { overlay.hide(); } catch (Exception e) { }
                    return;
                }
                if (BlockerOverlay.canDrawOverlays(this)) {
                    try {
                        // Панель-заглушка больше не показывает текст вопроса
                        // (FR-OVR-01.2.7): show(String) сохраняет сигнатуру, но
                        // переданный текст игнорируется. Правило «не показывать
                        // оверлей без вопросов» соблюдено выше (hasQuestions).
                        overlay.show("");
                    } catch (Exception e) {
                        // Оверлей не показался — напоминаем уведомлением.
                        ReminderNotifier.show(this);
                    }
                } else {
                    // Нет права «поверх окон» — хотя бы уведомление.
                    ReminderNotifier.show(this);
                }
            } else {
                // Время ещё есть (или unlockUntil пуст) — оверлей прячем,
                // чтобы он не висел после продления доступа.
                try { overlay.hide(); } catch (Exception e) { }
            }
        } catch (Exception e) {
            // Никогда не даём сервису упасть.
        }
    }
}