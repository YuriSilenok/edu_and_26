package com.example.pocom5;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;

/**
 * Foreground-сервис «монитор доступа к телефону».
 *
 * Задача — проверять, не истёк ли unlockUntil, и показывать оверлей-блокировщик
 * НЕЗАВИСИМО от того, открыта ли MainActivity:
 *  - приложение свернуто / закрыто / процесс убит системой / после перезагрузки —
 *    сервис продолжает работать и блокирует телефон, когда время вышло.
 *
 * «Окно тишины» (MainActivity.quietUntil) — общий статический флаг, который
 * ставится, когда пользователь нажал на оверлее «Решать задачи» или
 * «Родительский режим». Пока это окно активно, checkOnce() не показывает
 * оверлей, чтобы он не возвращался поверх запускающейся Activity.
 *
 * Синхронизация весов с сервером здесь БОЛЬШЕ НЕ ВЫПОЛНЯЕТСЯ: отправка
 * происходит сразу после каждого ответа ученика (см. MainActivity.answerOffline
 * → QuestionStore.pushAnswersInBackground). Единственное, что делает сервис
 * в части сети, — при появлении соединения повторяет отправку накопленных
 * несинхронизированных ответов.
 */
public class MonitorService extends Service {

    private static final String CHANNEL_ID = "monitor";

    private static final String PREFS_ACCESS = "access_state";
    private static final String KEY_UNLOCK_UNTIL = "unlock_until_ms";

    private static final long CHECK_INTERVAL_MS = 45 * 1000;
    private static final long LAZY_INTERVAL_MS = 5 * 60 * 1000;

    private Handler handler;
    private BlockerOverlay overlay;
    private Runnable checkTask;
    private Runnable widgetTickTask;
    private SharedPreferences.OnSharedPreferenceChangeListener prefsListener;
    private BroadcastReceiver systemReceiver;

    public static void start(Context context) {
        try {
            Intent svc = new Intent(context, MonitorService.class);
            if (Build.VERSION.SDK_INT >= 26) {
                context.startForegroundService(svc);
            } else {
                context.startService(svc);
            }
        } catch (Exception e) { }
    }

    public static void stop(Context context) {
        try {
            Intent svc = new Intent(context, MonitorService.class);
            context.stopService(svc);
        } catch (Exception e) { }
    }

    @Override
    public android.os.IBinder onBind(Intent intent) { return null; }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        setup();
        startForegroundWithNotification();
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        teardown();
    }

    private void setup() {
        try {
            handler = new Handler(Looper.getMainLooper());
        } catch (Exception e) {
            handler = null;
        }
        if (checkTask != null) return;

        overlay = new BlockerOverlay(this, new BlockerOverlay.Callbacks() {
            @Override
            public void onBlockerOpenApp() {
                try {
                    // «Окно тишины» — чтобы оверлей не вернулся, пока
                    // MainActivity открывается и запускает квиз.
                    MainActivity.quietUntil = System.currentTimeMillis() + 5000;
                    Intent open = new Intent(MonitorService.this, MainActivity.class);
                    open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                            | Intent.FLAG_ACTIVITY_SINGLE_TOP
                            | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                    open.putExtra(MainActivity.EXTRA_START_QUIZ, true);
                    startActivity(open);
                } catch (Exception e) { }
            }

            @Override
            public void onBlockerParentMode() {
                // Кнопки «Родительский режим» на панели больше нет, этот
                // callback не вызывается. Оставлен для совместимости интерфейса.
                try {
                    MainActivity.quietUntil = System.currentTimeMillis() + 5000;
                    Intent open = new Intent(MonitorService.this, MainActivity.class);
                    open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(open);
                } catch (Exception e) { }
            }
        });

        checkTask = new Runnable() {
            @Override
            public void run() {
                checkOnce();
                scheduleNextCheck();
            }
        };

        // Тик виджета: раз в секунду, пока экран включён.
        widgetTickTask = new Runnable() {
            @Override
            public void run() {
                if (!isScreenOn()) return;

                CountdownWidgetProvider.updateAll(MonitorService.this);

                if (handler != null) {
                    try { handler.postDelayed(widgetTickTask, 1000); } catch (Exception e) { }
                }
            }
        };

        try {
            prefsListener = new SharedPreferences.OnSharedPreferenceChangeListener() {
                @Override
                public void onSharedPreferenceChanged(SharedPreferences sp, String key) {
                    if (KEY_UNLOCK_UNTIL.equals(key)) {
                        scheduleNextCheck();
                        CountdownWidgetProvider.updateAll(MonitorService.this);
                        try { handler.post(checkTask); } catch (Exception e) { }
                        resumeWidgetTick();
                    }
                }
            };
            getSharedPreferences(PREFS_ACCESS, Context.MODE_PRIVATE)
                    .registerOnSharedPreferenceChangeListener(prefsListener);
        } catch (Exception e) { }

        try {
            systemReceiver = new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    String action = intent == null ? "" : intent.getAction();
                    if (Intent.ACTION_SCREEN_OFF.equals(action)) {
                        if (handler != null) { try { handler.removeCallbacks(checkTask); } catch (Exception e) { } }
                        scheduleNextCheck();
                    } else if (Intent.ACTION_SCREEN_ON.equals(action)
                            || Intent.ACTION_USER_PRESENT.equals(action)) {
                        checkOnce();
                        scheduleNextCheck();
                        resumeWidgetTick();
                    } else if (ConnectivityManager.CONNECTIVITY_ACTION.equals(action)) {
                        // Сеть появилась — есть шанс, что накопились
                        // несинхронизированные ответы. Пробуем отправить ещё раз
                        // в фоне (не блокирует сервис).
                        try {
                            String fp = QuestionStore.getFingerprint(MonitorService.this);
                            if (fp != null && fp.length() > 0) {
                                QuestionStore.pushAnswersInBackground(MonitorService.this, fp);
                            }
                        } catch (Exception ignored) { }
                    }
                }
            };
            IntentFilter filter = new IntentFilter();
            filter.addAction(Intent.ACTION_SCREEN_OFF);
            filter.addAction(Intent.ACTION_SCREEN_ON);
            filter.addAction(Intent.ACTION_USER_PRESENT);
            filter.addAction(ConnectivityManager.CONNECTIVITY_ACTION);
            registerReceiver(systemReceiver, filter);
        } catch (Exception e) { }

        if (handler != null) {
            try { handler.post(checkTask); } catch (Exception e) { }
            try { handler.post(widgetTickTask); } catch (Exception e) { }
        }
    }

    private void scheduleNextCheck() {
        if (handler == null) return;
        try {
            long until = AccessState.getUnlockUntil(this);
            long now = System.currentTimeMillis();
            long delay;
            if (!isScreenOn() && until <= 0) {
                delay = LAZY_INTERVAL_MS;
            } else if (until > now) {
                delay = Math.min(until - now, CHECK_INTERVAL_MS);
            } else {
                delay = CHECK_INTERVAL_MS;
            }
            handler.postDelayed(checkTask, delay);
        } catch (Exception e) { }
    }

    private boolean isScreenOn() {
        try {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            return pm != null && pm.isInteractive();
        } catch (Exception e) {
            return true;
        }
    }

    /** Возобновить секундный тик виджета, если экран включён. */
    private void resumeWidgetTick() {
        if (handler == null || widgetTickTask == null) return;
        try {
            if (isScreenOn()) {
                handler.removeCallbacks(widgetTickTask);
                handler.post(widgetTickTask);
            }
        } catch (Exception e) { }
    }

    private void teardown() {
        if (prefsListener != null) {
            try {
                getSharedPreferences(PREFS_ACCESS, Context.MODE_PRIVATE)
                        .unregisterOnSharedPreferenceChangeListener(prefsListener);
            } catch (Exception e) { }
            prefsListener = null;
        }
        if (systemReceiver != null) {
            try { unregisterReceiver(systemReceiver); } catch (Exception e) { }
            systemReceiver = null;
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
        widgetTickTask = null;
    }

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
        } catch (Exception e) { }
    }

    /** Одна проверка состояния доступа. */
    private void checkOnce() {
        try {
            // «Окно тишины»: пользователь только что нажал на оверлее
            // «Решать задачи» — не показываем оверлей, пока MainActivity
            // открывается.
            if (System.currentTimeMillis() < MainActivity.quietUntil) {
                try { overlay.hide(); } catch (Exception e) { }
                return;
            }

            // MainActivity открыта и сама управляет показом оверлея.
            if (MainActivity.isActivityVisible) {
                try { overlay.hide(); } catch (Exception e) { }
                return;
            }

            // Принудительно перерисовываем виджет: гарантирует, что «00:00»
            // появится сразу после истечения таймера, даже если секундный
            // тик в этот момент спал (экран был выключен).
            try { CountdownWidgetProvider.updateAll(this); } catch (Exception e) { }

            long until = AccessState.getUnlockUntil(this);
            long now = System.currentTimeMillis();

            if (until > 0 && now >= until) {
                if (!QuestionStore.hasQuestions(this)) {
                    ReminderNotifier.show(this);
                    try { overlay.hide(); } catch (Exception e) { }
                    return;
                }
                if (BlockerOverlay.canDrawOverlays(this)) {
                    try {
                        overlay.show("");
                    } catch (Exception e) {
                        ReminderNotifier.show(this);
                    }
                } else {
                    ReminderNotifier.show(this);
                }
            } else {
                try { overlay.hide(); } catch (Exception e) { }
            }
        } catch (Exception e) { }
    }
}