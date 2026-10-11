package com.example.pocom5;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Работа с офлайн-кэшем вопросов.
 *
 * ХРАНЕНИЕ (SharedPreferences "offline_cache"):
 *   "questions_cache_pages"     — int, сколько страниц сохранено
 *   "questions_cache_page_N"    — JSON-массив вопросов N-й страницы
 *   "questions_cache_version"   — строка версии с сервера (total:max_id)
 *   "questions_cache_total"     — int, сколько всего вопросов на сервере
 *   "questions_cache"           — УСТАРЕВШИЙ монолитный ключ, читается один
 *                                 раз для миграции со старой версии, потом
 *                                 удаляется при первом успешном скачивании
 *
 *   "shown_question_ids"        — {id: last_shown_ms}, 24ч-правило
 *   "pending_answers"           — очередь неотправленных ответов
 *   "local_unlock_until"        — локальная «продлёнка»
 *   "fingerprint"               — отпечаток устройства
 *   "last_sync_pending_ms"      — throttle отправки очереди
 *   "last_cache_refresh_ms"     — последнее успешное обновление кэша
 *
 * СКАЧИВАНИЕ: страницами по 500. Перед скачиванием спрашиваем у сервера
 * meta_only=1 — если version совпадает с локальной, ничего не качаем.
 * Это спасает от перекачки 1.5 МБ на каждый верный ответ.
 */
public class QuestionStore {

    private static final String PREFS_OFFLINE = "offline_cache";

    // Страничное хранилище
    private static final String KEY_PAGES_COUNT = "questions_cache_pages";
    private static final String KEY_PAGE_PREFIX = "questions_cache_page_";
    private static final String KEY_VERSION = "questions_cache_version";
    private static final String KEY_TOTAL = "questions_cache_total";
    // Legacy-ключ старой версии (один большой JSON)
    private static final String KEY_QS_CACHE_LEGACY = "questions_cache";

    private static final String KEY_SHOWN_IDS = "shown_question_ids";
    private static final String KEY_PENDING = "pending_answers";
    private static final String KEY_FINGERPRINT = "fingerprint";

    private static final long H24_MS = 24L * 3600L * 1000L;

    private static final long SYNC_MIN_INTERVAL_MS = 60L * 1000L;
    private static final long CACHE_MIN_INTERVAL_MS = 10L * 60L * 1000L;

    private static final String KEY_LAST_SYNC_PENDING = "last_sync_pending_ms";
    private static final String KEY_LAST_CACHE_REFRESH = "last_cache_refresh_ms";

    // Размер страницы кэша. 500 × ~150 байт ≈ 75 КБ — гарантированно
    // укладывается в 5-секундный read timeout HttpURLConnection.
    private static final int CACHE_PAGE_SIZE = 500;

    // In-memory кэш собранного массива. Без него pickNext() парсит 9000
    // вопросов на каждый вызов (это 2-3 раза на каждый ответ пользователя).
    private static volatile JSONArray sMemoryCache = null;
    private static final Object sCacheLock = new Object();

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(PREFS_OFFLINE, Context.MODE_PRIVATE);
    }

    // ------------------------------------------------------------------
    // Сборка/чтение кэша
    // ------------------------------------------------------------------

    /**
     * Слитый массив всех вопросов из страниц. Результат кэшируется в памяти
     * до следующего изменения кэша (см. invalidateMemoryCache()).
     */
    public static JSONArray loadCache(Context ctx) {
        JSONArray c = sMemoryCache;
        if (c != null) return c;
        synchronized (sCacheLock) {
            if (sMemoryCache != null) return sMemoryCache;
            sMemoryCache = buildCache(ctx);
            return sMemoryCache;
        }
    }

    private static JSONArray buildCache(Context ctx) {
        JSONArray result = new JSONArray();
        try {
            SharedPreferences sp = prefs(ctx);

            int pages = sp.getInt(KEY_PAGES_COUNT, 0);
            if (pages > 0) {
                for (int i = 0; i < pages; i++) {
                    String s = sp.getString(KEY_PAGE_PREFIX + i, "");
                    if (s == null || s.length() == 0) continue;
                    JSONArray page = new JSONArray(s);
                    for (int j = 0; j < page.length(); j++) {
                        JSONObject q = page.optJSONObject(j);
                        if (q != null) result.put(q);
                    }
                }
                return result;
            }

            // Legacy fallback: старый клиент хранил всё в одном ключе.
            // Читаем один раз — при первом успешном скачивании он удалится.
            String legacy = sp.getString(KEY_QS_CACHE_LEGACY, "");
            if (legacy != null && legacy.length() > 0) {
                try {
                    return new JSONArray(legacy);
                } catch (Exception e) {
                    return result;
                }
            }
        } catch (Exception e) {
            // Битый кэш — считаем пустым
        }
        return result;
    }

    private static void invalidateMemoryCache() {
        synchronized (sCacheLock) {
            sMemoryCache = null;
        }
    }

    // ------------------------------------------------------------------
    // Отпечаток устройства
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
            SharedPreferences sp = prefs(ctx);
            if (sp.getInt(KEY_PAGES_COUNT, 0) > 0) return true;
            // legacy-fallback
            String legacy = sp.getString(KEY_QS_CACHE_LEGACY, "");
            return legacy != null && legacy.length() > 0;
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

    /**
     * Выбор следующего вопроса из кэша.
     *
     *   1. Берём все вопросы из кэша.
     *   2. Убираем те, что показывались менее 24 часов назад.
     *   3. Среди оставшихся находим МАКСИМАЛЬНЫЙ вес.
     *   4. Оставляем только вопросы с этим весом.
     *   5. Случайно выбираем один.
     *   6. Помечаем как показанный и возвращаем.
     *
     * Если после шага 2 ничего не осталось — null (вызывающий код смотрит
     * на earliestAvailableMs() и выставляет таймер).
     */
    public static JSONObject pickNext(Context ctx) {
        try {
            JSONArray cache = loadCache(ctx);
            if (cache.length() == 0) return null;

            final java.util.Map<String, Long> shown = loadShownMap(ctx);
            long now = System.currentTimeMillis();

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
            if (candidates.isEmpty()) return null;

            double maxWeight = Double.NEGATIVE_INFINITY;
            for (int i = 0; i < candidates.size(); i++) {
                double w = candidates.get(i).optDouble("weight", 1.0);
                if (w > maxWeight) maxWeight = w;
            }
            java.util.List<JSONObject> top = new java.util.ArrayList<JSONObject>();
            for (int i = 0; i < candidates.size(); i++) {
                JSONObject q = candidates.get(i);
                if (q.optDouble("weight", 1.0) == maxWeight) top.add(q);
            }
            JSONObject best = top.get((int) (Math.random() * top.size()));
            markQuestionShown(ctx, best.optInt("question_id"));
            return best;
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * Момент (мс эпохи), когда ближайший по времени вопрос снова станет
     * доступен. 0 — если ни один вопрос ещё не показывался.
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

    public static int pendingCount(Context ctx) {
        try {
            JSONArray pending = new JSONArray(prefs(ctx).getString(KEY_PENDING, "[]"));
            return pending.length();
        } catch (Exception e) {
            return 0;
        }
    }

    public static long lastSyncMs(Context ctx) {
        try { return prefs(ctx).getLong(KEY_LAST_SYNC_PENDING, 0); }
        catch (Exception e) { return 0; }
    }

    public static long lastCacheRefreshMs(Context ctx) {
        try { return prefs(ctx).getLong(KEY_LAST_CACHE_REFRESH, 0); }
        catch (Exception e) { return 0; }
    }

    public static boolean syncPending(Context ctx, String fingerprint) {
        return syncPending(ctx, fingerprint, false);
    }

    public static boolean syncPending(Context ctx, String fingerprint, boolean force) {
        if (fingerprint == null || fingerprint.length() == 0) return false;
        try {
            if (!force) {
                long last = lastSyncMs(ctx);
                long now = System.currentTimeMillis();
                if (now - last < SYNC_MIN_INTERVAL_MS) return false;
            }
            JSONArray pending = new JSONArray(prefs(ctx).getString(KEY_PENDING, "[]"));
            if (pending.length() == 0) return false;

            JSONObject body = new JSONObject();
            body.put("fingerprint", fingerprint);
            body.put("items", pending);
            JSONObject res = Server.post("/api/questions/sync", body);
            return handleSyncResult(ctx, pending, res);
        } catch (Exception e) {
            return false;
        }
    }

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

    // ------------------------------------------------------------------
    // Обновление кэша вопросов (постраничное)
    // ------------------------------------------------------------------

    /** С throttle (10 минут). Используется редко, основной путь — Now(). */
    public static boolean refreshQuestionCache(Context ctx, String fingerprint) {
        if (fingerprint == null || fingerprint.length() == 0) return false;
        try {
            long last = lastCacheRefreshMs(ctx);
            long now = System.currentTimeMillis();
            if (now - last < CACHE_MIN_INTERVAL_MS) return false;
            return downloadStagedCache(ctx, fingerprint);
        } catch (Exception e) {
            return false;
        }
    }

    /** Без throttle, с meta_only-проверкой. */
    public static boolean refreshQuestionCacheNow(Context ctx, String fingerprint) {
        if (fingerprint == null || fingerprint.length() == 0) return false;
        return downloadStagedCache(ctx, fingerprint);
    }

    /**
     * Скачивание кэша страницами.
     *
     *   1. Спрашиваем meta_only=1 — { total, version }. Если version
     *      совпадает с локальной, выходим: перекачивать нечего.
     *   2. Сносим старые страницы (включая legacy-ключ).
     *   3. Тянем страницы по 500 и сохраняем каждую СРАЗУ. Если сеть
     *      упадёт на середине — уже сохранённые страницы останутся,
     *      но version не запишется, и следующий вызов начнёт заново.
     *   4. По завершении записываем version/total.
     */
    private static boolean downloadStagedCache(Context ctx, String fingerprint) {
        try {
            // 1. Meta-only проверка
            JSONObject meta = Server.get(
                    "/api/questions/cache?fingerprint=" + fingerprint + "&meta_only=1");
            String serverVersion = meta.optString("version", "");
            int serverTotal = meta.optInt("total", 0);

            String localVersion = prefs(ctx).getString(KEY_VERSION, "");
            if (serverVersion.length() > 0
                    && serverVersion.equals(localVersion)
                    && hasQuestions(ctx)) {
                // Всё актуально — ничего качать не нужно.
                return true;
            }
            if (serverTotal == 0) {
                // На сервере нет вопросов — чистим локальный кэш.
                wipeAllPages(ctx);
                return true;
            }

            // 2. Сносим старое перед закачкой
            wipeAllPages(ctx);

            // 3. Страницы
            int offset = 0;
            int savedPages = 0;
            while (offset < serverTotal) {
                JSONObject resp = Server.get(
                        "/api/questions/cache?fingerprint=" + fingerprint
                                + "&offset=" + offset
                                + "&limit=" + CACHE_PAGE_SIZE);
                JSONArray qs = resp.optJSONArray("questions");
                if (qs == null || qs.length() == 0) break;

                // Сохраняем страницу немедленно: если следующая не дойдёт,
                // уже загруженная часть не потеряется.
                prefs(ctx).edit()
                        .putString(KEY_PAGE_PREFIX + savedPages, qs.toString())
                        .apply();
                savedPages++;
                prefs(ctx).edit().putInt(KEY_PAGES_COUNT, savedPages).apply();

                // next_offset == null превращается в -1 через optInt
                int next = resp.optInt("next_offset", -1);
                if (next < 0) break;
                offset = next;
            }

            // 4. Финализация
            prefs(ctx).edit()
                    .putString(KEY_VERSION, serverVersion)
                    .putInt(KEY_TOTAL, serverTotal)
                    .putLong(KEY_LAST_CACHE_REFRESH, System.currentTimeMillis())
                    .commit();

            invalidateMemoryCache();
            return true;
        } catch (Exception e) {
            // Сеть/сервер отвалились — страницы, которые успели скачаться,
            // уже лежат. version не записан, следующий вызов начнёт заново.
            return false;
        }
    }

    /** Полная очистка страничного кэша (перед перекачкой или при 0 на сервере). */
    private static void wipeAllPages(Context ctx) {
        try {
            SharedPreferences sp = prefs(ctx);
            int old = sp.getInt(KEY_PAGES_COUNT, 0);
            SharedPreferences.Editor ed = sp.edit();
            for (int i = 0; i < old; i++) ed.remove(KEY_PAGE_PREFIX + i);
            ed.remove(KEY_QS_CACHE_LEGACY);   // legacy
            ed.putInt(KEY_PAGES_COUNT, 0);
            ed.remove(KEY_VERSION);
            ed.commit();
            invalidateMemoryCache();
        } catch (Exception e) { }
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