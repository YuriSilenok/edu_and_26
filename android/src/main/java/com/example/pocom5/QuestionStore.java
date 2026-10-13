package com.example.pocom5;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Офлайн-кэш вопросов (максимум 200) и локальные веса.
 *
 * АРХИТЕКТУРА:
 *   - Клиент — единственный источник правды по таймеру и по весам.
 *   - Сервер хранит только веса, которые ему присылает клиент.
 *   - Кэш пополняется пачками по 10 вопросов: /api/questions/batch.
 *   - В кэше не больше 200 вопросов; за один запуск приложения клиент
 *     делает не более одной успешной пачки, чтобы не заваливать сервер
 *     двадцатью запросами подряд.
 *
 * КЛЮЧИ (SharedPreferences "offline_cache"):
 *   "questions_cache"          — JSON-массив вопросов (до 200)
 *   "topup_next_id"            — long, id, с которого начинать следующий запрос
 *   "topup_last_id"            — long, устаревший ключ (для миграции)
 *   "question_weights"         — {qid: weight}, локальные веса
 *   "question_weights_dirty"   — [qid, ...], изменённые локально
 *   "weights_pushed_for"       — для какого unlockUntil уже пушили
 *   "shown_question_ids"       — {id: last_shown_ms}, правило 1 час
 *   "fingerprint"              — отпечаток устройства
 */
public class QuestionStore {

    private static final String PREFS_OFFLINE = "offline_cache";

    private static final String KEY_CACHE = "questions_cache";
    private static final String KEY_LAST_LOADED_ID = "topup_last_id";   // старый, для миграции
    private static final String KEY_NEXT_LOAD_ID = "topup_next_id";     // новый

    private static final String KEY_WEIGHTS = "question_weights";
    private static final String KEY_WEIGHTS_DIRTY = "question_weights_dirty";
    private static final String KEY_WEIGHTS_PUSHED_FOR = "weights_pushed_for";

    private static final String KEY_SHOWN_IDS = "shown_question_ids";
    private static final String KEY_FINGERPRINT = "fingerprint";

    private static final long HOUR_MS = 1L * 3600L * 1000L;
    private static final int DEFAULT_WEIGHT = 5;
    private static final int MIN_WEIGHT = 1;
    private static final int MAX_WEIGHT = 1000;

    private static final int MAX_CACHE_SIZE = 200;
    private static final int QUESTIONS_PER_REQUEST = 10;
    private static final int MAX_GAP_ATTEMPTS = 10;

    private static volatile JSONArray sMemoryCache = null;
    private static final Object sCacheLock = new Object();

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(PREFS_OFFLINE, Context.MODE_PRIVATE);
    }

    // ==================================================================
    // Кэш вопросов (один массив до 200)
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
        try {
            String s = prefs(ctx).getString(KEY_CACHE, "");
            if (s != null && s.length() > 0) return new JSONArray(s);
        } catch (Exception e) { }
        return new JSONArray();
    }

    private static void saveCache(Context ctx, JSONArray arr) {
        try {
            prefs(ctx).edit().putString(KEY_CACHE, arr.toString()).apply();
            invalidateMemoryCache();
        } catch (Exception e) { }
    }

    private static void invalidateMemoryCache() {
        synchronized (sCacheLock) { sMemoryCache = null; }
    }

    public static boolean hasQuestions(Context ctx) {
        try { return loadCache(ctx).length() > 0; }
        catch (Exception e) { return false; }
    }

    public static int getCachedCount(Context ctx) {
        try { return loadCache(ctx).length(); }
        catch (Exception e) { return 0; }
    }

    public static long getNextLoadId(Context ctx) {
        SharedPreferences sp = prefs(ctx);
        if (sp.contains(KEY_NEXT_LOAD_ID)) {
            return sp.getLong(KEY_NEXT_LOAD_ID, 0L);
        }
        // Миграция со старого формата: там хранился «последний загруженный id»,
        // а нам нужен «id, с которого начинать следующий запрос» — то есть +1.
        if (sp.contains(KEY_LAST_LOADED_ID)) {
            long last = sp.getLong(KEY_LAST_LOADED_ID, 0L);
            long next = last + 1;
            sp.edit().putLong(KEY_NEXT_LOAD_ID, next).apply();
            return next;
        }
        return 0L;
    }

    private static void setNextLoadId(Context ctx, long id) {
        try { prefs(ctx).edit().putLong(KEY_NEXT_LOAD_ID, id).apply(); }
        catch (Exception e) { }
    }

    private static boolean appendToCache(Context ctx, JSONObject q) {
        try {
            JSONArray cache = loadCache(ctx);
            if (cache.length() >= MAX_CACHE_SIZE) return false;
            int newId = q.optInt("question_id", 0);
            for (int i = 0; i < cache.length(); i++) {
                JSONObject existing = cache.optJSONObject(i);
                if (existing != null && existing.optInt("question_id", 0) == newId) {
                    return false;   // уже есть — не дублируем
                }
            }
            cache.put(q);
            saveCache(ctx, cache);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Пополняет кэш РОВНО ОДНОЙ успешной пачкой за запуск приложения.
     *
     * Алгоритм:
     *   1. Запрашиваем у сервера максимальный id доступного вопроса (max_id).
     *   2. Если наш локальный курсор next_from_id > max_id — качать нечего.
     *   3. Просим пачку в QUESTIONS_PER_REQUEST вопросов начиная с курсора.
     *   4. Если пачка непустая — добавляем в кэш, обновляем курсор и
     *      ОСТАНАВЛИВАЕМСЯ. Дальше — только при следующем запуске.
     *   5. Если пачка пустая (пропуски в id) — сдвигаем курсор по подсказке
     *      сервера и пробуем снова, но не более MAX_GAP_ATTEMPTS раз.
     */
    public static void topUpQuestionCache(Context ctx, String fingerprint) {
        if (fingerprint == null || fingerprint.length() == 0) return;
        if (!Server.isNetworkAvailable(ctx)) return;
        if (getCachedCount(ctx) >= MAX_CACHE_SIZE) return;

        // 1. Верхняя граница.
        long maxId;
        try {
            JSONObject maxResp = Server.get(
                    "/api/questions/max_id?fingerprint=" + fingerprint);
            maxId = maxResp.optLong("max_id", 0);
        } catch (Exception e) {
            return;   // сеть/сервер недоступны — попробуем при следующем запуске
        }

        // 2. Ничего нового после нашего курсора.
        if (maxId <= 0) return;
        if (getNextLoadId(ctx) > maxId) return;

        // 3–5. Одна успешная пачка.
        for (int attempt = 0; attempt < MAX_GAP_ATTEMPTS; attempt++) {
            if (getCachedCount(ctx) >= MAX_CACHE_SIZE) return;
            if (!Server.isNetworkAvailable(ctx)) return;

            long askFrom = getNextLoadId(ctx);
            if (askFrom > maxId) return;

            JSONObject resp;
            try {
                resp = Server.get(
                        "/api/questions/batch?fingerprint=" + fingerprint
                                + "&from_id=" + askFrom
                                + "&count=" + QUESTIONS_PER_REQUEST);
            } catch (Exception e) {
                return;
            }

            JSONArray arr = resp.optJSONArray("questions");
            if (arr != null && arr.length() > 0) {
                long lastId = askFrom;
                for (int j = 0; j < arr.length(); j++) {
                    JSONObject q = arr.optJSONObject(j);
                    if (q == null) continue;
                    long id = q.optLong("question_id", 0);
                    if (id > lastId) lastId = id;
                    if (appendToCache(ctx, q)) {
                        int w = q.optInt("weight", DEFAULT_WEIGHT);
                        if (w != DEFAULT_WEIGHT) {
                            saveServerWeight(ctx, (int) id, w);
                        }
                    }
                }
                long nextFromId = resp.optLong("next_from_id", lastId + 1);
                setNextLoadId(ctx, nextFromId);
                return;   // ← успех: одна пачка за запуск, выходим
            }

            // Пачка пуста. Сдвигаемся по подсказке сервера либо на +count.
            long hint = resp.optLong("next_from_id", 0);
            if (hint <= askFrom) hint = askFrom + QUESTIONS_PER_REQUEST;
            if (hint > maxId) return;
            setNextLoadId(ctx, hint);
        }
    }

    /** Совместимость со старым API: теперь это просто догрузка. */
    public static boolean refreshQuestionCache(Context ctx, String fingerprint) {
        topUpQuestionCache(ctx, fingerprint);
        return true;
    }

    /** Совместимость со старым API: теперь это просто догрузка. */
    public static boolean refreshQuestionCacheNow(Context ctx, String fingerprint) {
        topUpQuestionCache(ctx, fingerprint);
        return true;
    }

    // ==================================================================
    // Локальные веса
    // ==================================================================

    private static JSONObject loadWeightsMap(Context ctx) {
        try { return new JSONObject(prefs(ctx).getString(KEY_WEIGHTS, "{}")); }
        catch (Exception e) { return new JSONObject(); }
    }

    private static void saveWeightsMap(Context ctx, JSONObject map) {
        try { prefs(ctx).edit().putString(KEY_WEIGHTS, map.toString()).apply(); }
        catch (Exception e) { }
    }

    private static java.util.Set<String> loadDirtySet(Context ctx) {
        java.util.Set<String> s = new java.util.HashSet<String>();
        try {
            JSONArray arr = new JSONArray(prefs(ctx).getString(KEY_WEIGHTS_DIRTY, "[]"));
            for (int i = 0; i < arr.length(); i++) s.add(String.valueOf(arr.optInt(i)));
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

    public static int getLocalWeight(Context ctx, int questionId) {
        try {
            JSONObject map = loadWeightsMap(ctx);
            if (map.has(String.valueOf(questionId))) {
                return Math.max(MIN_WEIGHT,
                        map.optInt(String.valueOf(questionId), DEFAULT_WEIGHT));
            }
        } catch (Exception e) { }
        return DEFAULT_WEIGHT;
    }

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
     * Сохранить вес, полученный с сервера, БЕЗ пометки dirty.
     * Используется при догрузке вопросов: сервер уже знает про этот вес.
     * Если локально вес уже правился (dirty) — не перезаписываем.
     * Дефолтный вес не сохраняем, чтобы не раздувать карту.
     */
    private static synchronized void saveServerWeight(Context ctx, int questionId, int weight) {
        try {
            int w = Math.min(Math.max(weight, MIN_WEIGHT), MAX_WEIGHT);
            if (w == DEFAULT_WEIGHT) return;
            java.util.Set<String> dirty = loadDirtySet(ctx);
            if (dirty.contains(String.valueOf(questionId))) return;
            JSONObject map = loadWeightsMap(ctx);
            map.put(String.valueOf(questionId), w);
            saveWeightsMap(ctx, map);
        } catch (Exception e) { }
    }

    public static int applyAnswerToLocalWeight(Context ctx, int questionId, boolean correct) {
        int old = getLocalWeight(ctx, questionId);
        int w = correct ? Math.max(MIN_WEIGHT, old - 1) : Math.min(MAX_WEIGHT, old + 1);
        setLocalWeight(ctx, questionId, w);
        return w;
    }

    public static int rewardMinutes(Context ctx, JSONObject q) {
        if (q == null) return 0;
        int qid = q.optInt("question_id", 0);
        if (qid > 0) return Math.max(1, getLocalWeight(ctx, qid));
        if (q.has("minutes")) return Math.max(1, q.optInt("minutes", 1));
        int w = (int) Math.round(q.optDouble("weight", DEFAULT_WEIGHT));
        return Math.max(1, w);
    }

    public static int rewardMinutes(JSONObject q) {
        if (q == null) return 0;
        if (q.has("minutes")) return Math.max(1, q.optInt("minutes", 1));
        int w = (int) Math.round(q.optDouble("weight", DEFAULT_WEIGHT));
        return Math.max(1, w);
    }

    // ==================================================================
    // Отправка весов на сервер
    // ==================================================================

    /** Отправить на сервер ТОЛЬКО те веса, что изменились локально
     *  и ещё не были отправлены. После успеха очищаем dirty-множество. */
    public static boolean pushWeightsNow(Context ctx, String fingerprint) {
        if (fingerprint == null || fingerprint.length() == 0) return false;
        try {
            java.util.Set<String> dirty = loadDirtySet(ctx);
            if (dirty.isEmpty()) return true;   // нечего отправлять

            JSONObject local = loadWeightsMap(ctx);
            JSONObject payload = new JSONObject();
            for (String key : dirty) {
                if (local.has(key)) {
                    payload.put(key, local.optInt(key, DEFAULT_WEIGHT));
                }
            }
            if (payload.length() == 0) {
                // Ничего валидного в dirty нет — просто чистим.
                saveDirtySet(ctx, new java.util.HashSet<String>());
                return true;
            }

            JSONObject body = new JSONObject();
            body.put("fingerprint", fingerprint);
            body.put("weights", payload);
            Server.post("/api/weights", body);
            saveDirtySet(ctx, new java.util.HashSet<String>());
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    public static void maybePushWeightsOnZero(Context ctx) {
        try {
            long until = AccessState.getUnlockUntil(ctx);
            long now = System.currentTimeMillis();
            if (until > now) {
                prefs(ctx).edit().remove(KEY_WEIGHTS_PUSHED_FOR).apply();
                return;
            }
            long lastPushedFor = prefs(ctx).getLong(KEY_WEIGHTS_PUSHED_FOR, Long.MIN_VALUE);
            if (lastPushedFor == until) return;
            prefs(ctx).edit().putLong(KEY_WEIGHTS_PUSHED_FOR, until).commit();

            final String fp = getFingerprint(ctx);
            if (fp.length() == 0) return;
            final Context appCtx = ctx.getApplicationContext();
            new Thread(new Runnable() {
                public void run() { pushWeightsNow(appCtx, fp); }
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
    // Правило «не чаще раза в час» и выбор вопроса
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
     * Выбор следующего вопроса:
     *   1. Убираем показанные менее 1 часа назад.
     *   2. Определяем максимальный локальный вес среди оставшихся.
     *   3. Оставляем только вопросы с этим максимальным весом.
     *   4. Сортируем их по question_id по возрастанию.
     *   5. Берём первые 20 (или меньше, если их меньше).
     *   6. Случайно выбираем один из этой двадцатки.
     *   7. Помечаем как показанный.
     */
    public static JSONObject pickNext(Context ctx) {
        try {
            JSONArray cache = loadCache(ctx);
            if (cache.length() == 0) return null;

            final java.util.Map<String, Long> shown = loadShownMap(ctx);
            long now = System.currentTimeMillis();

            // 1. Кандидаты: не показывались ни разу или показывались >= 1 часа назад.
            java.util.List<JSONObject> candidates = new java.util.ArrayList<JSONObject>();
            for (int i = 0; i < cache.length(); i++) {
                JSONObject q = cache.optJSONObject(i);
                if (q == null) continue;
                String qid = String.valueOf(q.optInt("question_id"));
                Long last = shown.get(qid);
                if (last == null || (now - last) >= HOUR_MS) candidates.add(q);
            }
            if (candidates.isEmpty()) return null;

            JSONObject weightsMap = loadWeightsMap(ctx);

            // 2. Максимальный вес среди кандидатов.
            int maxWeight = Integer.MIN_VALUE;
            for (int i = 0; i < candidates.size(); i++) {
                JSONObject q = candidates.get(i);
                int qid = q.optInt("question_id", 0);
                int w = DEFAULT_WEIGHT;
                String key = String.valueOf(qid);
                if (weightsMap.has(key)) {
                    w = Math.max(MIN_WEIGHT, weightsMap.optInt(key, DEFAULT_WEIGHT));
                }
                if (w > maxWeight) maxWeight = w;
            }

            // 3. Оставляем только вопросы с максимальным весом.
            java.util.List<JSONObject> top = new java.util.ArrayList<JSONObject>();
            for (int i = 0; i < candidates.size(); i++) {
                JSONObject q = candidates.get(i);
                int qid = q.optInt("question_id", 0);
                int w = DEFAULT_WEIGHT;
                String key = String.valueOf(qid);
                if (weightsMap.has(key)) {
                    w = Math.max(MIN_WEIGHT, weightsMap.optInt(key, DEFAULT_WEIGHT));
                }
                if (w == maxWeight) top.add(q);
            }
            if (top.isEmpty()) return null;

            // 4. Сортировка по question_id возрастанию.
            java.util.Collections.sort(top, new java.util.Comparator<JSONObject>() {
                @Override
                public int compare(JSONObject a, JSONObject b) {
                    return Integer.compare(
                            a.optInt("question_id", 0),
                            b.optInt("question_id", 0));
                }
            });

            // 5. Первые 20 (или все, если их меньше).
            int limit = Math.min(20, top.size());
            java.util.List<JSONObject> pool = top.subList(0, limit);

            // 6. Случайный выбор из двадцатки.
            int idx = (int) (Math.random() * pool.size());
            JSONObject best = pool.get(idx);

            // 7. Помечаем как показанный.
            markQuestionShown(ctx, best.optInt("question_id"));
            return best;
        } catch (Exception e) {
            return null;
        }
    }

    public static long earliestAvailableMs(Context ctx) {
        try {
            java.util.Map<String, Long> shown = loadShownMap(ctx);
            if (shown.isEmpty()) return 0;
            long min = Long.MAX_VALUE;
            for (Long t : shown.values()) {
                if (t == null || t <= 0) continue;
                long ready = t + HOUR_MS;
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