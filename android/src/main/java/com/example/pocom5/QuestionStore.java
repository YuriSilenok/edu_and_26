package com.example.pocom5;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.concurrent.ThreadLocalRandom;

/** Local curriculum: difficulty is independent of the changing question weight. */
public final class QuestionStore {
    public static final int QUESTION_COUNT = 10201;
    private static Helper helper;
    private static synchronized SQLiteDatabase db(Context context) {
        if (helper == null) helper = new Helper(context.getApplicationContext());
        return helper.getWritableDatabase();
    }
    private static final class Helper extends SQLiteOpenHelper {
        private final Context context;
        Helper(Context context) {
            super(context, "multiplication.db", null, 1);
            this.context = context;
            setWriteAheadLoggingEnabled(true);
        }
        @Override public void onCreate(SQLiteDatabase db) {
            db.execSQL("CREATE TABLE questions (id INTEGER PRIMARY KEY, a INTEGER NOT NULL, b INTEGER NOT NULL, "
                + "weight INTEGER NOT NULL DEFAULT 5 CHECK(weight BETWEEN 0 AND 1000), "
                + "attempts INTEGER NOT NULL DEFAULT 0, correct INTEGER NOT NULL DEFAULT 0, "
                + "shown_at INTEGER NOT NULL DEFAULT 0, answered_at INTEGER NOT NULL DEFAULT 0, UNIQUE(a,b))");
            db.execSQL("CREATE INDEX active_questions ON questions(id,weight) WHERE weight > 0");
            db.execSQL("CREATE TABLE recent_answers (id INTEGER PRIMARY KEY AUTOINCREMENT, seconds REAL NOT NULL)");
            int id = 1;
            for (int max = 0; max <= 100; max++) {
                for (int a = 0; a <= max; a++) {
                    if (max == 100 && a == 100) continue;
                    insert(db, id++, a, max);
                }
                for (int b = max - 1; b >= 0; b--) insert(db, id++, max, b);
                if (max == 100) insert(db, id++, 100, 100);
            }
            migrateLegacyWeights(db);
        }
        private void insert(SQLiteDatabase db, int id, int a, int b) {
            db.execSQL("INSERT INTO questions(id,a,b) VALUES(?,?,?)", new Object[]{id,a,b});
        }
        private void migrateLegacyWeights(SQLiteDatabase db) {
            // Server IDs cannot be reused. Import only identifiable multiplication examples.
            java.util.regex.Pattern pattern = java.util.regex.Pattern.compile(
                "^\\s*(\\d{1,3})\\s*[×xх*·]\\s*(\\d{1,3})\\s*(?:=\\s*\\??)?\\s*$");
            try {
                JSONArray old = new JSONArray(context.getSharedPreferences("offline_cache", 0)
                    .getString("questions_cache", "[]"));
                for (int i = 0; i < old.length(); i++) {
                    JSONObject q = old.optJSONObject(i);
                    if (q == null) continue;
                    java.util.regex.Matcher m = pattern.matcher(q.optString("text"));
                    if (!m.matches()) continue;
                    int a = Integer.parseInt(m.group(1)), b = Integer.parseInt(m.group(2));
                    if (a > 100 || b > 100 || !String.valueOf(a*b).equals(q.optString("correct_answer").trim())) continue;
                    ContentValues v = new ContentValues();
                    v.put("weight", Math.max(0, Math.min(1000, q.optInt("weight", 5))));
                    db.update("questions", v, "a=? AND b=?", new String[]{""+a,""+b});
                }
            } catch (org.json.JSONException e) {
                android.util.Log.w("QuestionStore", "Unreadable legacy cache; using local curriculum", e);
            }
        }
        @Override public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
            throw new IllegalStateException("Missing database migration");
        }
    }
    public static void initialize(Context context) {
        db(context);
        // Remove legacy data only after successful database creation and migration.
        context.getSharedPreferences("offline_cache", 0).edit().remove("questions_cache")
            .remove("pending_syncs").remove("fingerprint").remove("shown_question_ids").apply();
    }
    private static JSONObject question(Cursor c) {
        try {
            int a = c.getInt(c.getColumnIndexOrThrow("a")), b = c.getInt(c.getColumnIndexOrThrow("b"));
            return new JSONObject().put("question_id", c.getInt(c.getColumnIndexOrThrow("id")))
                .put("text", a + " × " + b + " = ?").put("correct_answer", String.valueOf(a*b))
                .put("weight", c.getInt(c.getColumnIndexOrThrow("weight")))
                .put("attempts", c.getInt(c.getColumnIndexOrThrow("attempts")))
                .put("correct", c.getInt(c.getColumnIndexOrThrow("correct")));
        } catch (org.json.JSONException e) { throw new IllegalStateException(e); }
    }
    public static boolean hasQuestions(Context context) {
        try (Cursor c = db(context).rawQuery("SELECT id FROM questions INDEXED BY active_questions WHERE weight > 0 ORDER BY id LIMIT 1", null)) {
            return c.moveToFirst();
        }
    }
    /** Positive integer weights mean that at most 200 rows are needed. */
    public static JSONArray selection(Context context) {
        JSONArray result = new JSONArray();
        int total = 0;
        try (Cursor c = db(context).rawQuery("SELECT * FROM questions INDEXED BY active_questions WHERE weight > 0 ORDER BY id LIMIT 200", null)) {
            while (c.moveToNext()) {
                JSONObject q = question(c);
                result.put(q);
                total += q.optInt("weight");
                if (total >= 200) break;
            }
        }
        return result;
    }
    public static JSONObject pickNext(Context context) {
        JSONArray candidates = selection(context);
        int total = 0;
        for (int i=0; i<candidates.length(); i++) total += candidates.optJSONObject(i).optInt("weight");
        if (total == 0) return null;
        int roll = ThreadLocalRandom.current().nextInt(total);
        for (int i=0; i<candidates.length(); i++) {
            JSONObject q = candidates.optJSONObject(i);
            roll -= q.optInt("weight");
            if (roll < 0) {
                ContentValues v = new ContentValues();
                v.put("shown_at", System.currentTimeMillis());
                db(context).update("questions", v, "id=?", new String[]{""+q.optInt("question_id")});
                return q;
            }
        }
        throw new IllegalStateException("Invalid weights");
    }
    public static double getAvgAnswerSeconds(Context context) {
        try (Cursor c = db(context).rawQuery("SELECT COUNT(*), COALESCE(SUM(seconds),0) FROM recent_answers", null)) {
            c.moveToFirst();
            return (c.getDouble(1) + (20-c.getInt(0))*5.0)/20.0;
        }
    }
    public static double getTimeMark1(Context context) { return Math.max(0.1, getAvgAnswerSeconds(context)*1.1); }
    public static double getTimeMark2(Context context) {
        double avg = getAvgAnswerSeconds(context);
        return Math.max(Math.max(0.1, avg*1.1)+0.1, avg*2.0);
    }
    public static int getQuestionWeight(Context context, int id) {
        try (Cursor c = db(context).rawQuery("SELECT weight FROM questions WHERE id=?", new String[]{""+id})) {
            if (!c.moveToFirst()) throw new IllegalArgumentException("Unknown question " + id);
            return c.getInt(0);
        }
    }
    public static int computeWeightAfter(Context context, int id, boolean correct, double seconds, boolean expired) {
        return nextWeight(getQuestionWeight(context,id),correct,seconds,expired,getTimeMark1(context),getTimeMark2(context));
    }
    private static int nextWeight(int old, boolean correct, double seconds, boolean expired, double t1, double t2) {
        int next = expired ? old+1 : old+(correct ? -1 : 1)+(seconds>t1 && seconds<=t2 ? 1 : 0);
        return Math.max(0,Math.min(1000,next));
    }
    /** One transaction for weight, counters and rolling average. */
    public static JSONObject recordAnswer(Context context, int id, String text, double seconds, boolean expired) {
        SQLiteDatabase database = db(context);
        if (Double.isNaN(seconds) || Double.isInfinite(seconds) || seconds < 0) seconds = 0;
        database.beginTransaction();
        try (Cursor c = database.rawQuery("SELECT * FROM questions WHERE id=?",new String[]{""+id})) {
            if (!c.moveToFirst()) throw new IllegalArgumentException("Unknown question " + id);
            JSONObject q = question(c);
            int old = q.optInt("weight");
            if (old == 0) throw new IllegalStateException("Question is already mastered");
            String answer = q.optString("correct_answer");
            double t1=getTimeMark1(context), t2=getTimeMark2(context);
            expired = expired || seconds > t2;
            boolean correct = false;
            try { correct = !expired && Double.parseDouble(text.trim().replace(',','.')) == Double.parseDouble(answer); }
            catch (NumberFormatException ignored) { }
            int weight = nextWeight(old,correct,seconds,expired,t1,t2);
            database.execSQL("UPDATE questions SET weight=?, attempts=attempts+1, correct=correct+?, answered_at=? WHERE id=?",
                new Object[]{weight,correct ? 1 : 0,System.currentTimeMillis(),id});
            database.execSQL("INSERT INTO recent_answers(seconds) VALUES(?)",new Object[]{seconds});
            database.execSQL("DELETE FROM recent_answers WHERE id NOT IN (SELECT id FROM recent_answers ORDER BY id DESC LIMIT 20)");
            JSONObject result = new JSONObject().put("question_id",id).put("is_correct",correct)
                .put("expired",expired).put("correct_answer",answer)
                .put("answer_result",new JSONObject().put("new_weight",weight).put("added_minutes",correct ? Math.max(1,old) : 0));
            database.setTransactionSuccessful();
            return result;
        } catch (org.json.JSONException e) { throw new IllegalStateException(e); }
        finally { database.endTransaction(); }
    }
    public static int rewardMinutes(Context context, JSONObject q) { return q == null ? 0 : Math.max(1,q.optInt("weight",5)); }
    public static String summary(Context context) {
        try (Cursor c = db(context).rawQuery("SELECT COUNT(*), SUM(CASE WHEN weight=0 THEN 1 ELSE 0 END), "
            + "SUM(weight), SUM(attempts), SUM(correct), MAX(weight) FROM questions",null)) {
            c.moveToFirst();
            JSONArray window=selection(context);
            int total=0;
            for (int i=0;i<window.length();i++) total+=window.optJSONObject(i).optInt("weight");
            return "Тема: таблица умножения 0–100\nОсвоено: " + c.getInt(1) + " / " + c.getInt(0)
                + "\nАктивных вопросов: " + (c.getInt(0)-c.getInt(1)) + "\nСуммарный вес темы: " + c.getInt(2)
                + "\nТекущая выборка: " + window.length() + ", вес: " + total
                + "\nОтветов: " + c.getInt(3) + ", правильных: " + c.getInt(4) + "\nМаксимальный вес: " + c.getInt(5);
        }
    }
    private static String where(String filter) {
        return "active".equals(filter) ? "weight>0" : "mastered".equals(filter) ? "weight=0" : "1=1";
    }
    public static JSONArray analytics(Context context,int page,String filter) {
        JSONArray result=new JSONArray();
        try (Cursor c=db(context).rawQuery("SELECT * FROM questions WHERE " + where(filter)
            + " ORDER BY id LIMIT 100 OFFSET ?",new String[]{""+(page*100)})) {
            while(c.moveToNext()) result.put(question(c));
        }
        return result;
    }
    public static int count(Context context,String filter) {
        try(Cursor c=db(context).rawQuery("SELECT COUNT(*) FROM questions WHERE " + where(filter),null)) {
            c.moveToFirst(); return c.getInt(0);
        }
    }
    public static void reset(Context context) {
        SQLiteDatabase database=db(context);
        database.beginTransaction();
        try {
            database.execSQL("UPDATE questions SET weight=5, attempts=0, correct=0, shown_at=0, answered_at=0");
            database.delete("recent_answers",null,null);
            database.setTransactionSuccessful();
        } finally { database.endTransaction(); }
    }
}
