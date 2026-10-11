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
 * Размер 2×1. Показывает ТОЛЬКО таймер:
 *   - идёт отсчёт  → оранжевый, «M:SS»
 *   - время вышло  → красный, «00:00»
 *   - доступа нет  → серый, «--:--»
 *
 * Клик по виджету открывает MainActivity.
 *
 * Обновляется:
 *  - раз в секунду тиком MonitorService (widgetTickTask);
 *  - немедленно при изменении unlock_until_ms (prefsListener);
 *  - при системных вызовах onEnabled/onUpdate.
 */
public class CountdownWidgetProvider extends AppWidgetProvider {

    private static final int COLOR_ACCENT = Color.rgb(255, 159, 67);   // оранжевый
    private static final int COLOR_RED    = Color.rgb(230, 80, 80);    // блокировка
    private static final int COLOR_SUB    = Color.rgb(170, 175, 190);  // серый

    private static final String LOG_TAG = "CountdownWidget";

    /** Имя компонента-провайдера для AppWidgetManager. */
    private static ComponentName providerName(Context ctx) {
        return new ComponentName(ctx.getPackageName(), CountdownWidgetProvider.class.getName());
    }

    @Override
    public void onEnabled(Context context) {
        try {
            Log.i(LOG_TAG, "onEnabled: перерисовываем виджет");
            updateAll(context);
        } catch (Exception e) {
            Log.e(LOG_TAG, "onEnabled failed", e);
        }
    }

    @Override
    public void onDisabled(Context context) {
        try {
            Log.i(LOG_TAG, "onDisabled: экземпляров виджета не осталось");
        } catch (Exception e) { }
    }

    @Override
    public void onUpdate(Context context, AppWidgetManager manager, int[] widgetIds) {
        try {
            Log.i(LOG_TAG, "onUpdate: перерисовываем виджет");
            updateAll(context);
        } catch (Exception e) {
            Log.e(LOG_TAG, "onUpdate failed", e);
        }
    }

    /** Перерисовать все экземпляры виджета. */
    public static void updateAll(Context context) {
        try {
            AppWidgetManager manager = context.getSystemService(AppWidgetManager.class);
            if (manager == null) return;

            int[] ids = manager.getAppWidgetIds(providerName(context));
            if (ids == null || ids.length == 0) return;

            long until = AccessState.getUnlockUntil(context);
            long left  = until - System.currentTimeMillis();
            RemoteViews rv = buildViews(context, left, until);

            for (int id : ids) {
                try {
                    manager.updateAppWidget(id, rv);
                } catch (Exception e) {
                    Log.e(LOG_TAG, "updateAppWidget(" + id + ") failed", e);
                }
            }
        } catch (Exception e) {
            Log.e(LOG_TAG, "updateAll failed", e);
        }
    }

    /** Собрать RemoteViews. Виджет 2×1: показываем только таймер. */
    private static RemoteViews buildViews(Context context, long left, long until) {
        RemoteViews rv = new RemoteViews(context.getPackageName(), R.layout.countdown_widget);
        try {
            if (until > 0 && left > 0) {
                rv.setTextViewText(R.id.widget_time, formatLeft(left));
                rv.setTextColor(R.id.widget_time, COLOR_ACCENT);
            } else if (until > 0) {
                rv.setTextViewText(R.id.widget_time, "00:00");
                rv.setTextColor(R.id.widget_time, COLOR_RED);
            } else {
                rv.setTextViewText(R.id.widget_time, "--:--");
                rv.setTextColor(R.id.widget_time, COLOR_SUB);
            }
        } catch (Exception e) {
            Log.e(LOG_TAG, "buildViews text/color failed", e);
            return rv;
        }

        // Клик по виджету открывает MainActivity.
        try {
            Intent open = new Intent(context, MainActivity.class);
            open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_CLEAR_TOP
                    | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
            PendingIntent pi = PendingIntent.getActivity(context, 0, open, flags);
            rv.setOnClickPendingIntent(R.id.widget_root, pi);
        } catch (Exception e) {
            Log.e(LOG_TAG, "PendingIntent setup failed", e);
        }
        return rv;
    }

    /** «M:SS» по оставшимся миллисекундам. */
    public static String formatLeft(long leftMs) {
        if (leftMs < 0) leftMs = 0;
        long m = leftMs / 60000;
        long s = (leftMs % 60000) / 1000;
        return String.format("%d:%02d", m, s);
    }
}