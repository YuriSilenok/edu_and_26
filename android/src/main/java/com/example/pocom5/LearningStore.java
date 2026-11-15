package com.example.pocom5;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import org.json.*;
import java.util.*;
import java.io.*;

/** Versioned asset catalogue; weights and dated answers stay in SQLite, never in assets. */
final class LearningStore {
    private static JSONArray catalog;
    private static Helper helper;
    static synchronized JSONArray modules(Context c) {
        if(catalog==null) try(InputStream in=c.getAssets().open("curriculum/modules.json")) {
            ByteArrayOutputStream out=new ByteArrayOutputStream();byte[] buffer=new byte[8192];int n;
            while((n=in.read(buffer))!=-1) out.write(buffer,0,n);
            catalog=new JSONArray(out.toString("UTF-8"));
        } catch(Exception e) {throw new IllegalStateException("Не удалось открыть каталог",e);}
        return catalog;
    }
    /** Presentation order only: question IDs and the per-topic difficulty order stay unchanged. */
    static JSONArray topics(Context c) {
        ArrayList<JSONObject> items=new ArrayList<>();
        try {items.add(new JSONObject().put("id","multiplication").put("title","Таблица умножения").put("minAge",7));}
        catch(JSONException e){throw new IllegalStateException(e);}
        JSONArray modules=modules(c);for(int i=0;i<modules.length();i++)items.add(modules.optJSONObject(i));
        Collections.sort(items,(a,b)->Integer.compare(a.optInt("minAge"),b.optInt("minAge")));
        return new JSONArray(items);
    }
    private static class Helper extends SQLiteOpenHelper {
        Helper(Context c) {super(c,"learning.db",null,1);setWriteAheadLoggingEnabled(true);}
        public void onCreate(SQLiteDatabase d) {
            d.execSQL("CREATE TABLE tasks(id TEXT PRIMARY KEY,module TEXT NOT NULL,ordinal INTEGER NOT NULL,weight INTEGER NOT NULL DEFAULT 5,attempts INTEGER NOT NULL DEFAULT 0,correct INTEGER NOT NULL DEFAULT 0)");
            d.execSQL("CREATE INDEX active_tasks ON tasks(module,ordinal,weight) WHERE weight>0");
            d.execSQL("CREATE TABLE answers(id INTEGER PRIMARY KEY AUTOINCREMENT,task TEXT NOT NULL,module TEXT NOT NULL,time INTEGER NOT NULL,correct INTEGER NOT NULL,expired INTEGER NOT NULL,seconds REAL NOT NULL,before_weight INTEGER NOT NULL,after_weight INTEGER NOT NULL,minutes INTEGER NOT NULL)");
            d.execSQL("CREATE INDEX answer_module_time ON answers(module,time)");
        }
        public void onOpen(SQLiteDatabase d){super.onOpen(d);d.execSQL("CREATE INDEX IF NOT EXISTS weighted_tasks ON tasks(module,weight DESC,ordinal) WHERE weight>0");}
        public void onUpgrade(SQLiteDatabase d,int old,int next) { }
    }
    private static synchronized SQLiteDatabase db(Context c) {
        if(helper==null) {
            helper=new Helper(c.getApplicationContext());SQLiteDatabase d=helper.getWritableDatabase();d.beginTransaction();
            try {
                JSONArray ms=modules(c);
                for(int i=0;i<ms.length();i++) {JSONObject m=ms.optJSONObject(i);JSONArray qs=m.optJSONArray("questions");
                    for(int j=0;j<qs.length();j++) d.execSQL("INSERT OR IGNORE INTO tasks(id,module,ordinal) VALUES(?,?,?)",new Object[]{qs.optJSONObject(j).optString("id"),m.optString("id"),j});
                }
                d.setTransactionSuccessful();
            } finally {d.endTransaction();}
        }
        return helper.getWritableDatabase();
    }
    static void initialize(Context c){db(c);}
    static boolean recommended(JSONObject m,int age) {
        int start=m.optInt("minAge");String id=m.optString("id");
        if(age<5)return start==3;
        if(age<7)return start==5||id.equals("quantity")||id.equals("attention");
        if(age<9)return start==7||id.equals("logic")||id.equals("memory");
        if(age<11)return start==9||start==7||id.equals("world");
        return start>=11||(start>=7&&Arrays.asList("russian","reading","english","algorithms","safety","finance","data").contains(id));
    }
    static Set<String> selected(Context c) {
        Set<String> saved=c.getSharedPreferences("child_profile",0).getStringSet("modules",null);
        return saved==null ? new HashSet<>(Arrays.asList("multiplication")) : new HashSet<>(saved);
    }
    static void select(Context c,Set<String> ids) {c.getSharedPreferences("child_profile",0).edit().putStringSet("modules",new HashSet<>(ids)).apply();}
    static JSONObject find(Context c,String id) {
        JSONArray ms=modules(c);for(int i=0;i<ms.length();i++) if(id.equals(ms.optJSONObject(i).optString("id"))) return ms.optJSONObject(i);return null;
    }
    static boolean hasQuestions(Context c) {
        Set<String> enabled=selected(c);
        if(enabled.contains("multiplication")&&QuestionStore.hasQuestions(c))return true;
        enabled.remove("multiplication");if(enabled.isEmpty())return false;
        String placeholders=android.text.TextUtils.join(",",Collections.nCopies(enabled.size(),"?"));
        try(Cursor rows=db(c).rawQuery("SELECT id FROM tasks WHERE weight>0 AND module IN ("+placeholders+") LIMIT 1",enabled.toArray(new String[0]))){return rows.moveToFirst();}
    }
    /** All enabled topics share one weight window. Equal weights are shuffled to mix topics. */
    static JSONArray selection(Context c) {
        Set<String> enabled=selected(c);ArrayList<JSONObject> candidates=new ArrayList<>();
        try {
            if(enabled.contains("multiplication")){
                JSONArray math=QuestionStore.weightedCandidates(c);
                for(int i=0;i<math.length();i++)candidates.add(math.optJSONObject(i).put("module_id","multiplication"));
            }
            JSONArray ms=modules(c);
            for(int i=0;i<ms.length();i++){
                JSONObject m=ms.optJSONObject(i);String id=m.optString("id");if(!enabled.contains(id))continue;
                try(Cursor rows=db(c).rawQuery("SELECT ordinal,weight,attempts,correct FROM tasks INDEXED BY weighted_tasks WHERE module=? AND weight>0 ORDER BY weight DESC,ordinal LIMIT 200",new String[]{id})){
                    while(rows.moveToNext()){
                        JSONObject q=new JSONObject().put("task",m.optJSONArray("questions").optJSONObject(rows.getInt(0)));
                        candidates.add(q.put("weight",rows.getInt(1)).put("module_id",id).put("attempts",rows.getInt(2)).put("correct",rows.getInt(3)));
                    }
                }
            }
        }catch(JSONException e){throw new IllegalStateException(e);}
        Collections.shuffle(candidates);
        Collections.sort(candidates,(a,b)->Integer.compare(b.optInt("weight"),a.optInt("weight")));
        JSONArray window=new JSONArray();int sum=0;
        for(JSONObject candidate:candidates){
            JSONObject q=candidate;JSONObject original=candidate.optJSONObject("task");
            if(original!=null)try{
                q=new JSONObject(original.toString()).put("module_id",candidate.optString("module_id"))
                    .put("weight",candidate.optInt("weight")).put("attempts",candidate.optInt("attempts")).put("correct",candidate.optInt("correct"));
            }catch(JSONException e){throw new IllegalStateException(e);}
            window.put(q);sum+=q.optInt("weight");if(sum>=200)break;
        }
        return window;
    }
    static JSONObject pickCombined(Context c) {
        JSONArray window=selection(c);int total=0;
        for(int i=0;i<window.length();i++)total+=window.optJSONObject(i).optInt("weight");
        if(total==0)return null;int roll=java.util.concurrent.ThreadLocalRandom.current().nextInt(total);
        for(int i=0;i<window.length();i++){JSONObject q=window.optJSONObject(i);roll-=q.optInt("weight");if(roll<0)return q;}
        throw new IllegalStateException();
    }
    static void appendRecentTimings(Context c,List<QuestionStore.Timing> result) {
        try(Cursor rows=db(c).rawQuery("SELECT time,seconds FROM answers ORDER BY id DESC LIMIT 10",null)){
            while(rows.moveToNext())result.add(new QuestionStore.Timing(rows.getLong(0),rows.getDouble(1)));
        }
    }
    static JSONObject answer(Context c,JSONObject m,JSONObject q,int selected,double seconds) {
        return answer(c,m,q,selected,seconds,false);
    }
    static JSONObject answer(Context c,JSONObject m,JSONObject q,int selected,double seconds,boolean forceExpired) {
        return recordAnswer(c,m,q,selected==q.optInt("answer"),seconds,forceExpired);
    }
    private static String normalized(String text,boolean russian) {
        String value=text.trim().toLowerCase(java.util.Locale.ROOT).replaceAll("\\s+"," ");
        return russian?value:value.replace('ё','е');
    }
    static JSONObject answerText(Context c,JSONObject m,JSONObject q,String text,double seconds,boolean expired) {
        boolean matches=false;
        if("number".equals(q.optString("answerMode"))){
            try{matches=new java.math.BigDecimal(text.trim().replace(',','.')).compareTo(new java.math.BigDecimal(q.optString("expectedAnswer").replace(',','.')))==0;}
            catch(NumberFormatException ignored){}
        }else{
            JSONArray accepted=q.optJSONArray("acceptedAnswers");boolean russian="russian".equals(m.optString("id"));
            String entered=normalized(text,russian);
            if(accepted!=null)for(int i=0;i<accepted.length();i++)if(entered.equals(normalized(accepted.optString(i),russian))){matches=true;break;}
        }
        return recordAnswer(c,m,q,matches,seconds,expired);
    }
    private static JSONObject recordAnswer(Context c,JSONObject m,JSONObject q,boolean matches,double seconds,boolean forceExpired) {
        if(Double.isNaN(seconds)||Double.isInfinite(seconds)||seconds<0)seconds=0;
        double[] marks={QuestionStore.getTimeMark1(c),QuestionStore.getTimeMark2(c)};
        SQLiteDatabase d=db(c);d.beginTransaction();
        try(Cursor row=d.rawQuery("SELECT weight FROM tasks WHERE id=?",new String[]{q.optString("id")})) {
            if(!row.moveToFirst() || row.getInt(0)==0)throw new IllegalStateException("Задание уже завершено");
            int old=row.getInt(0);
            boolean expired=forceExpired||seconds>marks[1],correct=!expired&&matches;
            int weight=Math.max(0,Math.min(1000,old+(expired?1:(correct?-1:1)+(seconds>marks[0]?1:0))));
            int minutes=correct?old:0;
            d.execSQL("UPDATE tasks SET weight=?,attempts=attempts+1,correct=correct+? WHERE id=?",new Object[]{weight,correct?1:0,q.optString("id")});
            d.execSQL("INSERT INTO answers(task,module,time,correct,expired,seconds,before_weight,after_weight,minutes) VALUES(?,?,?,?,?,?,?,?,?)",new Object[]{q.optString("id"),m.optString("id"),System.currentTimeMillis(),correct?1:0,expired?1:0,Math.max(0,seconds),old,weight,minutes});
            JSONObject result=new JSONObject();try{result.put("minutes",minutes).put("correct",correct).put("expired",expired).put("weight",weight);}catch(JSONException e){throw new IllegalStateException(e);}
            d.setTransactionSuccessful();return result;
        } finally{d.endTransaction();}
    }
    static String summary(Context c,String id,int days) {
        long since=days==0?0:System.currentTimeMillis()-days*86400000L;String total;
        try(Cursor r=db(c).rawQuery("SELECT COUNT(*),COALESCE(SUM(weight=0),0),COALESCE(SUM(attempts),0),COALESCE(SUM(correct),0) FROM tasks WHERE module=?",new String[]{id})) {
            r.moveToFirst();total="Освоено: "+r.getInt(1)+" / "+r.getInt(0)+" · Ответов всего: "+r.getInt(2);
        }
        try(Cursor r=db(c).rawQuery("SELECT COUNT(*),COALESCE(SUM(correct),0),COALESCE(SUM(minutes),0),COALESCE(AVG(seconds),0) FROM answers WHERE module=? AND time>=?",new String[]{id,""+since})) {
            r.moveToFirst();return total+"\nЗа "+(days==0?"всё время":days+" дней")+": "+r.getInt(0)+" ответов · "+(r.getInt(0)==0?"—":Math.round(r.getInt(1)*100.0/r.getInt(0))+"%")+" верных · +"+r.getInt(2)+" мин";
        }
    }
    static JSONArray weights(Context c,String id) {
        JSONArray result=new JSONArray();JSONObject m=find(c,id);
        try(Cursor r=db(c).rawQuery("SELECT ordinal,weight,attempts,correct FROM tasks WHERE module=? ORDER BY ordinal",new String[]{id})) {
            while(r.moveToNext()) try {JSONObject q=m.optJSONArray("questions").optJSONObject(r.getInt(0));result.put(new JSONObject().put("text",q.optString("prompt")).put("weight",r.getInt(1)).put("attempts",r.getInt(2)).put("correct",r.getInt(3)));}catch(JSONException e){throw new IllegalStateException(e);}
        }return result;
    }
    static JSONArray history(Context c,String id) {
        JSONArray result=new JSONArray();
        try(Cursor r=db(c).rawQuery("SELECT task,time,correct,before_weight,after_weight,expired FROM answers WHERE module=? ORDER BY id DESC LIMIT 30",new String[]{id})) {
            while(r.moveToNext())try{result.put(new JSONObject().put("task",r.getString(0)).put("time",r.getLong(1)).put("correct",r.getInt(2)==1).put("before",r.getInt(3)).put("after",r.getInt(4)).put("expired",r.getInt(5)==1));}catch(JSONException e){throw new IllegalStateException(e);}
        }return result;
    }
    static void reset(Context c,String id) {
        SQLiteDatabase d=db(c);d.beginTransaction();try {
            d.execSQL("UPDATE tasks SET weight=5,attempts=0,correct=0 WHERE module=?",new Object[]{id});d.delete("answers","module=?",new String[]{id});d.setTransactionSuccessful();
        }finally{d.endTransaction();}
    }
}
