package com.example.pocom5;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.os.Build;
import android.util.Log;
import android.widget.RemoteViews;

/**
 * Home-screen виджет «обратный отсчёт до блокировки».
 *
 * Просто «дисплей»: читает unlockUntil из AccessState (SharedPreferences
 * "access_state", ключ unlock_until_ms) и показывает, сколько осталось
 * до блокировки телефона. Ничего не хранит, таймеров в SharedPreferences
 * не заводит — источник правды один (AccessState), а мы только читаем.
 *
 * Обновляется:
 *  - раз в секунду тиком MonitorService (widgetTickTask) — виджет должен
 *    «тикать», даже когда никакого окна доступа нет;
 *  - немедленно при изменении unlock_until_ms (тот же prefsListener, что
 *    перепланирует оверлей) — продление/сброс времени видно сразу;
 *  - при системных вызовах onEnabled/onUpdate (добавление на рабочий стол,
 *    APPWIDGET_UPDATE, восстановление хоста) — чтобы лаунчер получил валидные
 *    RemoteViews ДО запуска MonitorService (важно на MEmu/Android 7-9).
 *
 * AppWidgetProvider сам по себе не умеет часто обновляться (updatePeriodMillis
 * = 0), поэтому тик живёт в foreground-сервисе, а не здесь.
 */
public class CountdownWidgetProvider extends AppWidgetProvider {

    // Стабильные ресурсные id, которые AGP назначает элементам layout
    // (см. build/intermediates/stable_resource_ids_file/.../stableIds.txt).
    // Они детерминированы от имён, поэтому совпадают с @+id в countdown_widget.xml.
    private static final int LAYOUT_ID = 0x7f030000;    // layout/countdown_widget
    private static final int VIEW_ROOT = 0x7f020000;    // id/widget_root
    private static final int VIEW_TITLE = 0x7f020003;   // id/widget_title
    private static final int VIEW_TIME = 0x7f020002;    // id/widget_time
    private static final int VIEW_STATUS = 0x7f020001;  // id/widget_status

    // Цвета из MainActivity (там же, что и на экране тренажёра).
    private static final int COLOR_ACCENT = Color.rgb(255, 159, 67);   // оранжевый
    private static final int COLOR_RED = Color.rgb(230, 80, 80);       // блокировка
    private static final int COLOR_SUB = Color.rgb(170, 175, 190);     // серый/приглушённый

    // Тег для android.util.Log: в adb logcat ищем по "CountdownWidget",
    // чтобы понять, почему виджет не загружается на MEmu/старых Android.
    private static final String LOG_TAG = "CountdownWidget";

    /** Имя компонента-провайдера для AppWidgetManager. */
    private static ComponentName providerName() {
        return new ComponentName("com.example.pocom5", "CountdownWidgetProvider");
    }

    /**
     * Системный вызов при добавлении виджета на рабочий стол.
     * Сразу рисуем актуальное состояние: не ждём тик MonitorService —
     * сервис может ещё не запуститься (особенно на MEmu), а лаунчеру нужен
     * валидный initialLayout, иначе он покажет «Не удалось загрузить».
     */
    @Override
    public void onEnabled(Context context) {
        // Лаунчеру нужен валидный RemoteViews сразу (FR-WDG-01.3.9), иначе
        // он покажет «Не удалось загрузить». Всё обёрнуто в try/catch внутри
        // updateAll — провал логируется и не роняет лаунчер (FR-WDG-01.3.10).
        try {
            Log.i(LOG_TAG, "onEnabled: перерисовываем виджет");
            updateAll(context);
        } catch (Exception e) {
            Log.e(LOG_TAG, "onEnabled failed", e);
        }
    }

    /**
     * Системный вызов при удалении последнего экземпляра виджета.
     * Ничего делать не нужно — просто логируем для диагностики.
     */
    @Override
    public void onDisabled(Context context) {
        try {
            Log.i(LOG_TAG, "onDisabled: экземпляров виджета не осталось");
        } catch (Exception e) {
            // Логирование не должно падать.
        }
    }

    /**
     * Системный вызов при обновлении (APPWIDGET_UPDATE) и при пересоздании
     * хоста (после ребута/перезапуска лаунчера). Дублируем перерисовку —
     * это безопасно и покрывает случай, когда MonitorService ещё не стартовал.
     */
    @Override
    public void onUpdate(Context context, AppWidgetManager manager, int[] widgetIds) {
        // Сразу вызываем updateAll один раз (FR-WDG-01.3.9): лаунчер должен
        // получить валидные RemoteViews немедленно. updateAll сам отсекает
        // пустой/нулевой массив id (FR-WDG-01.3.8) и логирует исключения.
        try {
            Log.i(LOG_TAG, "onUpdate: перерисовываем виджет");
            updateAll(context);
        } catch (Exception e) {
            Log.e(LOG_TAG, "onUpdate failed", e);
        }
    }

    /**
     * Перерисовать все экземпляры виджета на рабочих столах.
     * Вызывается из тика MonitorService и из prefsListener при изменении
     * unlock_until_ms. Должен быть абсолютно безопасным: любое исключение
     * логируем в logcat и глотаем (виджет не должен ронять сервис).
     */
    public static void updateAll(Context context) {
        try {
            AppWidgetManager manager = context.getSystemService(AppWidgetManager.class);
            if (manager == null) return;

            // Массив id экземпляров виджета (по одному на рабочий стол).
            // Пусто = виджет не добавлен — тик просто ничего не делает.
            int[] ids = manager.getAppWidgetIds(providerName());
            if (ids == null || ids.length == 0) return;

            long until = AccessState.getUnlockUntil(context);
            long left = until - System.currentTimeMillis();
            RemoteViews rv = buildViews(context, left, until);

            for (int id : ids) {
                try {
                    manager.updateAppWidget(id, rv);
                } catch (Exception e) {
                    // Один «сломанный» экземпляр не должен ломать остальные.
                    Log.e(LOG_TAG, "updateAppWidget(" + id + ") failed", e);
                }
            }
        } catch (Exception e) {
            // Виджет не добавлен / нет прав / сервис умирает — пишем в logcat
            // и выходим. На MEmu именно тут видно InflateException /
            // Resources.NotFoundException / «View type not supported».
            Log.e(LOG_TAG, "updateAll failed", e);
        }
    }

    /** Собрать RemoteViews по текущему состоянию доступа. */
    private static RemoteViews buildViews(Context context, long left, long until) {
        RemoteViews rv = new RemoteViews("com.example.pocom5", LAYOUT_ID);
        try {
            if (until > 0 && left > 0) {
                // Доступ разрешён: крупный счётчик + подпись «Заблокируется…»
                rv.setTextViewText(VIEW_TITLE, "⏳ Доступ разрешён");
                rv.setTextViewText(VIEW_TIME, formatLeft(left));
                rv.setTextViewText(VIEW_STATUS, "Заблокируется через…");
                rv.setTextColor(VIEW_TIME, COLOR_ACCENT);
            } else if (until > 0) {
                // Время вышло, но окно не снято — телефон заблокирован.
                rv.setTextViewText(VIEW_TITLE, "🔒 Телефон заблокирован");
                rv.setTextViewText(VIEW_TIME, "00:00");
                rv.setTextViewText(VIEW_STATUS, "Реши пример, чтобы продолжить");
                rv.setTextColor(VIEW_TIME, COLOR_RED);
            } else {
                // unlockUntil == 0 — активного окна доступа нет.
                rv.setTextViewText(VIEW_TITLE, "Доступ не активен");
                rv.setTextViewText(VIEW_TIME, "--:--");
                rv.setTextViewText(VIEW_STATUS, "Тренажёр на связи");
                rv.setTextColor(VIEW_TIME, COLOR_SUB);
            }
        } catch (Exception e) {
            // Битый layout/тип view — лаунчер на MEmu покажет «Не удалось
            // загрузить». Логируем причину и возвращаем пустой RemoteViews:
            // он хотя бы инфлейтится.
            Log.e(LOG_TAG, "buildViews text/color failed", e);
            return rv;
        }
        // Клик по виджету открывает MainActivity (тренажёр). Ничего другого
        // не запускаем; Intent с FLAG_ACTIVITY_NEW_TASK | FLAG_ACTIVITY_CLEAR_TOP
        // (FR-WDG-01.3.12). PendingIntent — как в MonitorService/ReminderNotifier:
        // FLAG_UPDATE_CURRENT плюс FLAG_IMMUTABLE на Android 6+ (API 23),
        // на API < 23 FLAG_IMMUTABLE не применяется (FR-WDG-01.3.11).
        try {
            Intent open = new Intent(context, MainActivity.class);
            open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_CLEAR_TOP
                    | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
            PendingIntent pi = PendingIntent.getActivity(context, 0, open, flags);
            rv.setOnClickPendingIntent(VIEW_ROOT, pi);
        } catch (Exception e) {
            // Клик не настроился — виджет всё равно работает как дисплей.
            Log.e(LOG_TAG, "PendingIntent setup failed", e);
        }
        return rv;
    }

    /** «m:ss» по оставшимся миллисекундам (те же формулы, что в MainActivity). */
    public static String formatLeft(long leftMs) {
        long m = leftMs / 60000;
        long s = (leftMs % 60000) / 1000;
        return String.format("%d:%02d", m, s);
    }
}