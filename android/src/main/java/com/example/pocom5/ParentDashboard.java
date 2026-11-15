package com.example.pocom5;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONObject;

/** Parent workspace: learning progress first, device administration in a separate tab. */
final class ParentDashboard {
    interface Actions {
        void leave(); void permissions(); void password(); void weights(); void lock(); void disable();
        String protectionStatus(); void profileSaved(boolean onboarding);
    }
    private final Activity host;
    private final LinearLayout root;
    private final Actions actions;
    private final ExecutorService reader=Executors.newSingleThreadExecutor();
    private LinearLayout content,selectionActions;
    private java.util.Set<String> draftModules;
    private int draftAge=-1,draftRange=-1;
    private String tab="Обзор";
    private String progressModule="multiplication";
    private int period=7, page=0, generation=0;
    private boolean closed=false, onboarding=false;

    ParentDashboard(Activity host,LinearLayout root,Actions actions) {
        this.host=host;this.root=root;this.actions=actions;
        java.util.Set<String> chosen=LearningStore.selected(host);
        if(!chosen.contains("multiplication")){
            JSONArray ms=LearningStore.modules(host);for(int i=0;i<ms.length();i++)if(chosen.contains(ms.optJSONObject(i).optString("id"))){progressModule=ms.optJSONObject(i).optString("id");break;}
        }
    }
    void open(boolean onboarding) {
        this.onboarding=onboarding;
        if(onboarding) tab="Темы";
        render();
    }
    void close() { closed=true;generation++;reader.shutdownNow(); }
    boolean back() {
        if(onboarding) return true;
        if(!"Обзор".equals(tab)) { tab="Обзор";render();return true; }
        return false;
    }
    private int dp(int n) { return UiStyle.dp(host,n); }
    private LinearLayout column() {
        LinearLayout view=new LinearLayout(host);view.setOrientation(LinearLayout.VERTICAL);return view;
    }
    private TextView text(String value,int size,int color,boolean bold) {
        TextView view=new TextView(host);view.setText(value);view.setTextSize(size);view.setTextColor(color);
        UiStyle.text(view,bold);return view;
    }
    private void gap(LinearLayout target,int height) {
        View gap=new View(host);target.addView(gap,new LinearLayout.LayoutParams(1,dp(height)));
    }
    private LinearLayout card(String title) {
        LinearLayout card=column();UiStyle.card(card);
        LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(-1,-2);params.bottomMargin=dp(14);
        content.addView(card,params);
        if(title!=null) card.addView(text(title,19,UiStyle.TEXT,true));
        return card;
    }
    private Button button(LinearLayout target,String title,boolean secondary,final Runnable action) {
        Button button=new Button(host);button.setText(title);UiStyle.button(button,secondary);
        button.setOnClickListener(v->action.run());target.addView(button);return button;
    }
    private String percent(long correct,long answers) {
        return answers==0 ? "—" : String.format(Locale.getDefault(),"%.0f%%",correct*100.0/answers);
    }
    private String date(long value) { return new SimpleDateFormat("d MMM yyyy",Locale.getDefault()).format(new Date(value)); }
    private void render() {
        if(closed) return;
        final int ticket=++generation;
        root.removeAllViews();
        root.addView(text(onboarding ? "Настроим занятия" : "Родителям",28,UiStyle.TEXT,true));
        root.addView(text(onboarding ? "Выберите возраст и направления" :
                ChildProfile.configured(host) ? "Ребёнку "+ChildProfile.age(host)+" лет · Направлений: "+LearningStore.selected(host).size() : "Выберите возраст во вкладке «Темы»",14,UiStyle.SECONDARY,false));
        ScrollView scroll=new ScrollView(host);scroll.setFillViewport(true);
        content=column();scroll.addView(content);
        root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        selectionActions=column();root.addView(selectionActions);
        if(!onboarding) {
            LinearLayout navigation=new LinearLayout(host);
            for(String name:new String[]{"Обзор","Темы","История","Настройки"}) {
                Button item=new Button(host);item.setText(name);UiStyle.button(item,true);item.setTextSize(11);
                item.setPadding(dp(2),dp(10),dp(2),dp(10));
                if(name.equals(tab)) { item.setBackground(UiStyle.surface(host,UiStyle.PALE_BLUE,UiStyle.BLUE,14));item.setTypeface(null,Typeface.BOLD); }
                item.setOnClickListener(v->{tab=name;page=0;render();});
                LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(0,-2,1);params.setMargins(dp(2),dp(6),dp(2),0);
                navigation.addView(item,params);
            }
            root.addView(navigation);
            button(root,"Вернуться к ребёнку",true,()->actions.leave());
        }
        if("Темы".equals(tab)) { lessons();return; }
        if("Настройки".equals(tab)) { settings();return; }
        if("Обзор".equals(tab)) {
            button(content,"Выбрать темы для ребёнка",false,()->{tab="Темы";render();});
            periods();
        }
        moduleChooser();
        if(!"multiplication".equals(progressModule)) {loadModule(ticket);return;}
        final LinearLayout target=content;
        final TextView loading=text("Загружаем прогресс…",16,UiStyle.SECONDARY,false);target.addView(loading);
        final int requestedPeriod=period, requestedPage=page;
        final String requestedTab=tab;
        reader.submit(()->{
            try {
                JSONObject stats=QuestionStore.progress(host,requestedPeriod);
                JSONArray rows="Обзор".equals(requestedTab) ? QuestionStore.difficult(host) : QuestionStore.history(host,requestedPage);
                JSONArray days="История".equals(requestedTab) ? QuestionStore.days(host,14) : new JSONArray();
                host.runOnUiThread(()->{
                    if(closed || ticket!=generation || host.isFinishing()) return;
                    target.removeView(loading);
                    if("Обзор".equals(requestedTab)) overview(stats,rows);else history(stats,rows,days);
                });
            } catch(Exception e) {
                android.util.Log.e("ParentDashboard","Cannot read progress",e);
                host.runOnUiThread(()->{
                    if(!closed && ticket==generation) {loading.setText("Не удалось загрузить статистику. Откройте раздел ещё раз.");}
                });
            }
        });
    }
    private void periods() {
        LinearLayout row=new LinearLayout(host);
        int[] values={7,30,0};String[] labels={"7 дней","30 дней","Всё время"};
        for(int i=0;i<values.length;i++) {
            final int value=values[i];Button item=new Button(host);item.setText(labels[i]);UiStyle.button(item,true);item.setTextSize(13);
            item.setEnabled(period!=value);item.setOnClickListener(v->{period=value;render();});
            row.addView(item,new LinearLayout.LayoutParams(0,-2,1));
        }
        content.addView(row);gap(content,12);
    }
    private void overview(JSONObject stats,JSONArray difficult) {
        int total=stats.optInt("total"),mastered=stats.optInt("mastered"),seen=stats.optInt("seen");
        LinearLayout mastery=card("Освоение выбранной программы");
        mastery.addView(text(mastered+" из "+total+" примеров",27,UiStyle.BLUE,true));
        ProgressBar progress=new ProgressBar(host,null,android.R.attr.progressBarStyleHorizontal);
        progress.setMax(Math.max(1,total));progress.setProgress(mastered);
        progress.setProgressTintList(android.content.res.ColorStateList.valueOf(UiStyle.BLUE));
        mastery.addView(progress,new LinearLayout.LayoutParams(-1,dp(12)));
        gap(mastery,8);
        mastery.addView(text("В работе: "+Math.max(0,seen-mastered)+" · Ещё не решались: "+Math.max(0,total-seen),14,UiStyle.SECONDARY,false));
        mastery.addView(text("Освоен = вес достиг нуля. Процент верных ответов показан отдельно.",13,UiStyle.SECONDARY,false));
        if(mastered==total) {
            button(mastery,"Выбрать следующий диапазон или повторение",false,()->{tab="Темы";render();});
        }
        int answers=stats.optInt("period_answers"),correct=stats.optInt("period_correct");
        LinearLayout recent=card(period==0 ? "Результаты за историю наблюдений" : "Результаты за "+period+" дней");
        recent.addView(text(percent(correct,answers)+" верных ответов",26,UiStyle.BLUE,true));
        recent.addView(text("Ответов: "+answers+" · Верных: "+correct+" · Ошибок и просрочек: "+(answers-correct),15,UiStyle.TEXT,false));
        recent.addView(text("Активных дней: "+stats.optInt("active_days")+" · Освоено за период: "+stats.optInt("new_mastered"),15,UiStyle.TEXT,false));
        recent.addView(text(answers==0 ? "Пока нет ответов за этот период. Начните с короткой тренировки." :
                String.format(Locale.getDefault(),"Средний ответ: %.1f с · Начислено доступа: %d мин",stats.optDouble("period_seconds"),stats.optInt("minutes")),14,UiStyle.SECONDARY,false));
        LinearLayout all=card("Весь накопленный результат");
        all.addView(text("Ответов: "+stats.optLong("attempts")+" · Верных: "+percent(stats.optLong("correct"),stats.optLong("attempts")),17,UiStyle.TEXT,true));
        all.addView(text("Ранее накопленные счётчики сохранены. Подробная история ведётся с "+date(stats.optLong("history_started"))+"; прежние ответы по дням восстановить нельзя.",13,UiStyle.SECONDARY,false));
        LinearLayout harder=card("На что обратить внимание");
        if(difficult.length()==0) harder.addView(text("Пока нет примеров для повторения. Они появятся после первых ответов.",15,UiStyle.SECONDARY,false));
        for(int i=0;i<difficult.length();i++) {
            JSONObject q=difficult.optJSONObject(i);
            harder.addView(text(q.optString("text")+"   ·   вес "+q.optInt("weight"),18,UiStyle.TEXT,true));
            harder.addView(text("Верно "+q.optInt("correct")+" из "+q.optInt("attempts")+". Чем выше вес, тем чаще пример возвращается в текущей выборке.",13,UiStyle.SECONDARY,false));
        }
        button(harder,"Все примеры и веса",true,()->actions.weights());
    }
    private void moduleChooser() {
        Spinner spinner=new Spinner(host);java.util.List<String> ids=new java.util.ArrayList<>(),titles=new java.util.ArrayList<>();
        ids.add("multiplication");titles.add("Таблица умножения");JSONArray modules=LearningStore.modules(host);
        for(int i=0;i<modules.length();i++){JSONObject m=modules.optJSONObject(i);ids.add(m.optString("id"));titles.add(m.optString("title"));}
        spinner.setAdapter(new ArrayAdapter<>(host,android.R.layout.simple_spinner_dropdown_item,titles));
        spinner.setSelection(Math.max(0,ids.indexOf(progressModule)));content.addView(spinner);
        spinner.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener(){
            public void onNothingSelected(android.widget.AdapterView<?> p){}
            public void onItemSelected(android.widget.AdapterView<?> p,View v,int pos,long id){if(!progressModule.equals(ids.get(pos))){progressModule=ids.get(pos);page=0;render();}}
        });
    }
    private void loadModule(int ticket) {
        final String id=progressModule;final boolean historyTab="История".equals(tab);final int days=period;
        TextView loading=text("Загружаем прогресс…",16,UiStyle.SECONDARY,false);content.addView(loading);
        reader.submit(()->{
            try {
                String summary=LearningStore.summary(host,id,days);JSONArray rows=historyTab?LearningStore.history(host,id):LearningStore.weights(host,id);
                host.runOnUiThread(()->{
                    if(closed||ticket!=generation||host.isFinishing())return;content.removeView(loading);
                    JSONObject module=LearningStore.find(host,id);LinearLayout totals=card(module.optString("title"));
                    totals.addView(text(summary,18,UiStyle.TEXT,true));
                    totals.addView(text("Освоен = вес 0. Смена возраста и выбранных направлений сохраняет ответы. В статистике показан весь набор модуля.",13,UiStyle.SECONDARY,false));
                    if(historyTab){
                        LinearLayout history=card("Последние 30 ответов");
                        if(rows.length()==0)history.addView(text("Ответов пока нет.",16,UiStyle.SECONDARY,false));
                        for(int i=0;i<rows.length();i++){
                            JSONObject row=rows.optJSONObject(i);String prompt=row.optString("task");JSONArray qs=module.optJSONArray("questions");
                            for(int j=0;j<qs.length();j++)if(qs.optJSONObject(j).optString("id").equals(prompt)){prompt=qs.optJSONObject(j).optString("prompt");break;}
                            history.addView(text(prompt,16,UiStyle.TEXT,true));
                            history.addView(text(new SimpleDateFormat("dd.MM HH:mm",Locale.getDefault()).format(new Date(row.optLong("time")))+" · "+(row.optBoolean("expired")?"Время вышло":row.optBoolean("correct")?"Верно":"Ошибка")+" · вес "+row.optInt("before")+" → "+row.optInt("after"),13,UiStyle.SECONDARY,false));
                        }
                    }else{
                        LinearLayout weights=card("Задания и текущие веса");boolean complete=true;
                        for(int i=0;i<rows.length();i++){
                            JSONObject row=rows.optJSONObject(i);if(row.optInt("weight")>0)complete=false;
                            weights.addView(text(row.optString("text"),16,UiStyle.TEXT,true));
                            weights.addView(text("Вес: "+row.optInt("weight")+" · Верно "+row.optInt("correct")+" из "+row.optInt("attempts"),13,UiStyle.SECONDARY,false));
                        }
                        button(totals,complete?"Начать модуль заново":"Сбросить ответы этого модуля",true,()->new AlertDialog.Builder(host).setTitle("Сбросить модуль?")
                            .setMessage("Веса вернутся к 5, история этого модуля будет удалена. Другие направления и начисленное время сохранятся.")
                            .setNegativeButton("Отмена",null).setPositiveButton("Сбросить",(d,w)->{LearningStore.reset(host,id);render();}).show());
                    }
                });
            }catch(Exception e){android.util.Log.e("ParentDashboard","Module progress",e);host.runOnUiThread(()->{if(!closed&&ticket==generation)loading.setText("Не удалось загрузить прогресс. Откройте раздел снова.");});}
        });
    }
    private void previewTheme(JSONObject entry) {
        LinearLayout body=column();body.setPadding(dp(16),dp(8),dp(16),dp(16));
        if(entry==null) {
            body.addView(text("Примеры от 0 × 0 до "+draftRange+" × "+draftRange+". Всего "+((draftRange+1)*(draftRange+1))+" вопросов.",16,UiStyle.TEXT,false));
            for(int max=0;max<=2;max++){
                for(int a=0;a<=max;a++)body.addView(text(a+" × "+max+" = ?",18,UiStyle.TEXT,false));
                for(int b=max-1;b>=0;b--)body.addView(text(max+" × "+b+" = ?",18,UiStyle.TEXT,false));
            }
            body.addView(text("Далее — примеры с большими множителями. Веса и результаты доступны в «Обзоре».",14,UiStyle.SECONDARY,false));
        }else{
            JSONArray qs=entry.optJSONArray("questions");
            for(int i=0;i<qs.length();i++){
                JSONObject q=qs.optJSONObject(i);body.addView(text((i+1)+". "+q.optString("prompt"),16,UiStyle.TEXT,true));
                if(!q.optString("visual").isEmpty()&&!"sizes".equals(q.optString("visual")))body.addView(text(q.optString("visual"),22,UiStyle.TEXT,false));
                JSONArray options=q.optJSONArray("options");
                StringBuilder labels=new StringBuilder();for(int j=0;j<options.length();j++){if(j>0)labels.append(" · ");labels.append(options.optString(j));}
                body.addView(text("Варианты: "+labels,14,UiStyle.SECONDARY,false));
                gap(body,12);
            }
        }
        ScrollView scroll=new ScrollView(host);scroll.addView(body);
        new AlertDialog.Builder(host).setTitle(entry==null?"Таблица умножения":entry.optString("title"))
            .setView(scroll).setPositiveButton("Закрыть",null).show();
    }
    private void lessons() {
        if(draftModules==null){draftModules=LearningStore.selected(host);draftAge=ChildProfile.age(host);draftRange=ChildProfile.range(host);}
        JSONArray available=LearningStore.modules(host);
        LinearLayout profile=card("Возраст ребёнка");Spinner age=new Spinner(host);
        String[] ages=new String[15];for(int i=0;i<15;i++)ages[i]=(i+3)+" лет";
        age.setAdapter(new ArrayAdapter<>(host,android.R.layout.simple_spinner_dropdown_item,ages));
        age.setSelection(draftAge-3);profile.addView(age);
        profile.addView(text("Возраст помогает подобрать темы. Любую тему можно включить вручную.",14,UiStyle.SECONDARY,false));
        age.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener(){
            public void onNothingSelected(android.widget.AdapterView<?> p){}
            public void onItemSelected(android.widget.AdapterView<?> p,View v,int pos,long id){draftAge=pos+3;}
        });
        LinearLayout controls=card("Темы для ребёнка");
        controls.addView(text("Отметьте блоки вопросов и нажмите «Сохранить темы». Снятая отметка скрывает тему у ребёнка, сохраняя её прогресс.",15,UiStyle.SECONDARY,false));
        java.util.Map<String,CheckBox> checks=new java.util.LinkedHashMap<>();
        button(controls,"Подобрать по возрасту",true,()->{
            int years=age.getSelectedItemPosition()+3;
            for(CheckBox check:checks.values())check.setChecked(false);
            checks.get("multiplication").setChecked(years>=7);
            for(int i=0;i<available.length();i++){JSONObject m=available.optJSONObject(i);checks.get(m.optString("id")).setChecked(LearningStore.recommended(m,years));}
        });
        button(controls,"Выбрать все темы",true,()->{for(CheckBox check:checks.values())check.setChecked(true);});
        button(controls,"Снять все отметки",true,()->{for(CheckBox check:checks.values())check.setChecked(false);});
        for(int minimum:new int[]{3,5,7,9,11,13}){
            LinearLayout heading=card("Темы от "+minimum+" лет");
            heading.addView(text("Рекомендация по возрасту, без ограничения доступа",12,UiStyle.SECONDARY,false));
            if(minimum==7){
                LinearLayout block=card(null);CheckBox check=new CheckBox(host);check.setText("Таблица умножения");check.setTextColor(UiStyle.TEXT);check.setMinHeight(dp(52));block.addView(check);checks.put("multiplication",check);
                block.addView(text("Примеры от 0 × 0 до выбранного диапазона. Порядок — от простого к сложному.",14,UiStyle.SECONDARY,false));
                button(block,"Посмотреть вопросы",true,()->previewTheme(null));
            }
            for(int i=0;i<available.length();i++){
                JSONObject entry=available.optJSONObject(i);if(entry.optInt("minAge")!=minimum)continue;
                LinearLayout block=card(null);CheckBox check=new CheckBox(host);check.setText(entry.optString("title"));check.setTextColor(UiStyle.TEXT);check.setMinHeight(dp(52));block.addView(check);checks.put(entry.optString("id"),check);
                block.addView(text(entry.optString("description")+"\nВопросов: "+entry.optJSONArray("questions").length(),14,UiStyle.SECONDARY,false));
                button(block,"Посмотреть вопросы",true,()->previewTheme(entry));
            }
        }
        for(java.util.Map.Entry<String,CheckBox> e:checks.entrySet())e.getValue().setChecked(draftModules.contains(e.getKey()));
        LinearLayout multiplication=card("Диапазон таблицы умножения");RadioGroup ranges=new RadioGroup(host);
        for(int value:new int[]{10,20,100}){
            RadioButton option=new RadioButton(host);option.setId(value);option.setText("До "+value+" · "+((value+1)*(value+1))+" вопросов");option.setTextColor(UiStyle.TEXT);option.setMinHeight(dp(48));ranges.addView(option);
        }
        ranges.check(draftRange);multiplication.addView(ranges);
        multiplication.addView(text("Изменение диапазона сохраняет веса и историю остальных примеров.",13,UiStyle.SECONDARY,false));
        button(multiplication,"Подобрать диапазон по возрасту",true,()->ranges.check(ChildProfile.recommendedRange(age.getSelectedItemPosition()+3)));
        TextView count=text("",14,UiStyle.BLUE,true);selectionActions.addView(count);
        Button save=button(selectionActions,onboarding?"Сохранить темы и продолжить":"Сохранить темы",false,()->{
            if(draftModules.isEmpty())return;
            ChildProfile.save(host,age.getSelectedItemPosition()+3,draftRange);LearningStore.select(host,draftModules);
            if(!draftModules.contains(progressModule))progressModule=draftModules.iterator().next();
            actions.profileSaved(onboarding);
            if(!onboarding){tab="Обзор";render();}
        });
        Runnable update=()->{
            draftModules.clear();int questions=0;
            for(java.util.Map.Entry<String,CheckBox> e:checks.entrySet())if(e.getValue().isChecked())draftModules.add(e.getKey());
            if(draftModules.contains("multiplication"))questions+=(draftRange+1)*(draftRange+1);
            for(int i=0;i<available.length();i++){JSONObject m=available.optJSONObject(i);if(draftModules.contains(m.optString("id")))questions+=m.optJSONArray("questions").length();}
            count.setText(draftModules.isEmpty()?"Выберите хотя бы одну тему":"Выбрано тем: "+draftModules.size()+" · Вопросов: "+questions);
            save.setEnabled(!draftModules.isEmpty());multiplication.setVisibility(draftModules.contains("multiplication")?View.VISIBLE:View.GONE);
        };
        for(CheckBox check:checks.values())check.setOnCheckedChangeListener((b,checked)->update.run());
        ranges.setOnCheckedChangeListener((group,id)->{draftRange=id;update.run();});
        if(onboarding&&!ChildProfile.configured(host)){
            int years=age.getSelectedItemPosition()+3;
            for(java.util.Map.Entry<String,CheckBox> e:checks.entrySet())e.getValue().setChecked("multiplication".equals(e.getKey())?years>=7:LearningStore.recommended(LearningStore.find(host,e.getKey()),years));
        }
        update.run();
    }
    private void history(JSONObject stats,JSONArray rows,JSONArray days) {
        LinearLayout chart=card("Активность за последние 14 дней");
        java.util.Map<String,JSONObject> byDate=new java.util.HashMap<>();int maximum=1;
        for(int i=0;i<days.length();i++) {JSONObject item=days.optJSONObject(i);byDate.put(item.optString("day"),item);maximum=Math.max(maximum,item.optInt("answers"));}
        java.util.Calendar day=java.util.Calendar.getInstance();day.add(java.util.Calendar.DATE,-13);
        SimpleDateFormat key=new SimpleDateFormat("yyyy-MM-dd",Locale.US),label=new SimpleDateFormat("dd.MM",Locale.getDefault());
        for(int i=0;i<14;i++) {
            JSONObject item=byDate.get(key.format(day.getTime()));int answers=item==null ? 0 : item.optInt("answers");
            LinearLayout row=new LinearLayout(host);row.setGravity(Gravity.CENTER_VERTICAL);
            TextView date=text(label.format(day.getTime()),12,UiStyle.SECONDARY,false);row.addView(date,new LinearLayout.LayoutParams(dp(48),-2));
            ProgressBar bar=new ProgressBar(host,null,android.R.attr.progressBarStyleHorizontal);bar.setMax(maximum);bar.setProgress(answers);
            bar.setProgressTintList(android.content.res.ColorStateList.valueOf(UiStyle.BLUE));
            row.addView(bar,new LinearLayout.LayoutParams(0,dp(10),1));
            TextView count=text("  "+answers,12,UiStyle.TEXT,false);row.addView(count,new LinearLayout.LayoutParams(dp(52),-2));chart.addView(row);
            day.add(java.util.Calendar.DATE,1);
        }
        chart.addView(text("Числа справа — ответы за день. История началась "+date(stats.optLong("history_started"))+". Даты до её начала не означают пропуск занятий.",12,UiStyle.SECONDARY,false));
        LinearLayout recent=card("Последние ответы · страница "+(page+1));
        if(rows.length()==0) recent.addView(text("Ответов пока нет.",15,UiStyle.SECONDARY,false));
        SimpleDateFormat time=new SimpleDateFormat("dd.MM HH:mm",Locale.getDefault());
        for(int i=0;i<rows.length();i++) {
            JSONObject item=rows.optJSONObject(i);
            recent.addView(text(item.optInt("a")+" × "+item.optInt("b")+"   "+(item.optBoolean("expired") ? "Время вышло" : item.optBoolean("correct") ? "Верно" : "Ошибка"),17,item.optBoolean("correct") ? UiStyle.SUCCESS : UiStyle.ERROR,true));
            recent.addView(text(time.format(new Date(item.optLong("time")))+String.format(Locale.getDefault()," · %.1f с · вес %d → %d",item.optDouble("seconds"),item.optInt("before"),item.optInt("after")),13,UiStyle.SECONDARY,false));
        }
        Button previous=button(recent,"Более новые",true,()->{page--;render();});previous.setEnabled(page>0);
        Button next=button(recent,"Более ранние",true,()->{page++;render();});next.setEnabled((page+1)*30<QuestionStore.progress(host,0).optInt("period_answers"));
    }
    private void settings() {
        LinearLayout protection=card("Работа приложения");
        protection.addView(text(actions.protectionStatus(),15,UiStyle.SECONDARY,false));
        button(protection,"Разрешения и фоновая работа",true,()->actions.permissions());
        LinearLayout security=card("Доступ родителя");
        button(security,"Изменить пароль",true,()->actions.password());
        button(security,"Заблокировать экран телефона",true,()->actions.lock());
        LinearLayout data=card("Управление данными");
        data.addView(text("Сброс относится ко всей таблице 0–100, а не только к текущему диапазону. Он удалит историю и вернёт веса к 5. Начисленное время доступа сохранится.",14,UiStyle.SECONDARY,false));
        Button reset=button(data,"Сбросить весь прогресс",true,()->new AlertDialog.Builder(host).setTitle("Удалить историю и начать заново?")
            .setMessage("Будут очищены результаты всех примеров. Отменить сброс нельзя.")
            .setNegativeButton("Отмена",null).setPositiveButton("Сбросить",(dialog,which)->{
                QuestionStore.reset(host);tab="Обзор";page=0;render();
            }).show());reset.setTextColor(UiStyle.ERROR);
        LinearLayout removal=card("Отключение защиты");
        removal.addView(text("После отключения защиты приложение можно удалить штатными средствами Android.",14,UiStyle.SECONDARY,false));
        Button disable=button(removal,"Снять защиту",true,()->actions.disable());disable.setTextColor(UiStyle.ERROR);
    }
}
