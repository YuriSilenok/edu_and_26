package com.example.pocom5;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.os.Build;

import java.io.InputStream;
import java.io.OutputStream;
import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import org.json.JSONObject;

/**
 * Очень простой HTTP-клиент на чистом Android API.
 *
 * АДРЕС СЕРВЕРА:
 *   BASE_URL вычисляется в static-блоке:
 *     - на эмуляторе MEmu (и вообще любом Android-x86 в эмуляторе,
 *       где производитель содержит "Microvirt") — http://localhost:4499.
 *       Это нужно, когда сервер запущен на самом эмуляторе или проброшен
 *       через adb reverse / MEmu port mapping.
 *     - во всех остальных случаях — боевой адрес.
 *
 *   Проверка идёт по Build.MANUFACTURER / Build.BRAND / Build.MODEL.
 */
public class Server {

    /** Адрес сервера. Вычисляется в static-блоке ниже. */
    public static String BASE_URL;

    /** Боевой адрес. */
    private static final String PROD_URL = "http://xn--e1afhclgq.xn--p1ai:4499";

    /** Адрес для MEmu и локальной отладки. */
    private static final String LOCAL_URL = "http://localhost:4499";

    static {
        BASE_URL = isRunningOnMEmu() ? LOCAL_URL : PROD_URL;
        android.util.Log.i("Server", "BASE_URL = " + BASE_URL
                + " (mEmu=" + isRunningOnMEmu() + ")");
    }

    /**
     * Определить, запущено ли приложение на эмуляторе MEmu.
     *
     * MEmu использует Android-x86 с характерными значениями:
     *   Build.MANUFACTURER = "Microvirt"
     *   Build.BRAND        = "MEmu"   (в некоторых версиях)
     *   Build.MODEL        = "MEmu"   (в некоторых версиях)
     *   Build.HARDWARE     = "memu"   (в некоторых версиях)
     *
     * Проверяем все четыре поля по подстроке в нижнем регистре.
     */
    public static boolean isRunningOnMEmu() {
        try {
            String manufacturer = safeLower(Build.MANUFACTURER);
            String brand = safeLower(Build.BRAND);
            String model = safeLower(Build.MODEL);
            String hardware = safeLower(Build.HARDWARE);
            String fingerprint = safeLower(Build.FINGERPRINT);

            if (manufacturer.contains("microvirt")) return true;
            if (manufacturer.contains("memu")) return true;
            if (brand.contains("memu")) return true;
            if (model.contains("memu")) return true;
            if (hardware.contains("memu")) return true;
            if (fingerprint.contains("memu")) return true;
            return false;
        } catch (Exception e) {
            return false;
        }
    }

    private static String safeLower(String s) {
        return s == null ? "" : s.toLowerCase();
    }

    // Максимум попыток сетевого запроса (первая попытка + ретраи).
    private static final int MAX_ATTEMPTS = 3;
    private static final long[] RETRY_DELAY_MS = new long[]{1000L, 2000L};

    public static boolean isNetworkAvailable(Context ctx) {
        try {
            ConnectivityManager cm = (ConnectivityManager)
                    ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return false;
            NetworkInfo ni = cm.getActiveNetworkInfo();
            return ni != null && ni.isConnected();
        } catch (Exception e) {
            return false;
        }
    }

    public static JSONObject post(String path, JSONObject body) throws Exception {
        Exception last = null;
        for (int attempt = 0; attempt < MAX_ATTEMPTS; attempt++) {
            if (attempt > 0) {
                long delay = RETRY_DELAY_MS[Math.min(attempt - 1, RETRY_DELAY_MS.length - 1)];
                try { Thread.sleep(delay); } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            try {
                return postOnce(path, body);
            } catch (Exception e) {
                last = e;
                if (e instanceof ServerHttpError) throw e;
            }
        }
        if (last != null) throw last;
        throw new Exception("Сервер недоступен");
    }

    public static JSONObject get(String path) throws Exception {
        Exception last = null;
        for (int attempt = 0; attempt < MAX_ATTEMPTS; attempt++) {
            if (attempt > 0) {
                long delay = RETRY_DELAY_MS[Math.min(attempt - 1, RETRY_DELAY_MS.length - 1)];
                try { Thread.sleep(delay); } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            try {
                return getOnce(path);
            } catch (Exception e) {
                last = e;
                if (e instanceof ServerHttpError) throw e;
            }
        }
        if (last != null) throw last;
        throw new Exception("Сервер недоступен");
    }

    private static class ServerHttpError extends Exception {
        ServerHttpError(String message) { super(message); }
    }

    private static JSONObject postOnce(String path, JSONObject body) throws Exception {
        URL url = new URL(BASE_URL + path);
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        conn.setRequestMethod("POST");
        conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
        conn.setConnectTimeout(5000);
        conn.setReadTimeout(5000);

        if (body != null) {
            byte[] payload = body.toString().getBytes("UTF-8");
            conn.setRequestProperty("Content-Length", String.valueOf(payload.length));
            conn.setDoOutput(true);
            OutputStream out = conn.getOutputStream();
            out.write(payload);
            out.flush();
            out.close();
        }

        int code = conn.getResponseCode();
        String text = readAll(conn.getInputStream());
        conn.disconnect();

        JSONObject json = new JSONObject(text);
        if (code >= 400) {
            String detail = json.optString("detail", text);
            throw new ServerHttpError("HTTP " + code + ": " + detail);
        }
        return json;
    }

    private static JSONObject getOnce(String path) throws Exception {
        URL url = new URL(BASE_URL + path);
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        conn.setRequestMethod("GET");
        conn.setConnectTimeout(5000);
        conn.setReadTimeout(5000);

        int code = conn.getResponseCode();
        String text = readAll(conn.getInputStream());
        conn.disconnect();

        JSONObject json = new JSONObject(text);
        if (code >= 400) {
            String detail = json.optString("detail", text);
            throw new ServerHttpError("HTTP " + code + ": " + detail);
        }
        return json;
    }

    private static String readAll(InputStream in) throws Exception {
        BufferedInputStream buf = new BufferedInputStream(in);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] chunk = new byte[1024];
        int n;
        while ((n = buf.read(chunk)) > 0) {
            out.write(chunk, 0, n);
        }
        return out.toString("UTF-8");
    }
}