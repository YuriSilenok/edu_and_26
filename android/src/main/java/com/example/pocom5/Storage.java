package com.example.pocom5;

import android.app.Activity;
import android.content.SharedPreferences;
import java.security.MessageDigest;
import java.util.Random;

/**
 * Хранит уникальный ANDROID_ID устройства (генерируется при первом запуске
 * и сохраняется в SharedPreferences). Этот ID отправляется на сервер как
 * «отпечаток устройства» для авторегистрации.
 */
public class Storage {

    private static final String KEY_ID = "android_id";

    /** Возвращает (и при необходимости создаёт) ANDROID_ID устройства. */
    public static String getAndroidId(Activity activity) {
        SharedPreferences prefs = activity.getPreferences(0);
        String id = prefs.getString(KEY_ID, "");
        if (id.length() == 0) {
            id = generateId();
            prefs.edit().putString(KEY_ID, id).commit();
        }
        return id;
    }

    /** Простой генератор случайного ID (hex, 32 символа). */
    private static String generateId() {
        Random rnd = new Random(System.currentTimeMillis());
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 32; i++) {
            sb.append("0123456789abcdef".charAt(rnd.nextInt(16)));
        }
        return sb.toString();
    }

    /**
     * Добавочный отпечаток (hash от ID) на случай, если понадобится более
     * короткий идентификатор. Сейчас не используется напрямую.
     */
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