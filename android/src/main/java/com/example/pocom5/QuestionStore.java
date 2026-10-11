package com.example.pocom5;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Офлайн-кэш вопросов и локальные веса.
 *
 * АРХИТЕКТУРА:
 *   - Клиент — единственный источник правды по таймеру и по весам.
 *   - Сервер хранит только веса, которые ему присылает клиент, и отдаёт
 *     их обратно, если у клиента их нет.
 *   - Ничего, влияющего на таймер, сервер не возвращает.
 *
 * КЛЮЧИ (SharedPreferences "offline_cache"):
 *   "questions_cache_pages"    — int, сколько страниц сохранено
 *   "questions_cache_page_N"   — JSON-массив вопросов N-й страницы
 *   "questions_cache_version"  — версия кэша с сервера (total:max_id)
 *   "questions_cache_total"    — сколько всего вопросов на сервере
 *   "questions_cache"          — legacy монолитный ключ (миграция)
 *
 *   "question_weights"         — {qid: weight}, локальные веса
 *   "question_weights_dirty"   — [qid, ...], изменённые локально, но не отправленные
 *   "weights_pushed_for"       — для какого значения unlockUntil уже пушили
 *
 *   "shown_question_ids"       — {id: last_shown_ms}, 24ч-правило
 *   "local_unlock_until"       — таймер доступа (только клиент его пишет)
 *   "fingerprint"              — отпечаток устройства
 */
public class QuestionStore {

    private static final String PREFS_OFFLINE = "offline_cache";

    private static final String KEY_PAGES_COUNT = "questions_cache_pages";
    private static final String KEY_PAGE_PREFIX = "questions_cache_page_";
    private static final String KEY_VERSION = "questions_cache_version";
    private static final String KEY_TOTAL = "questions_cache_total";
    private static final String KEY_QS_CACHE_LEGACY = "questions_cache";

    private static final String KEY_WEIGHTS = "question_weights";
    private static final String KEY_WEIGHTS_DIRTY = "question_weights_dirty";
    private static final String KEY_WEIGHTS_PUSHED_FOR = "weights_pushed_for";

    private static final String KEY_SHOWN_IDS = "shown_question_ids";
    private static final String KEY_FINGERPRINT = "fingerprint";

    private static final long H24_MS = 24L * 3600L * 1000L;
    private static final int DEFAULT_WEIGHT = 5;
    private static final int MIN_WEIGHT = 1;
    private static final int MAX_WEIGHT = 1000;

    // Размер страницы кэша.
    private static final int CACHE_PAGE_SIZE = 500;

    // In-memory кэш.
    private static volatile JSONArray sMemoryCache = null;
    private static final Object sCacheLock = new Object();

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(PREFS_OFFLINE, Context.MODE_PRIVATE);
    }

    // ==================================================================
    // Локальные веса
    // ==================================================================

    private static JSONObject loadWeightsMap(Context ctx) {
        try {
            return new JSONObject(prefs(ctx).getString(KEY_WEIGHTS, "{}"));
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    private static void saveWeightsMap(Context ctx, JSONObject map) {
        try {
            prefs(ctx).edit().putString(KEY_WEIGHTS, map.toString()).apply();
        } catch (Exception e) { }
    }

    private static java.util.Set<String> loadDirtySet(Context ctx) {
        java.util.Set<String> s = new java.util.HashSet<String>();
        try {
            JSONArray arr = new JSONArray(prefs(ctx).getString(KEY_WEIGHTS_DIRTY, "[]"));
            for (int i = 0; i < arr.length(); i++) {
                s.add(String.valueOf(arr.optInt(i)));
            }
        } catch (Exception e) { }
        return s;
    }

    private static void saveDirtySet(Context ctx, java.util.Set<String> dirty) {
        try {
            JSONArray arr = new JSONArray();
            for (String k : dirty) arr.put(Integer.parseInt(k));
            prefs(ctx).edit().putString(KEY_WEIGHTS_DIRTY, arr.toString()).apply();
        } catch (Exception e) { }
    }

    /** Текущий локальный вес вопроса. Если не знаем — DEFAULT_WEIGHT. */
    public static int getLocalWeight(Context ctx, int questionId) {
        try {
            JSONObject map = loadWeightsMap(ctx);
            if (map.has(String.valueOf(questionId))) {
                return Math.max(MIN_WEIGHT, map.optInt(String.valueOf(questionId), DEFAULT_WEIGHT));
            }
        } catch (Exception e) { }
        return DEFAULT_WEIGHT;
    }

    /** Установить локальный вес и пометить как dirty. */
    public static synchronized void setLocalWeight(Context ctx, int questionId, int weight) {
        try {
            int w = Math.min(Math.max(weight, MIN_WEIGHT), MAX_WEIGHT);
            JSONObject map = loadWeightsMap(ctx);
            map.put(String.valueOf(questionId), w);
            saveWeightsMap(ctx, map);

            java.util.Set<String> dirty = loadDirtySet(ctx);
            dirty.add(String.valueOf(questionId));
            saveDirtySet(ctx, dirty);
        } catch (Exception e) { }
    }

    /**
     * Правильный ответ → вес −1 (но не меньше MIN_WEIGHT).
     * Ошибка          → вес +1 (но не больше MAX_WEIGHT).
     * Возвращает новый вес.
     */
    public static int applyAnswerToLocalWeight(Context ctx, int questionId, boolean correct) {
        int old = getLocalWeight(ctx, questionId);
        int w = correct
                ? Math.max(MIN_WEIGHT, old - 1)
                : Math.min(MAX_WEIGHT, old + 1);
        setLocalWeight(ctx, questionId, w);
        return w;
    }

    /** Сколько минут даст верный ответ на вопрос (используя локальный вес). */
    public static int rewardMinutes(Context ctx, JSONObject q) {
        if (q == null) return 0;
        int qid = q.optInt("question_id", 0);
        if (qid > 0) {
            return Math.max(1, getLocalWeight(ctx, qid));
        }
        // fallback: пытаемся взять из самого JSON
        if (q.has("minutes")) return Math.max(1, q.optInt("minutes", 1));
        int w = (int) Math.round(q.optDouble("weight", DEFAULT_WEIGHT));
        return Math.max(1, w);
    }

    /** Старый API — оставлен для совместимости; предпочитайте rewardMinutes(ctx, q). */
    public static int rewardMinutes(JSONObject q) {
        if (q == null) return 0;
        if (q.has("minutes")) return Math.max(1, q.optInt("minutes", 1));
        int w = (int) Math.round(q.optDouble("weight", DEFAULT_WEIGHT));
        return Math.max(1, w);
    }

    // ==================================================================
    // Отправка весов на сервер
    // ==================================================================

    /** Отправить ПОЛНУЮ карту локальных весов на сервер. */
    public static boolean pushWeightsNow(Context ctx, String fingerprint) {
        if (fingerprint == null || fingerprint.length() == 0) return false;
        try {
            JSONObject local = loadWeightsMap(ctx);
            if (local.length() == 0) return true;   // нечего отправлять
            JSONObject body = new JSONObject();
            body.put("fingerprint", fingerprint);
            body.put("weights", local);
            Server.post("/api/weights", body);
            // Успешно отправили — очищаем dirty.
            saveDirtySet(ctx, new java.util.HashSet<String>());
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Вызывается регулярно (раз в секунду из MainActivity, раз в ~45с из
     * MonitorService). Если таймер дошёл до нуля И для этого значения
     * unlockUntil мы ещё не отправляли — отправляем веса в фоне.
     *
     * Логика защиты от повторной отправки:
     *   - при unlockUntil > now (таймер идёт) ключ weights_pushed_for стирается;
     *   - при unlockUntil <= now и lastPushedFor != unlockUntil — отправляем
     *     и запоминаем unlockUntil в weights_pushed_for.
     */
    public static void maybePushWeightsOnZero(Context ctx) {
        try {
            long until = AccessState.getUnlockUntil(ctx);
            long now = System.currentTimeMillis();

            if (until > now) {
                // Таймер идёт — «заряжаем» на следующее срабатывание.
                prefs(ctx).edit().remove(KEY_WEIGHTS_PUSHED_FOR).apply();
                return;
            }

            long lastPushedFor = prefs(ctx).getLong(KEY_WEIGHTS_PUSHED_FOR, Long.MIN_VALUE);
            if (lastPushedFor == until) return;   // уже отправляли для этого значения

            // Помечаем до отправки, чтобы избежать гонки.
            prefs(ctx).edit().putLong(KEY_WEIGHTS_PUSHED_FOR, until).commit();

            final String fp = getFingerprint(ctx);
            if (fp.length() == 0) return;
            final Context appCtx = ctx.getApplicationContext();
            new Thread(new Runnable() {
                public void run() {
                    pushWeightsNow(appCtx, fp);
                }
            }).start();
        } catch (Exception e) { }
    }

    // ==================================================================
    // Отпечаток устройства
    // ==================================================================

    public static String getFingerprint(Context ctx) {
        try { return prefs(ctx).getString(KEY_FINGERPRINT, ""); }
        catch (Exception e) { return ""; }
    }

    public static void setFingerprint(Context ctx, String fp) {
        try { prefs(ctx).edit().putString(KEY_FINGERPRINT, fp == null ? "" : fp).commit(); }
        catch (Exception e) { }
    }

    // ==================================================================
    // Кэш вопросов (сборка/чтение)
    // ==================================================================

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
            String legacy = sp.getString(KEY_QS_CACHE_LEGACY, "");
            if (legacy != null && legacy.length() > 0) {
                try { return new JSONArray(legacy); }
                catch (Exception e) { return result; }
            }
        } catch (Exception e) { }
        return result;
    }

    private static void invalidateMemoryCache() {
        synchronized (sCacheLock) { sMemoryCache = null; }
    }

    public static boolean hasQuestions(Context ctx) {
        try {
            SharedPreferences sp = prefs(ctx);
            if (sp.getInt(KEY_PAGES_COUNT, 0) > 0) return true;
            String legacy = sp.getString(KEY_QS_CACHE_LEGACY, "");
            return legacy != null && legacy.length() > 0;
        } catch (Exception e) { return false; }
    }

    // ==================================================================
    // 24ч-правило и выбор вопроса
    // ==================================================================

    private static void markQuestionShown(Context ctx, int questionId) {
        try {
            JSONObject o = new JSONObject(prefs(ctx).getString(KEY_SHOWN_IDS, "{}"));
            o.put(String.valueOf(questionId), System.currentTimeMillis());
            prefs(ctx).edit().putString(KEY_SHOWN_IDS, o.toString()).commit();
        } catch (Exception e) { }
    }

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
     * Выбор следующего вопроса из кэша:
     *   1. Убираем показанные <24ч.
     *   2. Среди оставшихся находим максимальный вес (локальный!).
     *   3. Оставляем вопросы с этим весом.
     *   4. Случайный выбор среди них.
     *   5. Помечаем как показанный.
     * Если после шага 1 ничего нет — null.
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
                JSONObject q = candidates.get(i);
                int w = getLocalWeight(ctx, q.optInt("question_id"));
                if (w > maxWeight) maxWeight = w;
            }
            java.util.List<JSONObject> top = new java.util.ArrayList<JSONObject>();
            for (int i = 0; i < candidates.size(); i++) {
                JSONObject q = candidates.get(i);
                int w = getLocalWeight(ctx, q.optInt("question_id"));
                if (w == maxWeight) top.add(q);
            }
            JSONObject best = top.get((int) (Math.random() * top.size()));
            markQuestionShown(ctx, best.optInt("question_id"));
            return best;
        } catch (Exception e) {
            return null;
        }
    }

    /** Момент, когда ближайший вопрос снова станет доступен (0 — если нет данных). */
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

    // ==================================================================
    // Обновление кэша вопросов
    // ==================================================================

    public static boolean refreshQuestionCache(Context ctx, String fingerprint) {
        if (fingerprint == null || fingerprint.length() == 0) return false;
        return downloadStagedCache(ctx, fingerprint);
    }

    public static boolean refreshQuestionCacheNow(Context ctx, String fingerprint) {
        if (fingerprint == null || fingerprint.length() == 0) return false;
        return downloadStagedCache(ctx, fingerprint);
    }

    /**
     * Постраничное скачивание кэша + подмешивание серверных весов.
     *
     * Мерж весов: для каждого qid из ответа сервера
     *   - если qid в dirty (локально изменён, но не отправлен) — оставляем локальный;
     *   - иначе — обновляем локальный серверным.
     */
    private static boolean downloadStagedCache(Context ctx, String fingerprint) {
        try {
            JSONObject meta = Server.get(
                    "/api/questions/cache?fingerprint=" + fingerprint + "&meta_only=1");
            String serverVersion = meta.optString("version", "");
            int serverTotal = meta.optInt("total", 0);

            String localVersion = prefs(ctx).getString(KEY_VERSION, "");
            if (serverVersion.length() > 0
                    && serverVersion.equals(localVersion)
                    && hasQuestions(ctx)) {
                return true;
            }
            if (serverTotal == 0) {
                wipeAllPages(ctx);
                return true;
            }

            wipeAllPages(ctx);

            int offset = 0;
            int savedPages = 0;
            java.util.Map<String, Integer> serverWeights = new java.util.HashMap<String, Integer>();
            while (offset < serverTotal) {
                JSONObject resp = Server.get(
                        "/api/questions/cache?fingerprint=" + fingerprint
                                + "&offset=" + offset
                                + "&limit=" + CACHE_PAGE_SIZE);
                JSONArray qs = resp.optJSONArray("questions");
                if (qs == null || qs.length() == 0) break;

                prefs(ctx).edit()
                        .putString(KEY_PAGE_PREFIX + savedPages, qs.toString())
                        .apply();
                savedPages++;
                prefs(ctx).edit().putInt(KEY_PAGES_COUNT, savedPages).apply();

                for (int i = 0; i < qs.length(); i++) {
                    JSONObject q = qs.optJSONObject(i);
                    if (q == null) continue;
                    int qid = q.optInt("question_id", 0);
                    int w = q.optInt("weight", DEFAULT_WEIGHT);
                    if (qid > 0) serverWeights.put(String.valueOf(qid), w);
                }

                int next = resp.optInt("next_offset", -1);
                if (next < 0) break;
                offset = next;
            }

            mergeWeightsFromServer(ctx, serverWeights);

            prefs(ctx).edit()
                    .putString(KEY_VERSION, serverVersion)
                    .putInt(KEY_TOTAL, serverTotal)
                    .commit();

            invalidateMemoryCache();
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static synchronized void mergeWeightsFromServer(
            Context ctx, java.util.Map<String, Integer> serverWeights) {
        try {
            JSONObject local = loadWeightsMap(ctx);
            java.util.Set<String> dirty = loadDirtySet(ctx);
            boolean changed = false;
            for (java.util.Map.Entry<String, Integer> e : serverWeights.entrySet()) {
                if (dirty.contains(e.getKey())) continue;   // локальное изменение важнее
                int incoming = e.getValue();
                if (!local.has(e.getKey())
                        || local.optInt(e.getKey(), DEFAULT_WEIGHT) != incoming) {
                    local.put(e.getKey(), incoming);
                    changed = true;
                }
            }
            if (changed) saveWeightsMap(ctx, local);
        } catch (Exception e) { }
    }

    private static void wipeAllPages(Context ctx) {
        try {
            SharedPreferences sp = prefs(ctx);
            int old = sp.getInt(KEY_PAGES_COUNT, 0);
            SharedPreferences.Editor ed = sp.edit();
            for (int i = 0; i < old; i++) ed.remove(KEY_PAGE_PREFIX + i);
            ed.remove(KEY_QS_CACHE_LEGACY);
            ed.putInt(KEY_PAGES_COUNT, 0);
            ed.remove(KEY_VERSION);
            ed.commit();
            invalidateMemoryCache();
        } catch (Exception e) { }
    }

    // ==================================================================
    // ISO-дата -> миллисекунды
    // ==================================================================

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