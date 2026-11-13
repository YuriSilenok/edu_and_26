package com.example.pocom5;

import android.app.Activity;
import android.app.admin.DevicePolicyManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.Intent;
import java.security.MessageDigest;
import java.security.SecureRandom;

/**
 * «Родительский контроль» — защита приложения от удаления и от доступа ребёнка
 * к настройкам тренажёра.
 *
 * Как это работает:
 *  1. При первом запуске родитель задаёт ПАРОЛЬ. Он не хранится открытым
 *     текстом: сохраняется только SHA-256(соль + пароль). Без пароля (или при
 *     фабричном сбросе приложения) доступ в «Родительский режим» невозможен.
 *  2. При установке пароля приложение сразу активируется как
 *     АДМИНИСТРАТОР УСТРОЙСТВА (Device Admin). Пока админ активен, Android
 *     не даёт удалить приложение штатно: сначала нужно отключить админа, а
 *     система при отключении показывает предупреждение.
 *  3. Есть режим ПОЛНОГО контроля (Device Owner), при котором удаление
 *     блокируется полностью (setUninstallBlocked) и без диалогов. Назначается
 *     один раз через adb: см. README. После назначения активируем блокировку.
 *
 * Это защита «от случайного удаления» и от ребёнка: ребёнок, имеющий
 * физический доступ к компьютеру/adb, сможет отключить защиту. Штатного
 * способа полностью запретить удаление на обычных телефонах Android не
 * существует.
 */
public class ParentGuard {

    private static final String PREFS = "parent_guard";
    private static final String KEY_SALT = "salt";
    private static final String KEY_HASH = "hash";

    /** Открывает экран активации администратора (системный диалог). */
    public static void requestAdmin(Activity activity) {
        try {
            ComponentName cn = adminComponent(activity);
            Intent intent = new Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN);
            intent.putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, cn);
            intent.putExtra(
                    DevicePolicyManager.EXTRA_ADD_EXPLANATION,
                    "Активируйте «Тренажёр математики» как администратора устройства. "
                            + "Это усложнит случайное удаление. Обычного администратора можно отключить в системных настройках.");
            activity.startActivity(intent);
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    /** Компонент администратора. */
    public static ComponentName adminComponent(Context context) {
        return new ComponentName(context, AdminReceiver.class);
    }

    /** True, если приложение сейчас активный администратор устройства. */
    public static boolean isAdmin(Context context) {
        DevicePolicyManager dpm =
                (DevicePolicyManager) context.getSystemService(Context.DEVICE_POLICY_SERVICE);
        return dpm != null && dpm.isAdminActive(adminComponent(context));
    }

    /** True, если приложение назначено Device Owner'ом (полный контроль). */
    public static boolean isDeviceOwner(Context context) {
        DevicePolicyManager dpm =
                (DevicePolicyManager) context.getSystemService(Context.DEVICE_POLICY_SERVICE);
        return dpm != null && dpm.isDeviceOwnerApp(context.getPackageName());
    }

    /**
     * Полная блокировка удаления (доступна только Device Owner'у).
     * Возвращает false, если не получилось (не Device Owner).
     */
    public static boolean blockUninstall(Context context) {
        if (!isDeviceOwner(context)) return false;
        DevicePolicyManager dpm =
                (DevicePolicyManager) context.getSystemService(Context.DEVICE_POLICY_SERVICE);
        try {
            dpm.setUninstallBlocked(adminComponent(context), context.getPackageName(), true);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** Снимает полную блокировку удаления (разрешает удаление без пароля). */
    public static boolean unblockUninstall(Context context) {
        if (!isDeviceOwner(context)) return false;
        DevicePolicyManager dpm =
                (DevicePolicyManager) context.getSystemService(Context.DEVICE_POLICY_SERVICE);
        try {
            dpm.setUninstallBlocked(adminComponent(context), context.getPackageName(), false);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** Отключает Device Admin (снимает защиту). Управление — через приложение. */
    public static void disableAdmin(Activity activity) {
        DevicePolicyManager dpm =
                (DevicePolicyManager) activity.getSystemService(Context.DEVICE_POLICY_SERVICE);
        try {
            dpm.removeActiveAdmin(adminComponent(activity));
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    /** Блокировка экрана (доступна администратору). */
    public static void lockScreen(Context context) {
        try {
            DevicePolicyManager dpm =
                    (DevicePolicyManager) context.getSystemService(Context.DEVICE_POLICY_SERVICE);
            if (dpm != null && dpm.isAdminActive(adminComponent(context))) {
                dpm.lockNow();
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    // ------------------------------------------------------------------
    // Пароль
    // ------------------------------------------------------------------

    /** True, если пароль уже задан (первый запуск уже позади). */
    public static boolean hasPassword(Context context) {
        SharedPreferences sp =
                context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        return sp.contains(KEY_HASH);
    }

    /**
     * Задаёт/меняет пароль. Сохраняется только слепок
     * SHA-256(соль + пароль), сам пароль нигде не хранится.
     */
    public static void setPassword(Context context, String password) {
        SharedPreferences sp =
                context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        // Соль генерируем один раз
        String salt = sp.getString(KEY_SALT, "");
        if (salt.length() == 0) {
            salt = generateSalt();
        }
        String hash = hash(salt, password);
        sp.edit().putString(KEY_SALT, salt).putString(KEY_HASH, hash).commit();
    }

    /** Проверяет пароль. Возвращает true, если он верный. */
    public static boolean checkPassword(Context context, String password) {
        SharedPreferences sp =
                context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String salt = sp.getString(KEY_SALT, "");
        String stored = sp.getString(KEY_HASH, "");
        if (salt.length() == 0 || stored.length() == 0) return false;
        String candidate = hash(salt, password);
        return constantTimeEquals(candidate, stored);
    }

    /** Сброс пароля и защиты (используется при «Снять защиту»). */
    public static void clear(Context context) {
        SharedPreferences sp =
                context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        sp.edit().remove(KEY_SALT).remove(KEY_HASH).commit();
    }

    // ------------------------------------------------------------------
    // Хелперы
    // ------------------------------------------------------------------

    private static String generateSalt() {
        byte[] salt = new byte[16];
        new SecureRandom().nextBytes(salt);
        StringBuilder sb = new StringBuilder();
        for (byte b : salt) {
            sb.append(Integer.toHexString(b & 0xff));
        }
        return sb.toString();
    }

    private static String hash(String salt, String password) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest((salt + "|" + password).getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder();
            for (byte b : digest) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (Exception e) {
            // Не должно случиться: SHA-256 всегда доступен.
            throw new RuntimeException(e);
        }
    }

    /** Сравнение строк без раннего выхода (против timing-атак). */
    private static boolean constantTimeEquals(String a, String b) {
        if (a == null || b == null) return false;
        byte[] ba = a.getBytes();
        byte[] bb = b.getBytes();
        int diff = ba.length ^ bb.length;
        for (int i = 0; i < Math.max(ba.length, bb.length); i++) {
            diff |= (ba[i % ba.length] ^ bb[i % bb.length]);
        }
        return diff == 0;
    }
}