package com.example.pocom5;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

/**
 * Показ системного уведомления в статус-баре «Пора пройти тест».
 *
 * Раньше это была приватная функция MainActivity.showReminderNotification().
 * Она вынесена сюда, потому что напоминание нужно показывать и из
 * MonitorService (когда приложение свёрнуто/закрыто, а право «поверх окон»
 * не выдано или недоступно). Работает с любым Context (Activity или Service).
 */
public class ReminderNotifier {

    /**
     * Показать уведомление. Если уведомления недоступны (право не выдано) —
     * молча ничего не делаем, сервис продолжает работать.
     */
    public static void show(Context context) {
        try {
            NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            String channelId = "trainer_reminders";
            if (Build.VERSION.SDK_INT >= 26) {
                NotificationChannel ch = new NotificationChannel(
                        channelId, "Напоминания о тесте", NotificationManager.IMPORTANCE_HIGH);
                nm.createNotificationChannel(ch);
            }
            Intent intent = new Intent(context, MainActivity.class);
            intent.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            PendingIntent pi = PendingIntent.getActivity(
                    context, 0, intent,
                    Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
                                                : PendingIntent.FLAG_UPDATE_CURRENT);
            Notification.Builder b = Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(context, channelId)
                    : new Notification.Builder(context);
            b.setSmallIcon(android.R.drawable.ic_popup_reminder)
                    .setContentTitle("Пора пройти тест")
                    .setContentText("Разрешённое время использования телефона закончилось. Реши примеры!")
                    .setContentIntent(pi)
                    .setAutoCancel(true)
                    .setPriority(Notification.PRIORITY_HIGH);
            nm.notify(1001, b.build());
        } catch (Exception e) {
            // Игнорируем: если уведомления не работают, ничего страшного
        }
    }
}