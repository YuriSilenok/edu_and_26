package com.example.pocom5;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;


public class QuestionStore {

    private static final String LOG_TAG = "QuestionStore";

    private static final String PREFS_OFFLINE = "offline_cache";
    private static final String KEY_CACHE = "questions_cache";          // файл хранилища
    private static final String KEY_LAST_LOADED_ID = "topup_last_id";
    private static final String KEY_NEXT_LOAD_ID = "topup_next_id";
    private static final String KEY_FINGERPRINT = "fingerprint";        // id ученика/устройства

    private static final long HOUR_MS = 1L * 3600L * 1000L;             // интервал, после которого вопрос снова можно показать
    private static final int DEFAULT_WEIGHT = 5;                        // стандартный вес вопроса
    private static final int MIN_WEIGHT = 0;
    private static final int MAX_WEIGHT = 1000;                         // потолок веса         

    private static final int MAX_CACHE_SIZE = 200;
    private static final int QUESTIONS_PER_REQUEST = 10;
    private static final int MAX_GAP_ATTEMPTS = 10;

    private static volatile JSONArray sMemoryCache = null;
    private static final Object sCacheLock = new Object();
    private static final Object sSyncLock = new Object();

    // Доступ к SharedPreferences офлайн-хранилищу.
    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(PREFS_OFFLINE, Context.MODE_PRIVATE);
    }

    // ==================================================================
    // Кэш
    // ==================================================================

    // Возвращает кэш вопросов (из памяти или с диска).
    public static JSONArray loadCache(Context ctx) {
        JSONArray c = sMemoryCache;
        if (c != null) return c;
        synchronized (sCacheLock) {
            if (sMemoryCache != null) return sMemoryCache;
            sMemoryCache = buildCache(ctx);
            return sMemoryCache;
        }
    }

    // Читает кэш вопросов из SharedPreferences в JSONArray.
    private static JSONArray buildCache(Context ctx) {
        try {
            String s = prefs(ctx).getString(KEY_CACHE, "");
            if (s != null && s.length() > 0) return new JSONArray(s);
        } catch (Exception e) { }
        return new JSONArray();
    }

    // Сохраняет кэш вопросов в SharedPreferences.
    private static void saveCache(Context ctx, JSONArray arr) {
        try {
            prefs(ctx).edit().putString(KEY_CACHE, arr.toString()).apply();
            invalidateMemoryCache();
        } catch (Exception e) { }
    }

    // Сбрасывает in-memory копию кэша.
    private static void invalidateMemoryCache() {
        synchronized (sCacheLock) { sMemoryCache = null; }
    }

    // Есть ли в кэше хотя бы один вопрос.
    public static boolean hasQuestions(Context ctx) {
        try { return loadCache(ctx).length() > 0; }
        catch (Exception e) { return false; }
    }

    // Количество вопросов в кэше.
    public static int getCachedCount(Context ctx) {
        try { return loadCache(ctx).length(); }
        catch (Exception e) { return 0; }
    }

    // Максимальный question_id среди вопросов в кэше.
    private static long getMaxIdInCache(Context ctx) {
        try {
            JSONArray cache = loadCache(ctx);
            long max = 0;
            for (int i = 0; i < cache.length(); i++) {
                JSONObject q = cache.optJSONObject(i);
                if (q == null) continue;
                long id = q.optLong("question_id", 0);
                if (id > max) max = id;
            }
            return max;
        } catch (Exception e) {
            return 0;
        }
    }

    // Следующий id, с которого следует догружать вопросы.
    public static long getNextLoadId(Context ctx) {
        SharedPreferences sp = prefs(ctx);                              // Получаем SharedPreferences хранилища
        long saved = sp.getLong(KEY_NEXT_LOAD_ID, 0L);                  // Читаем сохранённый следующий id (по умолчанию 0)

        if (!sp.contains(KEY_NEXT_LOAD_ID) && sp.contains(KEY_LAST_LOADED_ID)) { // Если NEXT не сохранён, а LAST — сохранён
            long last = sp.getLong(KEY_LAST_LOADED_ID, 0L);            // Читаем последний загруженный id
            saved = last + 1;                                           // Следующий id идёт сразу за последним
            sp.edit().putLong(KEY_NEXT_LOAD_ID, saved).apply();        // Сохраняем его как NEXT
        }

        long maxInCache = getMaxIdInCache(ctx);                         // Максимальный question_id в кэше
        long fromCache = maxInCache > 0 ? maxInCache + 1 : 0;           // Если кэш не пуст — следующий id после максимума

        return Math.max(saved, fromCache);                              // Берём больший из сохранённого и из кэша
    }

    // Сохраняет следующий id для догрузки.
    private static void setNextLoadId(Context ctx, long id) {
        try { prefs(ctx).edit().putLong(KEY_NEXT_LOAD_ID, id).apply(); }
        catch (Exception e) { }
    }

    // Добавляет вопрос в кэш, если его там ещё нет и кэш не заполнен.
    private static boolean appendToCache(Context ctx, JSONObject q) {
        try {
            JSONArray cache = loadCache(ctx);
            if (cache.length() >= MAX_CACHE_SIZE) return false;
            int newId = q.optInt("question_id", 0);
            for (int i = 0; i < cache.length(); i++) {
                JSONObject existing = cache.optJSONObject(i);
                if (existing != null && existing.optInt("question_id", 0) == newId) {
                    return false;
                }
            }
            cache.put(q);
            saveCache(ctx, cache);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    // ==================================================================
    // Вес
    // ==================================================================

    // Текущий вес вопроса (по умолчанию DEFAULT_WEIGHT).
    public static int getQuestionWeight(Context ctx, int questionId) {
        try {
            JSONArray cache = loadCache(ctx);
            for (int i = 0; i < cache.length(); i++) {
                JSONObject q = cache.optJSONObject(i);
                if (q == null) continue;
                if (q.optInt("question_id", 0) == questionId) {
                    int w = q.optInt("weight", DEFAULT_WEIGHT);
                    return Math.max(MIN_WEIGHT, Math.min(MAX_WEIGHT, w));
                }
            }
        } catch (Exception e) { }
        return DEFAULT_WEIGHT;
    }

    // Удаляет вопрос из кэша.
    private static void removeFromCache(Context ctx, int questionId) {
        try {
            JSONArray cache = loadCache(ctx);
            JSONArray fresh = new JSONArray();
            for (int i = 0; i < cache.length(); i++) {
                JSONObject q = cache.optJSONObject(i);
                if (q == null) continue;
                if (q.optInt("question_id", 0) != questionId) fresh.put(q);
            }
            saveCache(ctx, fresh);
        } catch (Exception e) { }
    }

    // Обновляет вес вопроса; при 0 помечает вопрос удалённым.
    public static int updateQuestionWeight(Context ctx, int questionId, int newWeight) {
        try {
            int w = Math.min(MAX_WEIGHT, newWeight);
            JSONArray cache = loadCache(ctx);
            for (int i = 0; i < cache.length(); i++) {
                JSONObject q = cache.optJSONObject(i);
                if (q == null) continue;
                if (q.optInt("question_id", 0) == questionId) {
                    if (w <= 0) {
                        q.put("weight", 0);
                        q.put("minutes", 0);
                        q.put("deleted", true);
                    } else {
                        q.put("weight", w);
                        q.put("minutes", w);
                    }
                    break;
                }
            }
            saveCache(ctx, cache);
            return Math.max(0, w);
        } catch (Exception e) {
            return DEFAULT_WEIGHT;
        }
    }

    // Применяет ответ: верный уменьшает вес на 1, неверный увеличивает.
    public static int applyAnswer(Context ctx, int questionId, boolean correct) {
        int old = getQuestionWeight(ctx, questionId);
        int next;
        if (correct) {
            next = old - 1;
        } else {
            next = Math.min(MAX_WEIGHT, old + 1);
        }
        return updateQuestionWeight(ctx, questionId, Math.max(0, next));
    }

    /**
     * Зафиксировать в JSON-объекте вопроса информацию об ответе:
     * НОВЫЙ токен, время, верно/неверно, вес после ответа, текст ответа
     * ученика. Флаг synced сбрасывается.
     */
    public static void setAnswerFields(Context ctx, int questionId,
                                       boolean correct,
                                       int weightAfter,
                                       String userAnswerText) {
        try {
            JSONArray cache = loadCache(ctx);
            for (int i = 0; i < cache.length(); i++) {
                JSONObject q = cache.optJSONObject(i);
                if (q == null) continue;
                if (q.optInt("question_id", 0) == questionId) {
                    q.put("answer_token", java.util.UUID.randomUUID().toString());
                    q.put("answered_at_ms", System.currentTimeMillis());
                    q.put("answer_correct", correct);
                    q.put("weight_after", weightAfter);
                    q.put("user_answer_text", userAnswerText == null ? "" : userAnswerText);
                    q.put("synced", false);
                    break;
                }
            }
            saveCache(ctx, cache);
        } catch (Exception e) { }
    }

    // Минуты награды за вопрос, вычисляемые из его веса.
    public static int rewardMinutes(Context ctx, JSONObject q) {
        if (q == null) return 0;
        if (q.has("weight")) {
            int w = q.optInt("weight", DEFAULT_WEIGHT);
            return Math.max(1, Math.min(MAX_WEIGHT, w));
        }
        if (q.has("minutes")) return Math.max(1, q.optInt("minutes", 1));
        return DEFAULT_WEIGHT;
    }

    // То же, но без Context — вопрос уже передан.
    public static int rewardMinutes(JSONObject q) {
        if (q == null) return 0;
        if (q.has("weight")) {
            int w = q.optInt("weight", DEFAULT_WEIGHT);
            return Math.max(1, Math.min(MAX_WEIGHT, w));
        }
        if (q.has("minutes")) return Math.max(1, q.optInt("minutes", 1));
        return DEFAULT_WEIGHT;
    }

    // ==================================================================
    // Догрузка кэша
    // ==================================================================

    // Догружает кэш новыми вопросами с сервера порциями.
    public static void topUpQuestionCache(Context ctx, String fingerprint) {
        if (fingerprint == null || fingerprint.length() == 0) return;
        if (!Server.isNetworkAvailable(ctx)) return;
        if (getCachedCount(ctx) >= MAX_CACHE_SIZE) return;

        long maxId;
        try {
            JSONObject maxResp = Server.get(
                    "/api/questions/max_id?fingerprint=" + fingerprint);
            maxId = maxResp.optLong("max_id", 0);
        } catch (Exception e) {
            return;
        }

        if (maxId <= 0) return;
        if (getNextLoadId(ctx) > maxId) return;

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
                    appendToCache(ctx, q);
                }
                long nextFromId = resp.optLong("next_from_id", lastId + 1);
                setNextLoadId(ctx, nextFromId);
                return;
            }

            long hint = resp.optLong("next_from_id", 0);
            if (hint <= askFrom) hint = askFrom + QUESTIONS_PER_REQUEST;
            if (hint > maxId) return;
            setNextLoadId(ctx, hint);
        }
    }

    // Обычное обновление кэша вопросов.
    public static boolean refreshQuestionCache(Context ctx, String fingerprint) {
        topUpQuestionCache(ctx, fingerprint);
        return true;
    }

    // Немедленное обновление кэша вопросов.
    public static boolean refreshQuestionCacheNow(Context ctx, String fingerprint) {
        topUpQuestionCache(ctx, fingerprint);
        return true;
    }

    // ==================================================================
    // Синхронизация ответов
    // ==================================================================

    // Отправляет накопленные ответы ученика на сервер.
    public static boolean pushAnswersNow(Context ctx, String fingerprint) {
        if (fingerprint == null || fingerprint.length() == 0) {
            Log.w(LOG_TAG, "pushAnswersNow: пустой fingerprint — пропускаем");
            return false;
        }

        synchronized (sSyncLock) {
            JSONArray items = new JSONArray();
            java.util.Map<String, Integer> tokenToQid = new java.util.HashMap<String, Integer>();

            try {
                JSONArray cache = loadCache(ctx);
                for (int i = 0; i < cache.length(); i++) {
                    JSONObject q = cache.optJSONObject(i);
                    if (q == null) continue;
                    if (q.optBoolean("synced", false)) continue;
                    if (!q.has("answered_at_ms")) continue;
                    String token = q.optString("answer_token", "");
                    if (token.length() == 0) continue;
                    int qid = q.optInt("question_id", 0);
                    if (qid <= 0) continue;

                    JSONObject it = new JSONObject();
                    it.put("answer_token", token);
                    it.put("question_id", qid);
                    it.put("answer_text", q.optString("user_answer_text", ""));

                    long answeredAtMs = q.optLong("answered_at_ms", 0);
                    if (answeredAtMs > 0) {
                        it.put("answered_at_ms", answeredAtMs);
                    }

                    // weight_after — то, что клиент уже выставил у себя.
                    // Сервер выставит ровно это значение, чтобы не разойтись.
                    if (q.has("weight_after")) {
                        it.put("weight_after", q.optInt("weight_after", DEFAULT_WEIGHT));
                    }

                    items.put(it);
                    tokenToQid.put(token, qid);
                }
            } catch (Exception e) {
                Log.e(LOG_TAG, "pushAnswersNow: сбор items упал", e);
                return false;
            }

            if (items.length() == 0) {
                Log.i(LOG_TAG, "pushAnswersNow: нечего отправлять (items=0)");
                cleanupSyncedDeleted(ctx);
                return true;
            }

            JSONObject body = new JSONObject();
            try {
                body.put("fingerprint", fingerprint);
                body.put("items", items);
            } catch (Exception e) {
                Log.e(LOG_TAG, "pushAnswersNow: тело не собралось", e);
                return false;
            }

            Log.i(LOG_TAG, "pushAnswersNow: POST /api/questions/sync, items="
                    + items.length() + ", fp=" + fingerprint.substring(0, 8));

            JSONObject resp;
            try {
                resp = Server.post("/api/questions/sync", body);
            } catch (Exception e) {
                Log.e(LOG_TAG, "pushAnswersNow: POST упал: " + e.getMessage());
                return false;
            }

            try {
                JSONArray results = resp.optJSONArray("results");
                if (results != null) {
                    JSONArray cache = loadCache(ctx);
                    for (int i = 0; i < results.length(); i++) {
                        JSONObject r = results.optJSONObject(i);
                        if (r == null) continue;
                        String token = r.optString("answer_token", "");
                        String status = r.optString("status", "");
                        if (token.length() == 0) continue;
                        Integer qidObj = tokenToQid.get(token);
                        if (qidObj == null) continue;
                        int qid = qidObj;

                        // synced=true ТОЛЬКО при "applied". Если сервер вернул
                        // "skipped" — оставляем synced=false, попробуем снова.
                        boolean applied = "applied".equals(status);

                        if (applied) {
                            for (int j = 0; j < cache.length(); j++) {
                                JSONObject q = cache.optJSONObject(j);
                                if (q == null) continue;
                                if (q.optInt("question_id", 0) == qid) {
                                    q.put("synced", true);
                                    break;
                                }
                            }
                        }
                        Log.i(LOG_TAG, "sync result: token=" + token.substring(0, 8)
                                + " status=" + status
                                + " new_weight=" + r.optInt("new_weight", -1)
                                + " applied=" + applied);
                    }
                    saveCache(ctx, cache);
                }
                cleanupSyncedDeleted(ctx);
                Log.i(LOG_TAG, "pushAnswersNow: успех, ответов обработано="
                        + (results == null ? 0 : results.length()));
                return true;
            } catch (Exception e) {
                Log.e(LOG_TAG, "pushAnswersNow: разбор ответа упал", e);
                return false;
            }
        }
    }

    // Удаляет из кэша вопросы, уже синхронизированные и помеченные удалёнными.
    public static void cleanupSyncedDeleted(Context ctx) {
        try {
            JSONArray cache = loadCache(ctx);
            JSONArray fresh = new JSONArray();
            boolean changed = false;
            for (int i = 0; i < cache.length(); i++) {
                JSONObject q = cache.optJSONObject(i);
                if (q == null) continue;
                boolean del = q.optBoolean("deleted", false);
                boolean sync = q.optBoolean("synced", false);
                if (del && sync) {
                    changed = true;
                    continue;
                }
                fresh.put(q);
            }
            if (changed) saveCache(ctx, fresh);
        } catch (Exception e) { }
    }

    // Отправляет ответы в фоновом потоке, не блокируя UI.
    public static void pushAnswersInBackground(final Context ctx, final String fingerprint) {
        if (fingerprint == null || fingerprint.length() == 0) {
            Log.w(LOG_TAG, "pushAnswersInBackground: пустой fingerprint — пропускаем");
            return;
        }
        Log.i(LOG_TAG, "pushAnswersInBackground: запускаем поток, fp="
                + fingerprint.substring(0, 8));
        final Context appCtx = ctx.getApplicationContext();
        new Thread(new Runnable() {
            public void run() {
                try {
                    pushAnswersNow(appCtx, fingerprint);
                } catch (Exception e) {
                    Log.e(LOG_TAG, "pushAnswersInBackground: поток упал", e);
                }
            }
        }).start();
    }

    // ==================================================================
    // Подтягивание весов с сервера для уже лежащих в кэше вопросов
    // ==================================================================

    /**
     * Перечитать веса для ВСЕХ вопросов, лежащих в локальном кэше.
     * Вызывается при старте приложения (и, при желании, периодически).
     *
     * Зачем: вопросы попадают в кэш один раз — с теми весами, что были
     * на сервере в тот момент. Если вес потом изменился (админ поправил
     * в /admin/game/deviceweight/, другое устройство с тем же fingerprint
     * ответило), текущий клиент об этом не узнает. Этот метод читает
     * актуальные значения через GET /api/weights и записывает их в JSON.
     *
     * ВАЖНО: записи с synced=false НЕ трогаем — там ответы, ещё не
     * улетевшие на сервер, и их weight_after должен остаться прежним,
     * чтобы сервер применил именно его.
     */
    public static void refreshWeightsFromServer(Context ctx, String fingerprint) {
        if (fingerprint == null || fingerprint.length() == 0) return;
        if (!Server.isNetworkAvailable(ctx)) return;

        JSONArray cache = loadCache(ctx);
        if (cache.length() == 0) return;

        // Собираем id всех вопросов, у которых нет несинхронизированного
        // ответа. Их веса безопасно перезаписать серверными.
        StringBuilder ids = new StringBuilder();
        int count = 0;
        try {
            for (int i = 0; i < cache.length(); i++) {
                JSONObject q = cache.optJSONObject(i);
                if (q == null) continue;
                if (!q.optBoolean("synced", false) && q.has("answered_at_ms")) {
                    continue;   // есть несинхронизированный ответ — не трогаем
                }
                int qid = q.optInt("question_id", 0);
                if (qid <= 0) continue;
                if (count > 0) ids.append(",");
                ids.append(qid);
                count++;
            }
        } catch (Exception e) {
            return;
        }
        if (count == 0) return;

        JSONObject resp;
        try {
            resp = Server.get("/api/weights?fingerprint=" + fingerprint
                    + "&question_ids=" + ids.toString());
        } catch (Exception e) {
            Log.e(LOG_TAG, "refreshWeightsFromServer: GET упал: " + e.getMessage());
            return;
        }

        JSONObject weights = resp.optJSONObject("weights");
        if (weights == null) return;

        try {
            JSONArray fresh = loadCache(ctx);
            int updated = 0;
            for (int i = 0; i < fresh.length(); i++) {
                JSONObject q = fresh.optJSONObject(i);
                if (q == null) continue;
                if (!q.optBoolean("synced", false) && q.has("answered_at_ms")) {
                    continue;
                }
                int qid = q.optInt("question_id", 0);
                if (qid <= 0) continue;
                String key = String.valueOf(qid);
                if (!weights.has(key)) continue;
                int serverW = weights.optInt(key, DEFAULT_WEIGHT);
                int oldW = q.optInt("weight", DEFAULT_WEIGHT);
                if (serverW == oldW) continue;

                if (serverW <= 0) {
                    q.put("weight", 0);
                    q.put("minutes", 0);
                    q.put("deleted", true);
                } else {
                    q.put("weight", serverW);
                    q.put("minutes", serverW);
                }
                updated++;
            }
            if (updated > 0) {
                saveCache(ctx, fresh);
                Log.i(LOG_TAG, "refreshWeightsFromServer: обновлено весов=" + updated);
            } else {
                Log.i(LOG_TAG, "refreshWeightsFromServer: расхождений нет");
            }
        } catch (Exception e) {
            Log.e(LOG_TAG, "refreshWeightsFromServer: разбор упал", e);
        }
    }

    // Подтягивает веса с сервера в фоновом потоке.
    public static void refreshWeightsInBackground(final Context ctx, final String fingerprint) {
        if (fingerprint == null || fingerprint.length() == 0) return;
        final Context appCtx = ctx.getApplicationContext();
        new Thread(new Runnable() {
            public void run() {
                try {
                    refreshWeightsFromServer(appCtx, fingerprint);
                } catch (Exception e) {
                    Log.e(LOG_TAG, "refreshWeightsInBackground: поток упал", e);
                }
            }
        }).start();
    }

    // ==================================================================
    // Отпечаток
    // ==================================================================

    // Возвращает сохранённый fingerprint ученика/устройства.
    public static String getFingerprint(Context ctx) {
        try { return prefs(ctx).getString(KEY_FINGERPRINT, ""); }
        catch (Exception e) { return ""; }
    }

    // Сохраняет fingerprint ученика/устройства.
    public static void setFingerprint(Context ctx, String fp) {
        try { prefs(ctx).edit().putString(KEY_FINGERPRINT, fp == null ? "" : fp).commit(); }
        catch (Exception e) { }
    }

    // ==================================================================
    // Выбор вопроса
    // ==================================================================

    // Выбирает следующий вопрос: доступный, с максимальным весом.
    public static JSONObject pickNext(Context ctx) {
        try {
            JSONArray cache = loadCache(ctx);
            if (cache.length() == 0) return null;

            long now = System.currentTimeMillis();

            java.util.List<JSONObject> candidates = new java.util.ArrayList<JSONObject>();
            for (int i = 0; i < cache.length(); i++) {
                JSONObject q = cache.optJSONObject(i);
                if (q == null) continue;
                if (q.optBoolean("deleted", false)) continue;
                long shownAt = q.optLong("shown_at_ms", 0);
                if (shownAt <= 0 || (now - shownAt) >= HOUR_MS) candidates.add(q);
            }
            if (candidates.isEmpty()) return null;

            int maxWeight = Integer.MIN_VALUE;
            for (int i = 0; i < candidates.size(); i++) {
                JSONObject q = candidates.get(i);
                int w = Math.max(MIN_WEIGHT, q.optInt("weight", DEFAULT_WEIGHT));
                if (w > maxWeight) maxWeight = w;
            }

            java.util.List<JSONObject> top = new java.util.ArrayList<JSONObject>();
            for (int i = 0; i < candidates.size(); i++) {
                JSONObject q = candidates.get(i);
                int w = Math.max(MIN_WEIGHT, q.optInt("weight", DEFAULT_WEIGHT));
                if (w == maxWeight) top.add(q);
            }
            if (top.isEmpty()) return null;

            java.util.Collections.sort(top, new java.util.Comparator<JSONObject>() {
                @Override
                public int compare(JSONObject a, JSONObject b) {
                    return Integer.compare(
                            a.optInt("question_id", 0),
                            b.optInt("question_id", 0));
                }
            });

            int limit = Math.min(20, top.size());
            java.util.List<JSONObject> pool = top.subList(0, limit);

            int idx = (int) (Math.random() * pool.size());
            JSONObject best = pool.get(idx);

            best.put("shown_at_ms", now);
            saveCache(ctx, cache);

            return best;
        } catch (Exception e) {
            return null;
        }
    }

    // Когда станет доступен первый вопрос (0 — уже есть доступный).
    public static long earliestAvailableMs(Context ctx) {
        try {
            JSONArray cache = loadCache(ctx);
            long now = System.currentTimeMillis();
            long min = Long.MAX_VALUE;
            boolean anyShown = false;
            for (int i = 0; i < cache.length(); i++) {
                JSONObject q = cache.optJSONObject(i);
                if (q == null) continue;
                if (q.optBoolean("deleted", false)) continue;
                long shownAt = q.optLong("shown_at_ms", 0);
                if (shownAt <= 0) continue;
                anyShown = true;
                long ready = shownAt + HOUR_MS;
                if (ready < min) min = ready;
            }
            if (!anyShown || min == Long.MAX_VALUE) return 0;
            return min > now ? min : 0;
        } catch (Exception e) {
            return 0;
        }
    }

    // ==================================================================
    // ISO-дата -> миллисекунды
    // ==================================================================

    // Переводит ISO-дату в миллисекунды (0 при ошибке).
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