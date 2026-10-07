package com.example.pocom5;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;

import java.io.InputStream;
import java.io.OutputStream;
import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import org.json.JSONObject;

/**
 * Очень простой HTTP-клиент на чистом Android API (без внешних библиотек).
 * Используется для связи с FastAPI-сервером тренажёра.
 *
 * Адрес сервера по умолчанию — http://силенок.рф:4499 (публичный сервер).
 * В коде используется punycode-запись домена (xn--e1afhclgq.xn--p1ai), чтобы
 * HttpURLConnection корректно работал без преобразования юникод-домена.
 * Поменяйте на свой адрес при необходимости.
 */
public class Server {

    /** Адрес сервера. Можно менять здесь. */
    public static String BASE_URL = "http://xn--e1afhclgq.xn--p1ai:4499";

    // Максимум попыток сетевого запроса (первая попытка + ретраи).
    // Требование FR-NET-03: не более 2 повторных попыток с задержкой 1с, 2с.
    private static final int MAX_ATTEMPTS = 3;
    // Задержки между повторами: 1 сек, затем 2 сек (экспоненциально).
    private static final long[] RETRY_DELAY_MS = new long[]{1000L, 2000L};

    /**
     * Есть ли активная сеть. Перед любым HTTP-запросом нужно позвать этот
     * метод: если сети нет — сразу переходим к офлайн-фолбэку, не дожидаясь
     * таймаута в 5 секунд (FR-NET-07).
     */
    public static boolean isNetworkAvailable(Context ctx) {
        try {
            ConnectivityManager cm = (ConnectivityManager)
                    ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return false;
            NetworkInfo ni = cm.getActiveNetworkInfo();
            return ni != null && ni.isConnected();
        } catch (Exception e) {
            // Любая ошибка — лучше считать, что сети нет, чем ждать таймаут.
            return false;
        }
    }

    /** POST-запрос с JSON-телом. Возвращает JSONObject ответа (или null). */
    public static JSONObject post(String path, JSONObject body) throws Exception {
        Exception last = null;
        for (int attempt = 0; attempt < MAX_ATTEMPTS; attempt++) {
            if (attempt > 0) {
                // Экспоненциальная пауза между повторами: 1с, 2с (FR-NET-03).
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
                // Повторяем только сетевые ошибки; 4xx/5xx повторять бессмысленно.
                if (e instanceof ServerHttpError) throw e;
            }
        }
        if (last != null) throw last;
        throw new Exception("Сервер недоступен");
    }

    /** GET-запрос. Возвращает JSONObject ответа. */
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

    /** Исключение для HTTP-ошибок 4xx/5xx — не ретраим. */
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