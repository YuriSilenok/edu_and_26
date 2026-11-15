package com.example.pocom5;

import android.app.Activity;
import android.os.Handler;
import android.os.SystemClock;
import android.view.View;
import android.widget.*;
import org.json.*;
import java.util.*;

/** Child-only catalogue and finite, locally checked choice exercises. */
final class LearningSession {
    interface Actions {void multiplication();void parent();void home();void reward(int minutes);}
    private final Activity host;private final LinearLayout root;private final Actions actions;
    private final BundledAudio audio;private final Handler handler=new Handler();
    private JSONObject module,question;private boolean closed,answered,remembering,playing;
    private long started,paused,audioStart;private int generation;
    LearningSession(Activity host,LinearLayout root,Actions actions){this.host=host;this.root=root;this.actions=actions;audio=new BundledAudio(host);}
    private TextView text(String value,int size){TextView t=new TextView(host);t.setText(value);t.setTextSize(size);t.setTextColor(UiStyle.TEXT);UiStyle.text(t,size>=22);return t;}
    private LinearLayout page(String title){root.removeAllViews();root.addView(text(title,27));ScrollView scroll=new ScrollView(host);LinearLayout body=new LinearLayout(host);body.setOrientation(1);scroll.addView(body);root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));return body;}
    private Button button(LinearLayout target,String title,Runnable click){Button b=new Button(host);b.setText(title);UiStyle.button(b,true);b.setOnClickListener(v->click.run());target.addView(b);return b;}
    void catalog(){
        if(closed)return;generation++;audio.stop();handler.removeCallbacksAndMessages(null);module=null;question=null;
        LinearLayout body=page("Мои занятия");Set<String> selected=LearningStore.selected(host);
        body.addView(text("Выбери занятие. Задание можно послушать по кнопке 🔊.",17));
        if(selected.contains("multiplication"))button(body,"Таблица умножения",()->{close();actions.multiplication();});
        JSONArray ms=LearningStore.modules(host);int available=selected.contains("multiplication")?1:0;
        for(int i=0;i<ms.length();i++){
            JSONObject m=ms.optJSONObject(i);if(!selected.contains(m.optString("id")))continue;available++;
            button(body,m.optString("title"),()->{module=m;next();});
            button(body,"🔊 О занятии",()->play("module_"+m.optString("id")));
            body.addView(text(m.optString("description"),14));
        }
        if(available==0)body.addView(text("Родитель пока не выбрал занятия.",18));
        button(root,"Родителям",()->actions.parent());button(root,"На главный экран",()->{close();actions.home();});
    }
    private void play(String asset){
        audio.stop();playing=true;audioStart=SystemClock.elapsedRealtime();
        audio.play(()->{if(playing){paused+=SystemClock.elapsedRealtime()-audioStart;playing=false;}},asset);
    }
    private void next(){
        if(closed)return;audio.stop();handler.removeCallbacksAndMessages(null);int ticket=++generation;
        question=LearningStore.pick(host,module);answered=false;remembering=false;paused=0;
        LinearLayout body=page(module.optString("title"));
        if(question==null){body.addView(text("Все задания модуля освоены! Родитель может выбрать другое направление или сбросить ответы этого модуля.",20));button(root,"Другие занятия",this::catalog);button(root,"Родителям",()->actions.parent());return;}
        final JSONObject current=question;
        body.addView(text(current.optString("prompt"),22));
        button(body,"🔊 Послушать задание",()->play(current.optString("audio")));
        TextView visual=text(current.optString("visual"),36);visual.setGravity(android.view.Gravity.CENTER);if(!current.optString("visual").isEmpty())body.addView(visual);
        LinearLayout options=new LinearLayout(host);options.setOrientation(1);body.addView(options);
        JSONArray values=current.optJSONArray("options");
        for(int i=0;i<values.length();i++) {
            final int index=i;String label=values.optString(i);Button b=button(options,(i+1)+". "+label,()->submit(index,body,options));b.setMinHeight(UiStyle.dp(host,64));
            if("sizes".equals(current.optString("visual"))){visual.setVisibility(View.GONE);b.setText("●");b.setTextSize(label.startsWith("маленький")?22:label.startsWith("средний")?36:52);b.setContentDescription(label);}
            Map<String,Integer> colors=new HashMap<>();colors.put("красный",0xffc62828);colors.put("синий",0xff185bcd);colors.put("зелёный",0xff228640);colors.put("жёлтый",0xffffdc35);
            if("perception".equals(module.optString("id")) && colors.containsKey(label)){b.setText("●");b.setTextSize(44);b.setTextColor(colors.get(label));b.setContentDescription(label);}
        }
        started=SystemClock.elapsedRealtime();
        if(current.optBoolean("memory")){
            remembering=true;options.setVisibility(View.GONE);visual.setTextSize(40);
            // Hide after the child explicitly starts, so playback cannot reveal the sequence again.
            Button begin=button(body,"Запомнил — выбрать ответ",()->{
                if(closed||ticket!=generation)return;audio.stop();remembering=false;visual.setVisibility(View.GONE);options.setVisibility(View.VISIBLE);started=SystemClock.elapsedRealtime();paused=0;
            });
            // The button itself is narrated by the task recording.
        }
        button(root,"Другие занятия",this::catalog);button(root,"Родителям",()->actions.parent());
    }
    private void submit(int index,LinearLayout body,LinearLayout options){
        if(closed||answered||remembering)return;audio.stop();
        double seconds=Math.max(0,SystemClock.elapsedRealtime()-started-paused)/1000.0;
        try {
            JSONObject result=LearningStore.answer(host,module,question,index,seconds);int minutes=result.optInt("minutes");answered=true;
            for(int i=0;i<options.getChildCount();i++)options.getChildAt(i).setEnabled(false);
            boolean correct=result.optBoolean("correct"),expired=result.optBoolean("expired");actions.reward(minutes);
            body.addView(text(correct?"Верно! +"+minutes+" мин":(expired?"Время ответа вышло. ":"Попробуем разобраться. ")+question.optString("explanation"),20));
            button(body,"🔊 Послушать объяснение",()->play(question.optString("feedbackAudio")));
            button(body,"Следующее задание",this::next);
        }catch(Exception e){android.util.Log.e("LearningSession","Answer could not be saved",e);Toast.makeText(host,"Не удалось сохранить ответ. Повторите попытку.",Toast.LENGTH_LONG).show();}
    }
    boolean back(){if(module!=null){catalog();return true;}return false;}
    void pause(){audio.stop();}
    void close(){if(closed)return;closed=true;generation++;handler.removeCallbacksAndMessages(null);audio.stop();}
}
