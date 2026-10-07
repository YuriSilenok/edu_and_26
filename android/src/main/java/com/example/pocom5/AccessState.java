package com.example.pocom5;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * Хранилище состояния доступа к телефону (unlocked_until).
 *
 * Раньше unlockUntil жил только в памяти MainActivity и умирал вместе с ней
 * (finish(), свайп из недавних, убийство процесса системой, перезагрузка).
 * Теперь единственный источник правды — SharedPreferences ("access_state"),
 * чтобы фоновая проверка могла работать независимо от того, открыта ли
 * Activity: из MonitorService (foreground service) и после BOOT_COMPLETED.
 *
 * MainActivity по-прежнему держит поле unlockUntil как кэш для UI, но каждое
 * его изменение дублируется сюда через setUnlockUntil().
 */
public class AccessState {

    private static final String PREFS = "access_state";
    private static final String KEY_UNLOCK = "unlock_until_ms";

    /** Момент, до которого доступ разрешён (мс эпохи); 0 = нет активного окна. */
    public static long getUnlockUntil(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        return sp.getLong(KEY_UNLOCK, 0);
    }

    /** Сохранить момент разблокировки. */
    public static void setUnlockUntil(Context ctx, long millis) {
        try {
            SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            sp.edit().putLong(KEY_UNLOCK, millis).commit();
        } catch (Exception e) {
            // Не критично: если запись не удалась, сервис просто не покажет
            // оверлей до следующей успешной записи.
        }
    }

    /** Полный сброс состояния доступа (при «Снять защиту»). */
    public static void clear(Context ctx) {
        try {
            SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            sp.edit().remove(KEY_UNLOCK).commit();
        } catch (Exception e) {
            // Игнорируем
        }
    }
}