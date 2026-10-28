package com.example.pocom5;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Локальный кэш вопросов и очередь отложенных синхронизаций.
 *
 * АРХИТЕКТУРА:
 *   - Сервер — источник правды по весам. Клиент не пересчитывает вес сам.
 *   - Клиент один раз запрашивает список вопросов через
 *     GET /api/questions/list?fingerprint=...&min_total_weight=200.
 *     Сервер отдаёт вопросы по возрастанию id (пропуская те, у кого вес 0),
 *     пока сумма весов не наберёт не меньше 200.
 *   - Когда локальная сумма весов становится меньше 200 — клиент снова
 *     запрашивает список. Полученный список ЗАМЕНЯЕТ локальный.
 *   - На каждый ответ клиент шлёт item в /api/questions/sync с полями
 *     answer_token, question_id, answer_text, answered_at_ms, weight_after.
 *     Если запрос не удался — item кладётся в очередь отложенных запросов
 *     вместе с текстом ошибки. На старте очередь переотправляется.
 *
 * КЭШ (SharedPreferences "offline_cache"):
 *   "questions_cache"     — JSON-массив текущего списка вопросов
 *   "pending_syncs"       — JSON-массив отложенных запросов
 *   "shown_question_ids"  — {qid: last_shown_ms}, правило 1 час
 *   "fingerprint"         — отпечаток устройства
 *
 * ВЫБОР ВОПРОСА:
 *   1. Отбрасываем показанные менее 1 часа назад (по shown_question_ids).
 *   2. Из оставшихся выбираем случайно с вероятностью,
 *      пропорциональной весу вопроса (roulette-wheel selection).
 */
public class QuestionStore {

    private static final String LOG_TAG = "QuestionStore";

    private static final String PREFS_OFFLINE = "offline_cache";

    private static final String KEY_CACHE = "questions_cache";
    private static final String KEY_PENDING = "pending_syncs";
    private static final String KEY_SHOWN_IDS = "shown_question_ids";
    private static final String KEY_FINGERPRINT = "fingerprint";

    private static final long HOUR_MS = 1L * 3600L * 1000L;
    private static final int DEFAULT_WEIGHT = 5;
    private static final int MIN_WEIGHT = 0;
    private static final int MAX_WEIGHT = 1000;

    /** Порог, ниже которого клиент перезапрашивает список вопросов. */
    private static final int MIN_TOTAL_WEIGHT = 200;

    /** Сколько раз пытаемся догрузить список за один вызов, если сервер
     *  вернул меньше 200 по сумме весов (например, вопросов физически
     *  меньше 200). Одна попытка — обычный сценарий. */
    private static final int MAX_LIST_ATTEMPTS = 1;

    private static volatile JSONArray sMemoryCache = null;
    private static final Object sCacheLock = new Object();
    private static final Object sSyncLock = new Object();

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(PREFS_OFFLINE, Context.MODE_PRIVATE);
    }

    // ==================================================================
    // Кэш вопросов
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

    /** Суммарный вес всех вопросов в кэше. */
    public static int getTotalWeight(Context ctx) {
        try {
            JSONArray cache = loadCache(ctx);
            int total = 0;
            for (int i = 0; i < cache.length(); i++) {
                JSONObject q = cache.optJSONObject(i);
                if (q == null) continue;
                total += Math.max(MIN_WEIGHT,
                        q.optInt("weight", DEFAULT_WEIGHT));
            }
            return total;
        } catch (Exception e) {
            return 0;
        }
    }

    // ==================================================================
    // Загрузка списка вопросов с сервера
    // ==================================================================

    /**
     * Один запрос — весь рабочий список вопросов.
     * Сервер отдаёт вопросы по возрастанию id, пропуская те, у кого вес 0,
     * пока сумма весов не наберёт MIN_TOTAL_WEIGHT.
     *
     * Полученный список ЗАМЕНЯЕТ локальный кэш. Метку shown_question_ids
     * не трогаем — она нужна для правила «не чаще раза в час».
     */
    public static void fetchQuestionList(Context ctx, String fingerprint) {
        if (fingerprint == null || fingerprint.length() == 0) return;
        if (!Server.isNetworkAvailable(ctx)) return;

        for (int attempt = 0; attempt < MAX_LIST_ATTEMPTS; attempt++) {
            JSONObject resp;
            try {
                resp = Server.get(
                        "/api/questions/list?fingerprint=" + fingerprint
                                + "&min_total_weight=" + MIN_TOTAL_WEIGHT);
            } catch (Exception e) {
                Log.e(LOG_TAG, "fetchQuestionList: GET упал: " + e.getMessage());
                return;
            }

            JSONArray arr = resp.optJSONArray("questions");
            if (arr == null) {
                Log.w(LOG_TAG, "fetchQuestionList: в ответе нет questions");
                return;
            }

            JSONArray fresh = new JSONArray();
            int total = 0;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject q = arr.optJSONObject(i);
                if (q == null) continue;
                int qid = q.optInt("question_id", 0);
                if (qid <= 0) continue;
                int w = q.optInt("weight", DEFAULT_WEIGHT);
                if (w < MIN_WEIGHT) w = MIN_WEIGHT;
                if (w > MAX_WEIGHT) w = MAX_WEIGHT;

                JSONObject clean = new JSONObject();
                try {
                    clean.put("question_id", qid);
                    clean.put("text", q.optString("text", ""));
                    clean.put("correct_answer", q.optString("correct_answer", ""));
                    clean.put("weight", w);
                } catch (Exception ignored) { continue; }
                fresh.put(clean);
                total += w;
            }

            saveCache(ctx, fresh);
            Log.i(LOG_TAG, "fetchQuestionList: загружено вопросов=" + fresh.length()
                    + " total_weight=" + total);

            // Если сервер вернул меньше порога — второго запроса не делаем:
            // значит, у ученика физически меньше 200 «незнакомых» вопросов.
            return;
        }
    }

    public static void fetchQuestionListInBackground(final Context ctx,
                                                     final String fingerprint) {
        if (fingerprint == null || fingerprint.length() == 0) return;
        final Context appCtx = ctx.getApplicationContext();
        new Thread(new Runnable() {
            public void run() {
                try {
                    fetchQuestionList(appCtx, fingerprint);
                } catch (Exception e) {
                    Log.e(LOG_TAG, "fetchQuestionListInBackground: поток упал", e);
                }
            }
        }).start();
    }

    // ==================================================================
    // Очередь отложенных запросов
    // ==================================================================

    private static JSONArray loadPending(Context ctx) {
        try {
            String s = prefs(ctx).getString(KEY_PENDING, "");
            if (s != null && s.length() > 0) return new JSONArray(s);
        } catch (Exception e) { }
        return new JSONArray();
    }

    private static void savePending(Context ctx, JSONArray arr) {
        try {
            prefs(ctx).edit().putString(KEY_PENDING, arr.toString()).apply();
        } catch (Exception e) { }
    }

    public static int getPendingCount(Context ctx) {
        try { return loadPending(ctx).length(); }
        catch (Exception e) { return 0; }
    }

    /**
     * Положить item в очередь отложенных запросов вместе с текстом ошибки.
     * Если токен уже есть в очереди (повторный ответ на тот же вопрос
     * до синхронизации) — заменяем старую запись новой, чтобы не копить
     * мусор.
     */
    private static void enqueuePending(Context ctx, JSONObject item, String errorText) {
        try {
            String token = item.optString("answer_token", "");
            JSONArray pending = loadPending(ctx);

            JSONArray fresh = new JSONArray();
            for (int i = 0; i < pending.length(); i++) {
                JSONObject p = pending.optJSONObject(i);
                if (p == null) continue;
                if (token.length() > 0
                        && token.equals(p.optString("answer_token", ""))) {
                    continue;
                }
                fresh.put(p);
            }

            JSONObject entry = new JSONObject();
            entry.put("item", item);
            entry.put("error", errorText == null ? "" : errorText);
            entry.put("failed_at_ms", System.currentTimeMillis());
            fresh.put(entry);

            savePending(ctx, fresh);
            Log.w(LOG_TAG, "enqueuePending: в очередь добавлен токен="
                    + (token.length() > 8 ? token.substring(0, 8) : token)
                    + ", всего в очереди=" + fresh.length());
        } catch (Exception e) {
            Log.e(LOG_TAG, "enqueuePending: упал", e);
        }
    }

    /**
     * Отправить один item. Возвращает null при успехе (сервер ответил 200,
     * запись применена или уже была применена), иначе — текст ошибки.
     *
     * Если сервер вернул «applied» — считаем успехом.
     * Если «skipped» — тоже успех: сервер уже видел этот ответ.
     */
    private static String tryPushItem(Context ctx, String fingerprint, JSONObject item) {
        JSONObject body = new JSONObject();
        JSONArray items = new JSONArray();
        try {
            items.put(item);
            body.put("fingerprint", fingerprint);
            body.put("items", items);
        } catch (Exception e) {
            return "не удалось собрать тело запроса: " + e.getMessage();
        }

        JSONObject resp;
        try {
            resp = Server.post("/api/questions/sync", body);
        } catch (Exception e) {
            return "сеть/сервер: " + e.getMessage();
        }

        JSONArray results = resp.optJSONArray("results");
        if (results == null || results.length() == 0) {
            // Сервер не вернул results — считаем, что item принят (200 OK
            // без ошибок), но на всякий случай фиксируем это в логе.
            Log.w(LOG_TAG, "tryPushItem: пустой results — считаем успехом");
            return null;
        }

        for (int i = 0; i < results.length(); i++) {
            JSONObject r = results.optJSONObject(i);
            if (r == null) continue;
            String status = r.optString("status", "");
            if ("applied".equals(status) || "skipped".equals(status)) {
                return null;
            }
        }
        return "сервер вернул неожиданный статус";
    }

    /**
     * Собрать все несжатые ответы из кэша в очередь отложенных запросов.
     * Нужно перед отправкой: сначала накопленное из кэша, потом — то, что
     * уже лежит в pending с прошлых запусков.
     */
    private static void collectUnsyncedFromCache(Context ctx) {
        try {
            JSONArray cache = loadCache(ctx);
            for (int i = 0; i < cache.length(); i++) {
                JSONObject q = cache.optJSONObject(i);
                if (q == null) continue;
                if (q.optBoolean("synced", false)) continue;
                if (!q.has("answer_token")) continue;
                if (!q.has("answered_at_ms")) continue;

                JSONObject item = new JSONObject();
                item.put("answer_token", q.optString("answer_token", ""));
                item.put("question_id", q.optInt("question_id", 0));
                item.put("answer_text", q.optString("user_answer_text", ""));
                item.put("answered_at_ms", q.optLong("answered_at_ms", 0));
                if (q.has("weight_after")) {
                    item.put("weight_after", q.optInt("weight_after", DEFAULT_WEIGHT));
                }

                // Если токена ещё нет в очереди — добавляем без текста ошибки.
                String token = item.optString("answer_token", "");
                JSONArray pending = loadPending(ctx);
                boolean exists = false;
                for (int j = 0; j < pending.length(); j++) {
                    JSONObject p = pending.optJSONObject(j);
                    if (p == null) continue;
                    JSONObject existingItem = p.optJSONObject("item");
                    if (existingItem == null) continue;
                    if (token.equals(existingItem.optString("answer_token", ""))) {
                        exists = true;
                        break;
                    }
                }
                if (!exists) {
                    enqueuePending(ctx, item, "");
                }

                // Помечаем у себя, что ответ «ушёл» из кэша — хранится
                // только в очереди. Флаг synced не трогаем: он ставится
                // по факту успешной отправки.
            }
        } catch (Exception e) {
            Log.e(LOG_TAG, "collectUnsyncedFromCache: упал", e);
        }
    }

    /**
     * Отправить очередь отложенных запросов.
     * Возвращает true, если всё отправлено (очередь пуста).
     * При ошибке запись остаётся в очереди с обновлённым текстом ошибки.
     */
    public static boolean flushPending(Context ctx, String fingerprint) {
        if (fingerprint == null || fingerprint.length() == 0) return false;

        synchronized (sSyncLock) {
            JSONArray pending = loadPending(ctx);
            if (pending.length() == 0) return true;

            JSONArray stillPending = new JSONArray();
            int sent = 0;

            for (int i = 0; i < pending.length(); i++) {
                JSONObject entry = pending.optJSONObject(i);
                if (entry == null) continue;
                JSONObject item = entry.optJSONObject("item");
                if (item == null) continue;

                String err = tryPushItem(ctx, fingerprint, item);
                if (err == null) {
                    sent++;
                } else {
                    try {
                        entry.put("error", err);
                        entry.put("failed_at_ms", System.currentTimeMillis());
                    } catch (Exception ignored) { }
                    stillPending.put(entry);
                }
            }

            savePending(ctx, stillPending);

            // Помечаем вопросы в кэше, чьи токены успешно ушли.
            try {
                JSONArray cache = loadCache(ctx);
                boolean cacheChanged = false;
                for (int i = 0; i < stillPending.length(); i++) {
                    JSONObject e = stillPending.optJSONObject(i);
                    if (e == null) continue;
                    JSONObject it = e.optJSONObject("item");
                    if (it == null) continue;
                    // Осталось в очереди — вопрос в кэше не трогаем.
                }
                if (sent > 0) {
                    // Токены, ушедшие успешно, — это те, что НЕ остались в
                    // stillPending. Проходим по кэшу и ставим synced=true
                    // для тех, чей answer_token отсутствует в очереди.
                    java.util.Set<String> pendingTokens = new java.util.HashSet<String>();
                    for (int i = 0; i < stillPending.length(); i++) {
                        JSONObject e = stillPending.optJSONObject(i);
                        if (e == null) continue;
                        JSONObject it = e.optJSONObject("item");
                        if (it == null) continue;
                        pendingTokens.add(it.optString("answer_token", ""));
                    }
                    for (int i = 0; i < cache.length(); i++) {
                        JSONObject q = cache.optJSONObject(i);
                        if (q == null) continue;
                        String t = q.optString("answer_token", "");
                        if (t.length() == 0) continue;
                        if (!pendingTokens.contains(t)) {
                            if (!q.optBoolean("synced", false)) {
                                q.put("synced", true);
                                cacheChanged = true;
                            }
                        }
                    }
                    if (cacheChanged) saveCache(ctx, cache);
                }
            } catch (Exception e) {
                Log.e(LOG_TAG, "flushPending: отметка synced упала", e);
            }

            Log.i(LOG_TAG, "flushPending: отправлено=" + sent
                    + ", осталось в очереди=" + stillPending.length());
            return stillPending.length() == 0;
        }
    }

    /**
     * Полный цикл синхронизации на старте:
     *   1. Собрать несинхронизированные ответы из кэша в очередь.
     *   2. Отправить всё, что накопилось в очереди (включая прошлые запуски).
     *   3. Если сумма весов в кэше < MIN_TOTAL_WEIGHT — перезапросить список.
     */
    public static void startupSync(Context ctx, String fingerprint) {
        if (fingerprint == null || fingerprint.length() == 0) return;

        collectUnsyncedFromCache(ctx);
        flushPending(ctx, fingerprint);

        if (getTotalWeight(ctx) < MIN_TOTAL_WEIGHT) {
            fetchQuestionList(ctx, fingerprint);
        }
    }

    public static void startupSyncInBackground(final Context ctx,
                                               final String fingerprint) {
        if (fingerprint == null || fingerprint.length() == 0) return;
        final Context appCtx = ctx.getApplicationContext();
        new Thread(new Runnable() {
            public void run() {
                try {
                    startupSync(appCtx, fingerprint);
                } catch (Exception e) {
                    Log.e(LOG_TAG, "startupSyncInBackground: поток упал", e);
                }
            }
        }).start();
    }

    // ==================================================================
    // Обновление записи об ответе (без пересчёта веса)
    // ==================================================================

    /**
     * Зафиксировать в JSON-объекте вопроса информацию об ответе:
     * новый токен, время, верно/неверно, текст ответа ученика.
     * Вес НЕ меняем — его пересчитает сервер, а актуальный список
     * вопросов клиент получит запросом /api/questions/list.
     *
     * Флаг synced=false, чтобы запись попала в очередь отправки.
     */
    public static void setAnswerFields(Context ctx, int questionId,
                                       boolean correct,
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
                    q.put("user_answer_text", userAnswerText == null ? "" : userAnswerText);
                    q.put("synced", false);
                    break;
                }
            }
            saveCache(ctx, cache);
        } catch (Exception e) { }
    }

    // ==================================================================
    // Отправка ответа сразу после ответа ученика
    // ==================================================================

    /**
     * Взять последний ответ на вопрос из кэша, попробовать отправить,
     * при неудаче — положить в очередь отложенных запросов.
     * Вызывается сразу после setAnswerFields.
     */
    public static void pushAnswerNow(Context ctx, String fingerprint, int questionId) {
        if (fingerprint == null || fingerprint.length() == 0) return;

        JSONObject item = null;
        try {
            JSONArray cache = loadCache(ctx);
            for (int i = 0; i < cache.length(); i++) {
                JSONObject q = cache.optJSONObject(i);
                if (q == null) continue;
                if (q.optInt("question_id", 0) != questionId) continue;
                if (!q.has("answer_token")) continue;
                if (!q.has("answered_at_ms")) continue;

                item = new JSONObject();
                item.put("answer_token", q.optString("answer_token", ""));
                item.put("question_id", questionId);
                item.put("answer_text", q.optString("user_answer_text", ""));
                item.put("answered_at_ms", q.optLong("answered_at_ms", 0));
                break;
            }
        } catch (Exception e) {
            Log.e(LOG_TAG, "pushAnswerNow: сбор item упал", e);
            return;
        }
        if (item == null) return;

        String err = tryPushItem(ctx, fingerprint, item);
        if (err == null) {
            // Успех — сразу отмечаем synced и пробуем вытолкнуть очередь.
            try {
                JSONArray cache = loadCache(ctx);
                for (int i = 0; i < cache.length(); i++) {
                    JSONObject q = cache.optJSONObject(i);
                    if (q == null) continue;
                    if (q.optInt("question_id", 0) == questionId) {
                        q.put("synced", true);
                        break;
                    }
                }
                saveCache(ctx, cache);
            } catch (Exception e) { }

            flushPending(ctx, fingerprint);

            // Перезапрашиваем список, если суммарный вес упал ниже порога.
            if (getTotalWeight(ctx) < MIN_TOTAL_WEIGHT) {
                fetchQuestionListInBackground(ctx, fingerprint);
            }
        } else {
            enqueuePending(ctx, item, err);
        }
    }

    public static void pushAnswerInBackground(final Context ctx,
                                              final String fingerprint,
                                              final int questionId) {
        if (fingerprint == null || fingerprint.length() == 0) return;
        final Context appCtx = ctx.getApplicationContext();
        new Thread(new Runnable() {
            public void run() {
                try {
                    pushAnswerNow(appCtx, fingerprint, questionId);
                } catch (Exception e) {
                    Log.e(LOG_TAG, "pushAnswerInBackground: поток упал", e);
                }
            }
        }).start();
    }

    // ==================================================================
    // Отпечаток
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
    // Выбор вопроса: правило 1 час + roulette-wheel по весу
    // ==================================================================

    /** Отметить вопрос показанным сейчас. */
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
     * Выбор вопроса:
     *   1. Берём все вопросы из кэша.
     *   2. Отбрасываем показанные менее 1 часа назад.
     *   3. Среди оставшихся выбираем случайно с вероятностью,
     *      пропорциональной весу (roulette-wheel).
     *   4. Помечаем выбранный как показанный сейчас.
     *
     * Если кандидатов с весом > 0 нет (например, все показаны), но есть
     * вопросы с весом 0 — возвращаем null: такие вопросы не задаются.
     */
    public static JSONObject pickNext(Context ctx) {
        try {
            JSONArray cache = loadCache(ctx);
            if (cache.length() == 0) return null;

            long now = System.currentTimeMillis();
            java.util.Map<String, Long> shown = loadShownMap(ctx);

            java.util.List<JSONObject> candidates = new java.util.ArrayList<JSONObject>();
            java.util.List<Integer> weights = new java.util.ArrayList<Integer>();
            int totalWeight = 0;

            for (int i = 0; i < cache.length(); i++) {
                JSONObject q = cache.optJSONObject(i);
                if (q == null) continue;
                int qid = q.optInt("question_id", 0);
                if (qid <= 0) continue;
                int w = q.optInt("weight", DEFAULT_WEIGHT);
                if (w <= 0) continue;   // вес 0 не задаём

                String key = String.valueOf(qid);
                Long last = shown.get(key);
                if (last != null && (now - last) < HOUR_MS) continue;

                candidates.add(q);
                weights.add(w);
                totalWeight += w;
            }

            if (candidates.isEmpty()) return null;

            // Roulette-wheel: бросаем случайное число от 1 до totalWeight.
            int roll = 1 + (int) (Math.random() * totalWeight);
            int acc = 0;
            int idx = -1;
            for (int i = 0; i < weights.size(); i++) {
                acc += weights.get(i);
                if (roll <= acc) { idx = i; break; }
            }
            if (idx < 0) idx = candidates.size() - 1;

            JSONObject best = candidates.get(idx);
            markQuestionShown(ctx, best.optInt("question_id", 0));
            return best;
        } catch (Exception e) {
            return null;
        }
    }

    /** Ближайший момент, когда какой-нибудь вопрос снова станет доступен. */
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
    // Вспомогательное: вес и минуты по JSON-объекту вопроса
    // ==================================================================

    public static int rewardMinutes(Context ctx, JSONObject q) {
        if (q == null) return 0;
        int w = q.optInt("weight", DEFAULT_WEIGHT);
        return Math.max(1, Math.min(MAX_WEIGHT, w));
    }

    public static int rewardMinutes(JSONObject q) {
        if (q == null) return 0;
        int w = q.optInt("weight", DEFAULT_WEIGHT);
        return Math.max(1, Math.min(MAX_WEIGHT, w));
    }

    // ==================================================================
    // ISO-дата -> миллисекунды (без изменений)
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