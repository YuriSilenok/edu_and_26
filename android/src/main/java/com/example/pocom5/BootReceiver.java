package com.example.pocom5;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * Приёмник системного события BOOT_COMPLETED (завершение загрузки устройства).
 *
 * После перезагрузки телефона все Activity уничтожаются, а вместе с ними — таймер
 * и оверлей MainActivity. Чтобы блокировка «вернулась» после ребута, при загрузке
 * системы мы всегда запускаем MonitorService: он сам прочитает AccessState и,
 * если время доступа уже истекло, покажет блокировщик.
 *
 * Запускаем сервис даже если unlockUntil = 0: сервис в этом случае просто
 * работает «вхолостую» (оверлей не показывает), зато мы защищены от гонок,
 * когда ребёнок успевает открыть приложение раньше, чем запишется состояние.
 */
public class BootReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        try {
            MonitorService.start(context);
        } catch (Exception e) {
            // Не критично: при следующем запуске MainActivity сама запустит сервис.
        }
    }
}