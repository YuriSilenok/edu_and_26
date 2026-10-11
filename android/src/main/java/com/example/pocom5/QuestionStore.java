package com.example.pocom5;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Работа с офлайн-кэшем вопросов (SharedPreferences "offline_cache", ключ
 * "questions_cache" — JSON-массив вопросов с correct_answer).
 *
 * Ключи SharedPreferences НЕ меняем (совместимость с установленными приложениями):
 *  - "offline_cache" -> "questions_cache"     (сам кэш вопросов)
 *    "offline_cache" -> "shown_question_ids"  (моменты последних показов, 24ч-правило)
 *    "offline_cache" -> "pending_answers"     (очередь неотправленных ответов)
 *    "offline_cache" -> "local_unlock_until"  (локальная «продлёнка»)
 *    "offline_cache" -> "fingerprint"         (отпечаток устройства для фоновой синхронизации)
 *
 * Порядок показа вопросов: см. pickNext(). Вопрос показывается не чаще
 * одного раза в 24 часа; из оставшихся выбирается с максимальным весом.
 * Если все вопросы показывались за последние 24 часа — pickNext() возвращает
 * null, а earliestAvailableMs() подсказывает, когда откроется ближайший.
 *
 * Throttle:
 *  - syncPending(ctx, fp)          — не чаще 1 раза в 60 сек (last_sync_pending_ms);
 *  - syncPending(ctx, fp, true)    — БЕЗ throttle;
 *  - refreshQuestionCache()        — не чаще 1 раза в 10 минут (last_cache_refresh_ms);
 *  - refreshQuestionCacheNow()     — БЕЗ throttle.
 */
public class QuestionStore {

    private static final String PREFS_OFFLINE = "offline_cache";
    private static final String KEY_QS_CACHE = "questions_cache";
    private static final String KEY_SHOWN_IDS = "shown_question_ids";
    private static final String KEY_PENDING = "pending_answers";
    private static final String KEY_FINGERPRINT = "fingerprint";
    private static final long H24_MS = 24L * 3600L * 1000L;

    // Порог повторной синхронизации офлайн-ответов: не чаще 1 раза в 60с.
    private static final long SYNC_MIN_INTERVAL_MS = 60L * 1000L;
    // Порог обновления кэша вопросов «по расписанию»: не чаще 1 раза в 10 минут.
    private static final long CACHE_MIN_INTERVAL_MS = 10L * 60L * 1000L;

    private static final String KEY_LAST_SYNC_PENDING = "last_sync_pending_ms";
    private static final String KEY_LAST_CACHE_REFRESH = "last_cache_refresh_ms";

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(PREFS_OFFLINE, Context.MODE_PRIVATE);
    }

    /** Загрузка офлайн-кэша вопросов (JSON-массив с correct_answer). */
    public static JSONArray loadCache(Context ctx) {
        try {
            String s = prefs(ctx).getString(KEY_QS_CACHE, "");
            if (s.length() > 0) return new JSONArray(s);
        } catch (Exception e) {
            // Битый кэш — считаем пустым
        }
        return new JSONArray();
    }

    /** Карта «question_id -> момент последнего показа». */
    private static java.util.Map<String, Long> loadShownMap(Context ctx) {
        java.util.Map<String, Long> shown = new java.util.HashMap<String, Long>();
        try {
            String s = prefs(ctx).getString(KEY_SHOWN_IDS, "{}");
            JSONObject o = new JSONObject(s);
            java.util.Iterator<String> it = o.keys();
            while (it.hasNext()) {
                String k = it.next();
                shown.put(k, o.optLong(k, 0));
            }
        } catch (Exception e) { }
        return shown;
    }

    // ------------------------------------------------------------------
    // Отпечаток устройства (fingerprint).
    // ------------------------------------------------------------------
    public static String getFingerprint(Context ctx) {
        try {
            return prefs(ctx).getString(KEY_FINGERPRINT, "");
        } catch (Exception e) {
            return "";
        }
    }

    public static void setFingerprint(Context ctx, String fp) {
        try {
            prefs(ctx).edit().putString(KEY_FINGERPRINT, fp == null ? "" : fp).commit();
        } catch (Exception e) { }
    }

    /** Есть ли хоть один вопрос в офлайн-кэше. */
    public static boolean hasQuestions(Context ctx) {
        try {
            return loadCache(ctx).length() > 0;
        } catch (Exception e) {
            return false;
        }
    }

    /** Сколько минут доступа принесёт верный ответ на этот вопрос. */
    public static int rewardMinutes(JSONObject q) {
        if (q == null) return 0;
        if (q.has("minutes")) return Math.max(1, q.optInt("minutes", 1));
        int w = (int) Math.round(q.optDouble("weight", 5.0));
        return Math.max(1, w);
    }

    /** Пометить вопрос как показанный сейчас (для 24-часового правила офлайн). */
    private static void markQuestionShown(Context ctx, int questionId) {
        try {
            JSONObject o = new JSONObject(prefs(ctx).getString(KEY_SHOWN_IDS, "{}"));
            o.put(String.valueOf(questionId), System.currentTimeMillis());
            prefs(ctx).edit().putString(KEY_SHOWN_IDS, o.toString()).commit();
        } catch (Exception e) { }
    }

    /**
     * Выбор следующего вопроса из кэша.
     *
     * Порядок работы:
     *   1. Берём все вопросы из кэша.
     *   2. Убираем те, что показывались менее 24 часов назад (правило 24ч).
     *   3. Среди оставшихся находим МАКСИМАЛЬНЫЙ вес.
     *   4. Оставляем только вопросы с этим максимальным весом.
     *   5. Случайным образом выбираем один из них.
     *   6. Помечаем его как показанный и возвращаем.
     *
     * Если после шага 2 не осталось ни одного вопроса — возвращаем null.
     * Вызывающий код в этом случае смотрит на earliestAvailableMs() и
     * выставляет таймер до ближайшего доступного вопроса.
     */
    public static JSONObject pickNext(Context ctx) {
        try {
            JSONArray cache = loadCache(ctx);
            if (cache.length() == 0) return null;

            final java.util.Map<String, Long> shown = loadShownMap(ctx);
            long now = System.currentTimeMillis();

            // 2. Кандидаты: не показывались последние 24 часа
            java.util.List<JSONObject> candidates = new java.util.ArrayList<JSONObject>();
            for (int i = 0; i < cache.length(); i++) {
                JSONObject q = cache.optJSONObject(i);
                if (q == null) continue;
                String qid = String.valueOf(q.optInt("question_id"));
                Long last = shown.get(qid);
                if (last == null || (now - last) >= H24_MS) {
                    candidates.add(q);
                }
            }

            if (candidates.isEmpty()) {
                // Все вопросы показывались меньше 24 часов назад.
                // Возвращаем null — вызывающий код выставит таймер
                // по earliestAvailableMs().
                return null;
            }

            // 3. Максимальный вес среди кандидатов
            double maxWeight = Double.NEGATIVE_INFINITY;
            for (int i = 0; i < candidates.size(); i++) {
                double w = candidates.get(i).optDouble("weight", 1.0);
                if (w > maxWeight) maxWeight = w;
            }

            // 4. Оставляем только вопросы с максимальным весом
            java.util.List<JSONObject> top = new java.util.ArrayList<JSONObject>();
            for (int i = 0; i < candidates.size(); i++) {
                JSONObject q = candidates.get(i);
                if (q.optDouble("weight", 1.0) == maxWeight) {
                    top.add(q);
                }
            }

            // 5. Случайный выбор среди них
            JSONObject best = top.get((int) (Math.random() * top.size()));

            // 6. Помечаем как показанный и возвращаем
            markQuestionShown(ctx, best.optInt("question_id"));
            return best;
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * Момент (мс эпохи), когда ближайший по времени вопрос снова станет
     * доступен: min(last_shown_at[qid] + 24h) по всем когда-либо показанным.
     *
     *   - 0  — если ни один вопрос ещё не показывался (все доступны сразу),
     *          либо если кэш пуст. В этом случае вызывающий код сам решает,
     *          что делать (стартовая логика, ошибка и т.п.).
     *   - > 0 — конкретный момент в будущем, раньше которого показывать
     *           нечего.
     *
     * Если момент уже в прошлом — возвращаем 0 (вопросы должны быть доступны,
     * но pickNext их не нашёл; это защита от рассинхронизации времени).
     */
    public static long earliestAvailableMs(Context ctx) {
        try {
            java.util.Map<String, Long> shown = loadShownMap(ctx);
            if (shown.isEmpty()) return 0;

            long min = Long.MAX_VALUE;
            for (Long t : shown.values()) {
                if (t == null || t <= 0) continue;
                long ready = t + H24_MS;
                if (ready < min) min = ready;
            }
            if (min == Long.MAX_VALUE) return 0;

            long now = System.currentTimeMillis();
            return min > now ? min : 0;
        } catch (Exception e) {
            return 0;
        }
    }

    // ------------------------------------------------------------------
    // Очередь неотправленных ответов + синхронизация
    // ------------------------------------------------------------------

    /** Добавить офлайн-ответ в очередь неотправленного на сервер. */
    public static void enqueuePendingAnswer(Context ctx, JSONObject ans) {
        try {
            JSONArray pending = new JSONArray(prefs(ctx).getString(KEY_PENDING, "[]"));
            boolean dup = false;
            for (int i = 0; i < pending.length(); i++) {
                JSONObject p = pending.optJSONObject(i);
                if (p.optString("answer_token").equals(ans.optString("answer_token"))) { dup = true; break; }
            }
            if (!dup) pending.put(ans);
            prefs(ctx).edit().putString(KEY_PENDING, pending.toString()).commit();
        } catch (Exception e) { }
    }

    /** Количество неотправленных ответов в очереди. */
    public static int pendingCount(Context ctx) {
        try {
            JSONArray pending = new JSONArray(prefs(ctx).getString(KEY_PENDING, "[]"));
            return pending.length();
        } catch (Exception e) {
            return 0;
        }
    }

    /** Когда последний раз успешно отправляли очередь ответов (для throttle). */
    public static long lastSyncMs(Context ctx) {
        try {
            return prefs(ctx).getLong(KEY_LAST_SYNC_PENDING, 0);
        } catch (Exception e) {
            return 0;
        }
    }

    /** Когда последний раз обновляли кэш вопросов (для диагностики). */
    public static long lastCacheRefreshMs(Context ctx) {
        try {
            return prefs(ctx).getLong(KEY_LAST_CACHE_REFRESH, 0);
        } catch (Exception e) {
            return 0;
        }
    }

    /**
     * Отправляет накопленные офлайн-ответы на сервер и очищает очередь.
     * Возвращает true, если запрос реально выполнен.
     *
     * Throttle: не чаще 1 раза в 60 секунд (SYNC_MIN_INTERVAL_MS).
     */
    public static boolean syncPending(Context ctx, String fingerprint) {
        return syncPending(ctx, fingerprint, false);
    }

    /**
     * Отправляет накопленные офлайн-ответы на сервер и очищает очередь.
     *
     * @param force  если true — игнорируем 60-секундный throttle и отправляем
     *               немедленно.
     */
    public static boolean syncPending(Context ctx, String fingerprint, boolean force) {
        if (fingerprint == null || fingerprint.length() == 0) return false;
        try {
            if (!force) {
                long last = lastSyncMs(ctx);
                long now = System.currentTimeMillis();
                if (now - last < SYNC_MIN_INTERVAL_MS) return false; // throttle
            }
            JSONArray pending = new JSONArray(prefs(ctx).getString(KEY_PENDING, "[]"));
            if (pending.length() == 0) return false;

            JSONObject body = new JSONObject();
            body.put("fingerprint", fingerprint);
            body.put("items", pending);
            JSONObject res = Server.post("/api/questions/sync", body);
            return handleSyncResult(ctx, pending, res);
        } catch (Exception e) {
            // нет сети / сервер недоступен — очередь остаётся
            return false;
        }
    }

    /** Обработка ответа сервера: чистка очереди от применённых/пропущенных. */
    private static boolean handleSyncResult(Context ctx, JSONArray pending, JSONObject res) {
        try {
            java.util.Set<String> done = new java.util.HashSet<String>();
            JSONArray results = res.optJSONArray("results");
            if (results != null) {
                for (int i = 0; i < results.length(); i++) {
                    JSONObject r = results.optJSONObject(i);
                    String token = r.optString("answer_token", "");
                    String status = r.optString("status", "");
                    if ("applied".equals(status) || "skipped".equals(status)) {
                        if (token.length() > 0) done.add(token);
                    }
                }
            }
            JSONArray remaining = new JSONArray();
            for (int i = 0; i < pending.length(); i++) {
                JSONObject p = pending.optJSONObject(i);
                if (!done.contains(p.optString("answer_token"))) remaining.put(p);
            }
            prefs(ctx).edit()
                    .putString(KEY_PENDING, remaining.toString())
                    .putLong(KEY_LAST_SYNC_PENDING, System.currentTimeMillis())
                    .commit();
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Обновить кэш вопросов с сервера с учётом throttle (не чаще 1 раза в 10 минут).
     */
    public static boolean refreshQuestionCache(Context ctx, String fingerprint) {
        if (fingerprint == null || fingerprint.length() == 0) return false;
        try {
            long last = lastCacheRefreshMs(ctx);
            long now = System.currentTimeMillis();
            if (now - last < CACHE_MIN_INTERVAL_MS) return false; // throttle
            return downloadCache(ctx, fingerprint);
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Обновить кэш вопросов с сервера БЕЗ throttle.
     */
    public static boolean refreshQuestionCacheNow(Context ctx, String fingerprint) {
        if (fingerprint == null || fingerprint.length() == 0) return false;
        return downloadCache(ctx, fingerprint);
    }

    /** Собственно скачивание кэша с сервера. Общий код для обоих методов. */
    private static boolean downloadCache(Context ctx, String fingerprint) {
        try {
            JSONObject cache = Server.get("/api/questions/cache?fingerprint=" + fingerprint);
            JSONArray qs = cache.optJSONArray("questions");
            if (qs != null && qs.length() > 0) {
                prefs(ctx).edit()
                        .putString(KEY_QS_CACHE, qs.toString())
                        .putLong(KEY_LAST_CACHE_REFRESH, System.currentTimeMillis())
                        .commit();
            }
            return true;
        } catch (Exception e) {
            // нет сети — молча пропускаем, кэш остаётся старым
            return false;
        }
    }

    // ------------------------------------------------------------------
    // ISO-дата -> миллисекунды
    // ------------------------------------------------------------------

    public static long toMillis(String iso) {
        if (iso == null) return 0;
        try {
            String s = iso.replace("T", " ").trim();
            if (s.length() < 19) return 0;

            int tzIdx = -1;
            boolean zulu = false;
            for (int i = 10; i < s.length(); i++) {
                char c = s.charAt(i);
                if (c == '+' || c == '-') { tzIdx = i; break; }
                if (c == 'Z' || c == 'z') { tzIdx = i; zulu = true; break; }
            }
            long valueOffsetMs = 0;
            boolean hasZone = false;
            if (tzIdx > 0) {
                hasZone = true;
                String tz = s.substring(tzIdx);
                s = s.substring(0, tzIdx);
                if (!zulu) {
                    String digits = tz.substring(1).replace(":", "");
                    if (digits.length() >= 4) {
                        int hh = Integer.parseInt(digits.substring(0, 2));
                        int mm = Integer.parseInt(digits.substring(2, 4));
                        valueOffsetMs = hh * 60L * 60L * 1000L + mm * 60L * 1000L;
                    } else if (digits.length() >= 2) {
                        int hh = Integer.parseInt(digits.substring(0, 2));
                        valueOffsetMs = hh * 60L * 60L * 1000L;
                    }
                    if (tz.charAt(0) == '-') valueOffsetMs = -valueOffsetMs;
                }
            }
            int dot = s.indexOf('.');
            if (dot > 0) s = s.substring(0, dot);

            String[] dateParts = s.split(" ")[0].split("-");
            String[] timeParts = s.split(" ")[1].split(":");
            java.util.Calendar cal = java.util.Calendar.getInstance();
            cal.set(Integer.parseInt(dateParts[0]), Integer.parseInt(dateParts[1]) - 1,
                    Integer.parseInt(dateParts[2]),
                    Integer.parseInt(timeParts[0]), Integer.parseInt(timeParts[1]),
                    Integer.parseInt(timeParts[2]));
            cal.set(java.util.Calendar.MILLISECOND, 0);
            long millis = cal.getTimeInMillis();
            if (hasZone) {
                long localOffsetMs = cal.get(java.util.Calendar.ZONE_OFFSET)
                        + cal.get(java.util.Calendar.DST_OFFSET);
                millis = millis + localOffsetMs - valueOffsetMs;
            }
            return millis;
        } catch (Exception e) {
            return 0;
        }
    }
}