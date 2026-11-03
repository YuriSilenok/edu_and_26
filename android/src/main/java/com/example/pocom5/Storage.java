package com.example.pocom5;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.provider.Settings;

import java.security.MessageDigest;

/**
 * Идентификатор устройства.
 *
 * Раньше генерировался случайный ANDROID_ID и сохранялся в SharedPreferences.
 * При переустановке приложения SharedPreferences стираются — ID терялся,
 * и сервер считал это новым устройством.
 *
 * Теперь используется системный Settings.Secure.ANDROID_ID:
 *   - стабилен в пределах устройства;
 *   - не меняется при переустановке приложения;
 *   - сбрасывается только при factory reset (это ожидаемо).
 *
 * Сервер превращает это значение в fingerprint через SHA-256
 * (см. device_fingerprint в game/logic.py), поэтому сырой ANDROID_ID
 * по сети не ходит.
 */
public class Storage {

    private static final String KEY_ID = "android_id";

    /** Возвращает стабильный ANDROID_ID устройства. */
    public static String getAndroidId(Activity activity) {
        try {
            String id = Settings.Secure.getString(
                    activity.getContentResolver(),
                    Settings.Secure.ANDROID_ID);
            if (id != null && id.length() > 0) {
                // Кэшируем в SharedPreferences на случай, если система вернёт null.
                activity.getPreferences(Context.MODE_PRIVATE)
                        .edit().putString(KEY_ID, id).apply();
                return id;
            }
        } catch (Exception ignored) { }

        // Fallback: сохранённое значение из SharedPreferences.
        SharedPreferences prefs = activity.getPreferences(Context.MODE_PRIVATE);
        String id = prefs.getString(KEY_ID, "");
        if (id.length() > 0) return id;

        // Совсем крайний случай — пустая строка (сервер создаст устройство
        // с fingerprint от пустой строки; такой сценарий крайне редкий).
        return "";
    }

    public static String hashId(String id) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest(id.getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder();
            for (byte b : d) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (Exception e) {
            return id;
        }
    }
}