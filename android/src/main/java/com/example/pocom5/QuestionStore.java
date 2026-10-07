package com.example.pocom5;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Работа с офлайн-кэшем вопросов (SharedPreferences "offline_cache", ключ
 * "questions_cache" — JSON-массив вопросов с correct_answer).
 *
 * Раньше эта логика жила в MainActivity (loadQuestionCache / pickOfflineQuestion /
 * questionRewardMinutes / markQuestionShown) и была недоступна фоновому сервису.
 * Теперь MonitorService тоже умеет брать вопрос из кэша, не дублируя логику.
 *
 * Все методы статические и работают от Context (Activity или Service), чтобы
 * ими можно было пользоваться и из MonitorService, который Activity не держит.
 *
 * Ключи SharedPreferences НЕ меняем (совместимость с установленными приложениями):
 *  - "offline_cache" -> "questions_cache"     (сам кэш вопросов)
 *    "offline_cache" -> "shown_question_ids"  (моменты последних показов, 24ч-правило)
 *    "offline_cache" -> "pending_answers"     (очередь неотправленных ответов)
 *    "offline_cache" -> "local_unlock_until"  (локальная «продлёнка»)
 */
public class QuestionStore {

    private static final String PREFS_OFFLINE = "offline_cache";
    private static final String KEY_QS_CACHE = "questions_cache";
    private static final String KEY_SHOWN_IDS = "shown_question_ids";
    private static final long H24_MS = 24L * 3600L * 1000L;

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

    /** Есть ли хоть один вопрос в офлайн-кэше. */
    public static boolean hasQuestions(Context ctx) {
        try {
            return loadCache(ctx).length() > 0;
        } catch (Exception e) {
            return false;
        }
    }

    /** Сколько минут доступа принесёт верный ответ на этот вопрос (кэш/сервер). */
    public static int rewardMinutes(JSONObject q) {
        if (q == null) return 0;
        if (q.has("minutes")) return Math.max(1, q.optInt("minutes", 1));
        // Старый кэш без поля «minutes» — награда равна весу вопроса (до 1).
        int w = (int) Math.round(q.optDouble("weight", 5.0));
        return Math.max(1, w);
    }

    /** Пометить вопрос как показанный сейчас (для 24-часового правила офлайн). */
    private static void markQuestionShown(Context ctx, int questionId) {
        try {
            JSONObject o = new JSONObject(prefs(ctx).getString(KEY_SHOWN_IDS, "{}"));
            o.put(String.valueOf(questionId), System.currentTimeMillis());
            prefs(ctx).edit().putString(KEY_SHOWN_IDS, o.toString()).commit();
        } catch (Exception e) {
            // Пометка не критична — просто вопрос покажется чаще
        }
    }

    /**
     * Выбор следующего вопроса из кэша по весам (как random.choices) с правилом 24ч:
     *  - в кандидаты идут вопросы, не показанные за последние 24 часа;
     *  - если таких нет — берём самый старый показ;
     *  - выбор случайный, вероятность пропорциональна весу (weight).
     * Возвращает null, если кэш пуст. Показанный вопрос помечается в
     * "shown_question_ids" (как в старом MainActivity.pickOfflineQuestion).
     */
    public static JSONObject pickNext(Context ctx) {
        try {
            JSONArray cache = loadCache(ctx);
            if (cache.length() == 0) return null;

            // метки показов для 24-часового правила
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

            long now = System.currentTimeMillis();
            // Кандидаты: те, что не показывались за 24 часа
            JSONArray candidates = new JSONArray();
            double totalWeight = 0;
            for (int i = 0; i < cache.length(); i++) {
                JSONObject q = cache.optJSONObject(i);
                String qid = String.valueOf(q.optInt("question_id"));
                Long last = shown.get(qid);
                if (last == null || (now - last) >= H24_MS) {
                    candidates.put(q);
                    totalWeight += Math.max(q.optDouble("weight", 1.0), 0.001);
                }
            }
            if (candidates.length() == 0) {
                // Все показаны за 24 часа — берём самый старый показ
                String oldestId = null;
                long oldest = Long.MAX_VALUE;
                for (java.util.Map.Entry<String, Long> e : shown.entrySet()) {
                    if (e.getValue() < oldest) { oldest = e.getValue(); oldestId = e.getKey(); }
                }
                if (oldestId != null) {
                    for (int i = 0; i < cache.length(); i++) {
                        JSONObject q = cache.optJSONObject(i);
                        if (String.valueOf(q.optInt("question_id")).equals(oldestId)) {
                            markQuestionShown(ctx, q.optInt("question_id"));
                            return q;
                        }
                    }
                }
                return null;
            }

            // random.choices по весам
            double r = Math.random() * totalWeight;
            double acc = 0;
            for (int i = 0; i < candidates.length(); i++) {
                JSONObject q = candidates.optJSONObject(i);
                acc += Math.max(q.optDouble("weight", 1.0), 0.001);
                if (r <= acc) {
                    markQuestionShown(ctx, q.optInt("question_id"));
                    return q;
                }
            }
            JSONObject last = candidates.optJSONObject(candidates.length() - 1);
            markQuestionShown(ctx, last.optInt("question_id"));
            return last;
        } catch (Exception e) {
            return null;
        }
    }
}