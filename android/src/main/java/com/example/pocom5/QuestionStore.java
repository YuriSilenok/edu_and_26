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
            super(context, "multiplication.db", null, 2);
            this.context = context;
            setWriteAheadLoggingEnabled(true);
        }
        @Override public void onOpen(SQLiteDatabase database) {
            super.onOpen(database);
            database.execSQL("CREATE INDEX IF NOT EXISTS weighted_questions ON questions(weight DESC,id) WHERE weight>0");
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
            createHistory(db);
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
        private void createHistory(SQLiteDatabase db) {
            db.execSQL("CREATE TABLE answer_history (id INTEGER PRIMARY KEY AUTOINCREMENT, question_id INTEGER NOT NULL, "
                + "answered_at INTEGER NOT NULL, day TEXT NOT NULL, correct INTEGER NOT NULL, expired INTEGER NOT NULL, "
                + "seconds REAL NOT NULL, weight_before INTEGER NOT NULL, weight_after INTEGER NOT NULL, minutes INTEGER NOT NULL)");
            db.execSQL("CREATE INDEX history_time ON answer_history(answered_at)");
            db.execSQL("CREATE TABLE history_metadata (started_at INTEGER NOT NULL)");
            db.execSQL("INSERT INTO history_metadata VALUES(?)",new Object[]{System.currentTimeMillis()});
        }
        @Override public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
            if (oldVersion<2) createHistory(db);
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
                .put("a",a).put("b",b).put("text", a + " × " + b + " = ?").put("correct_answer", String.valueOf(a*b))
                .put("weight", c.getInt(c.getColumnIndexOrThrow("weight")))
                .put("attempts", c.getInt(c.getColumnIndexOrThrow("attempts")))
                .put("correct", c.getInt(c.getColumnIndexOrThrow("correct")));
        } catch (org.json.JSONException e) { throw new IllegalStateException(e); }
    }
    private static String scope(Context context) {
        int range=ChildProfile.range(context);
        return "a<="+range+" AND b<="+range;
    }
    public static boolean hasQuestions(Context context) {
        try (Cursor c = db(context).rawQuery("SELECT id FROM questions INDEXED BY active_questions WHERE weight > 0 AND id<="+((ChildProfile.range(context)+1)*(ChildProfile.range(context)+1))+" AND "+scope(context)+" ORDER BY id LIMIT 1", null)) {
            return c.moveToFirst();
        }
    }
    /** Positive integer weights mean that at most 200 rows are needed. */
    public static JSONArray selection(Context context) {
        JSONArray result = new JSONArray();
        int total = 0;
        JSONArray candidates=weightedCandidates(context);
        for(int i=0;i<candidates.length();i++){
            JSONObject q=candidates.optJSONObject(i);result.put(q);total+=q.optInt("weight");if(total>=200)break;
        }
        return result;
    }
    static JSONArray weightedCandidates(Context context) {
        JSONArray rows=new JSONArray();
        try(Cursor c=db(context).rawQuery("SELECT * FROM questions INDEXED BY weighted_questions WHERE weight>0 AND "+scope(context)+" ORDER BY weight DESC,id LIMIT 200",null)){
            while(c.moveToNext())rows.put(question(c));
        }
        return rows;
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
    static final class Timing {
        final long time;final double seconds;
        Timing(long time,double seconds){this.time=time;this.seconds=seconds;}
    }
    private static java.util.ArrayList<Timing> recentTimings(Context context) {
        java.util.ArrayList<Timing> timings=new java.util.ArrayList<>();
        try(Cursor c=db(context).rawQuery("SELECT answered_at,seconds FROM answer_history ORDER BY id DESC LIMIT 10",null)){
            while(c.moveToNext())timings.add(new Timing(c.getLong(0),c.getDouble(1)));
        }
        int dated=timings.size();
        if(dated<10)try(Cursor c=db(context).rawQuery("SELECT seconds FROM recent_answers ORDER BY id DESC LIMIT 10",null)){
            int index=0;while(c.moveToNext()){if(index++>=dated)timings.add(new Timing(0,c.getDouble(0)));}
        }
        LearningStore.appendRecentTimings(context,timings);
        java.util.Collections.sort(timings,(a,b)->Long.compare(b.time,a.time));
        return timings;
    }
    public static boolean hasAnswerTimer(Context context){return recentTimings(context).size()>=10;}
    public static double getAvgAnswerSeconds(Context context) {
        java.util.ArrayList<Timing> timings=recentTimings(context);int count=Math.min(10,timings.size());double sum=0;
        for(int i=0;i<count;i++)sum+=timings.get(i).seconds;
        return count==0?0:sum/count;
    }
    public static double getTimeMark1(Context context) {
        return hasAnswerTimer(context)?Math.max(0.1,getAvgAnswerSeconds(context)*1.1):Double.POSITIVE_INFINITY;
    }
    public static double getTimeMark2(Context context) {
        if(!hasAnswerTimer(context))return Double.POSITIVE_INFINITY;
        double avg=getAvgAnswerSeconds(context);
        return Math.max(Math.max(0.1,avg*1.1)+0.1,avg*2.0);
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
            long answeredAt=System.currentTimeMillis();
            String day=new java.text.SimpleDateFormat("yyyy-MM-dd",java.util.Locale.US).format(new java.util.Date(answeredAt));
            database.execSQL("INSERT INTO answer_history(question_id,answered_at,day,correct,expired,seconds,weight_before,weight_after,minutes) VALUES(?,?,?,?,?,?,?,?,?)",
                new Object[]{id,answeredAt,day,correct ? 1 : 0,expired ? 1 : 0,seconds,old,weight,correct ? Math.max(1,old) : 0});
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
            + " AND "+scope(context)+" ORDER BY id LIMIT 100 OFFSET ?",new String[]{""+(page*100)})) {
            while(c.moveToNext()) result.put(question(c));
        }
        return result;
    }
    public static int count(Context context,String filter) {
        try(Cursor c=db(context).rawQuery("SELECT COUNT(*) FROM questions WHERE " + where(filter)+" AND "+scope(context),null)) {
            c.moveToFirst(); return c.getInt(0);
        }
    }
    public static void reset(Context context) {
        SQLiteDatabase database=db(context);
        database.beginTransaction();
        try {
            database.execSQL("UPDATE questions SET weight=5, attempts=0, correct=0, shown_at=0, answered_at=0");
            database.delete("recent_answers",null,null);
            database.delete("answer_history",null,null);
            database.execSQL("UPDATE history_metadata SET started_at=?",new Object[]{System.currentTimeMillis()});
            database.setTransactionSuccessful();
        } finally { database.endTransaction(); }
    }
    public static JSONObject progress(Context context,int days) {
        JSONObject result=new JSONObject();
        SQLiteDatabase database=db(context);
        try (Cursor c=database.rawQuery("SELECT COUNT(*),COALESCE(SUM(weight=0),0),COALESCE(SUM(attempts>0 OR weight!=5),0),"
            +"COALESCE(SUM(attempts),0),COALESCE(SUM(correct),0) FROM questions WHERE "+scope(context),null)) {
            c.moveToFirst();
            result.put("total",c.getInt(0)).put("mastered",c.getInt(1)).put("seen",c.getInt(2))
                .put("attempts",c.getLong(3)).put("correct",c.getLong(4));
        } catch(org.json.JSONException e) { throw new IllegalStateException(e); }
        java.util.Calendar start=java.util.Calendar.getInstance();
        start.set(java.util.Calendar.HOUR_OF_DAY,0);start.set(java.util.Calendar.MINUTE,0);
        start.set(java.util.Calendar.SECOND,0);start.set(java.util.Calendar.MILLISECOND,0);
        start.add(java.util.Calendar.DATE,-Math.max(0,days-1));
        long since=days==0 ? 0 : start.getTimeInMillis();
        String historyScope=" FROM answer_history h JOIN questions q ON q.id=h.question_id WHERE h.answered_at>=? AND "+scope(context);
        try(Cursor c=database.rawQuery("SELECT COUNT(*),COALESCE(SUM(h.correct),0),COALESCE(AVG(h.seconds),0),"
            +"COUNT(DISTINCT h.day),COALESCE(SUM(h.minutes),0),COALESCE(SUM(h.weight_after=0 AND h.weight_before>0),0)"+historyScope,new String[]{""+since})) {
            c.moveToFirst();
            result.put("period_answers",c.getInt(0)).put("period_correct",c.getInt(1)).put("period_seconds",c.getDouble(2))
                .put("active_days",c.getInt(3)).put("minutes",c.getInt(4)).put("new_mastered",c.getInt(5));
            try(Cursor first=database.rawQuery("SELECT started_at FROM history_metadata LIMIT 1",null)) {
                first.moveToFirst();result.put("history_started",first.getLong(0));
            }
        } catch(org.json.JSONException e) { throw new IllegalStateException(e); }
        return result;
    }
    public static JSONArray difficult(Context context) {
        JSONArray result=new JSONArray();
        try(Cursor c=db(context).rawQuery("SELECT * FROM questions WHERE weight>0 AND attempts>0 AND "+scope(context)
            +" ORDER BY weight DESC,(attempts-correct) DESC,id LIMIT 5",null)) {
            while(c.moveToNext()) result.put(question(c));
        }
        return result;
    }
    public static JSONArray days(Context context,int days) {
        JSONArray result=new JSONArray();
        java.util.Calendar start=java.util.Calendar.getInstance();
        start.add(java.util.Calendar.DATE,-(days-1));
        String first=new java.text.SimpleDateFormat("yyyy-MM-dd",java.util.Locale.US).format(start.getTime());
        try(Cursor c=db(context).rawQuery("SELECT h.day,COUNT(*),SUM(h.correct),SUM(h.weight_after=0 AND h.weight_before>0) "
            +"FROM answer_history h JOIN questions q ON q.id=h.question_id WHERE h.day>=? AND "+scope(context)
            +" GROUP BY h.day ORDER BY h.day",new String[]{first})) {
            while(c.moveToNext()) result.put(new JSONObject().put("day",c.getString(0)).put("answers",c.getInt(1))
                .put("correct",c.getInt(2)).put("mastered",c.getInt(3)));
        } catch(org.json.JSONException e) { throw new IllegalStateException(e); }
        return result;
    }
    public static JSONArray history(Context context,int page) {
        JSONArray result=new JSONArray();
        try(Cursor c=db(context).rawQuery("SELECT q.a,q.b,h.answered_at,h.correct,h.expired,h.seconds,h.weight_before,h.weight_after "
            +"FROM answer_history h JOIN questions q ON q.id=h.question_id WHERE "+scope(context)
            +" ORDER BY h.id DESC LIMIT 30 OFFSET ?",new String[]{""+(page*30)})) {
            while(c.moveToNext()) result.put(new JSONObject().put("a",c.getInt(0)).put("b",c.getInt(1)).put("time",c.getLong(2))
                .put("correct",c.getInt(3)==1).put("expired",c.getInt(4)==1).put("seconds",c.getDouble(5))
                .put("before",c.getInt(6)).put("after",c.getInt(7)));
        } catch(org.json.JSONException e) { throw new IllegalStateException(e); }
        return result;
    }

}
