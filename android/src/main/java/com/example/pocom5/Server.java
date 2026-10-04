package com.example.pocom5;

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

    /** POST-запрос с JSON-телом. Возвращает JSONObject ответа (или null). */
    public static JSONObject post(String path, JSONObject body) throws Exception {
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
            throw new Exception("HTTP " + code + ": " + detail);
        }
        return json;
    }

    /** GET-запрос. Возвращает JSONObject ответа. */
    public static JSONObject get(String path) throws Exception {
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
            throw new Exception("HTTP " + code + ": " + detail);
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