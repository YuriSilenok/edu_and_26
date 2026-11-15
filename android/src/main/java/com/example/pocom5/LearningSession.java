package com.example.pocom5;

import android.app.Activity;
import android.os.Handler;
import android.os.SystemClock;
import android.view.View;
import android.widget.*;
import org.json.*;
import java.util.*;

/** Text-only choice exercise from the shared question stream. */
final class LearningSession {
    interface Actions {void next();void parent();void home();void reward(int minutes);}
    private final Activity host;private final LinearLayout root;private final Actions actions;
    private final Handler handler=new Handler();
    private JSONObject module,question;private boolean closed,answered,remembering;
    private long started;private int generation;
    LearningSession(Activity host,LinearLayout root,Actions actions){this.host=host;this.root=root;this.actions=actions;}
    private TextView text(String value,int size){TextView t=new TextView(host);t.setText(value);t.setTextSize(size);t.setTextColor(UiStyle.TEXT);UiStyle.text(t,size>=22);return t;}
    private LinearLayout page(String title){root.removeAllViews();root.addView(text(title,23));ScrollView scroll=new ScrollView(host);LinearLayout body=new LinearLayout(host);body.setOrientation(1);scroll.addView(body);root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));return body;}
    private Button button(LinearLayout target,String title,Runnable click){Button b=new Button(host);b.setText(title);UiStyle.compactButton(b,true);b.setOnClickListener(v->click.run());target.addView(b);return b;}
    void show(JSONObject selected){
        if(closed)return;handler.removeCallbacksAndMessages(null);int ticket=++generation;
        question=selected;module=LearningStore.find(host,question.optString("module_id"));answered=false;remembering=false;
        LinearLayout body=page(module.optString("title"));
        final JSONObject current=question;
        body.addView(text(current.optString("prompt"),20));
        TextView visual=text(current.optString("visual"),32);visual.setGravity(android.view.Gravity.CENTER);if(!current.optString("visual").isEmpty())body.addView(visual);
        LinearLayout options=new LinearLayout(host);options.setOrientation(1);body.addView(options);
        JSONArray values=current.optJSONArray("options");
        for(int i=0;i<values.length();i++) {
            final int index=i;String label=values.optString(i);Button b=button(options,(i+1)+". "+label,()->submit(index,body,options));b.setMinHeight(UiStyle.dp(host,48));
            if("sizes".equals(current.optString("visual"))){visual.setVisibility(View.GONE);b.setText("●");b.setTextSize(label.startsWith("маленький")?22:label.startsWith("средний")?36:52);b.setContentDescription(label);}
            Map<String,Integer> colors=new HashMap<>();colors.put("красный",0xffc62828);colors.put("синий",0xff185bcd);colors.put("зелёный",0xff228640);colors.put("жёлтый",0xffffdc35);
            if("perception".equals(module.optString("id")) && colors.containsKey(label)){b.setText("●");b.setTextSize(44);b.setTextColor(colors.get(label));b.setContentDescription(label);}
        }
        started=SystemClock.elapsedRealtime();
        if(current.optBoolean("memory")){
            remembering=true;options.setVisibility(View.GONE);visual.setTextSize(40);
            // Start measuring after the memorized sample is hidden.
            Button begin=button(body,"Запомнил — выбрать ответ",()->{
                if(closed||ticket!=generation)return;remembering=false;visual.setVisibility(View.GONE);options.setVisibility(View.VISIBLE);started=SystemClock.elapsedRealtime();
            });
        }
        LinearLayout controls=new LinearLayout(host);root.addView(controls);
        Button home=button(controls,"Завершить",()->actions.home());home.setLayoutParams(new LinearLayout.LayoutParams(0,-2,1));
        Button parent=button(controls,"Родителям",()->actions.parent());parent.setLayoutParams(new LinearLayout.LayoutParams(0,-2,1));
    }
    private void submit(int index,LinearLayout body,LinearLayout options){
        if(closed||answered||remembering)return;
        double seconds=Math.max(0,SystemClock.elapsedRealtime()-started)/1000.0;
        try {
            JSONObject result=LearningStore.answer(host,module,question,index,seconds);int minutes=result.optInt("minutes");answered=true;
            for(int i=0;i<options.getChildCount();i++)options.getChildAt(i).setEnabled(false);
            boolean correct=result.optBoolean("correct"),expired=result.optBoolean("expired");actions.reward(minutes);
            body.addView(text(correct?"Верно! +"+minutes+" мин":(expired?"Время ответа вышло. ":"Попробуем разобраться. ")+question.optString("explanation"),20));
            Button next=button(root,"Следующее задание",()->actions.next());UiStyle.compactButton(next,false);
            root.removeView(next);root.addView(next,root.getChildCount()-1);
        }catch(Exception e){android.util.Log.e("LearningSession","Answer could not be saved",e);Toast.makeText(host,"Не удалось сохранить ответ. Повторите попытку.",Toast.LENGTH_LONG).show();}
    }
    void close(){if(closed)return;closed=true;generation++;handler.removeCallbacksAndMessages(null);}
}
