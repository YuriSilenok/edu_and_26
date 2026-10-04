package com.example.pocom5;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Полноэкранная «мешающая» панель, которая перекрывает весь экран и просит
 * решить пример, когда разрешённое время использования телефона закончилось.
 *
 * Особенности:
 *  - поверх ВСЕХ окон (для TYPE_APPLICATION_OVERLAY / SYSTEM_ALERT_WINDOW);
 *  - содержит поле ввода ответа и кнопку «Проверить» — верный ответ даёт
 *    доступ к телефону (MainActivity продлевает время);
 *  - кнопки «назад»/закрытия перехватываются: панель нельзя просто закрыть;
 *  - убирается только когда время доступа продлено (в MainActivity).
 *
 * Ограничение Android: полностью «залочить» телефон обычное приложение не
 * может — пользователь может отключить разрешение «Поверх других приложений»
 * или перезагрузить устройство. Это навязчивая защита «от ребёнка», не киоск.
 */
public class BlockerOverlay {

    /** Колбэки в MainActivity. */
    public interface Callbacks {
        /** Верный/неверный ответ из панели. Проверка выполняется здесь. */
        void onBlockerAnswer(String text);
        /** Пользователь нажал «Родительский режим» (вход по паролю в MainActivity). */
        void onBlockerParentMode();
    }

    private final Activity activity;
    private final Callbacks callbacks;
    private final WindowManager wm;

    // Цвета (те же, что в buildPanel)
    private static final int COLOR_BG = Color.rgb(24, 26, 36);
    private static final int COLOR_ACCENT = Color.rgb(255, 159, 67);
    private static final int COLOR_TEXT = Color.rgb(240, 240, 240);
    private static final int COLOR_SUB = Color.rgb(170, 175, 190);
    private static final int COLOR_GREEN = Color.rgb(76, 200, 120);
    private static final int COLOR_RED = Color.rgb(230, 80, 80);

    private LinearLayout panel;
    private boolean shown = false;

    // Минуты доступа за верный ответ на текущий вопрос (обновляются из MainActivity)
    private int rewardMinutes = 5;
    private TextView rewardView;

    // Виджеты панели
    private EditText input;
    private Button submitBtn;
    private Button parentBtn;
    private TextView status;
    private TextView questionView;

    /** Проверка наличия права «поверх других приложений». */
    public static boolean canDrawOverlays(Context ctx) {
        return Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(ctx);
    }

    public BlockerOverlay(Activity activity, Callbacks callbacks) {
        this.activity = activity;
        this.callbacks = callbacks;
        this.wm = (WindowManager) activity.getSystemService(Context.WINDOW_SERVICE);
    }

    public boolean isShown() { return shown; }

    /** Открыть системный экран выдачи разрешения «Поверх других приложений». */
    public void requestOverlayPermission() {
        try {
            if (Build.VERSION.SDK_INT >= 23 && !Settings.canDrawOverlays(activity)) {
                Intent intent = new Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:" + activity.getPackageName()));
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                activity.startActivity(intent);
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    /**
     * Показать панель поверх всех окон.
     * questionText — пример для ввода (может быть null/пустым, тогда панель
     * просто просит «перейти к тесту», но лучше передавать вопрос).
     */
    public void show(final String questionText) {
        if (shown) {
            updateQuestionText(questionText);
            return;
        }
        if (!canDrawOverlays(activity)) {
            // Нет права «поверх окон» — просим выдать его (системный экран).
            requestOverlayPermission();
            return;
        }
        activity.runOnUiThread(new Runnable() {
            public void run() {
                buildPanel(questionText);
                try {
                    wm.addView(panel, makeLayoutParams());
                    shown = true;
                } catch (Exception e) {
                    e.printStackTrace();
                }
            }
        });
    }

    /** Убрать панель. */
    public void hide() {
        activity.runOnUiThread(new Runnable() {
            public void run() {
                if (!shown || panel == null) return;
                try {
                    wm.removeView(panel);
                } catch (Exception e) {
                    e.printStackTrace();
                }
                shown = false;
                panel = null;
            }
        });
    }

    /** Обновить текст примера, если панель уже показывается. */
    private void updateQuestion(String questionText) {
        if (panel == null || questionView == null) return;
        if (questionText != null && questionText.length() > 0) {
            questionView.setText(questionText);
        }
    }

    /** Публичный метод обновления текста примера (вызывается из MainActivity). */
    public void updateQuestionText(final String questionText) {
        activity.runOnUiThread(new Runnable() {
            public void run() {
                updateQuestion(questionText);
            }
        });
    }

    /** Задать, сколько минут принесёт верный ответ (обновляет подпись на панели). */
    public void setRewardMinutes(final int minutes) {
        rewardMinutes = Math.max(1, minutes);
        activity.runOnUiThread(new Runnable() {
            public void run() {
                updateRewardView();
            }
        });
    }

    private void updateRewardView() {
        if (rewardView != null) {
            rewardView.setText("+ " + rewardMinutes + " мин за верный ответ");
        }
    }

    /** Параметры окна: полноэкранный оверлей поверх всего. */
    private WindowManager.LayoutParams makeLayoutParams() {
        int type = Build.VERSION.SDK_INT >= 26
                ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                : WindowManager.LayoutParams.TYPE_PHONE;

        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                type,
                // Важно: БЕЗ FLAG_NOT_FOCUSABLE — окно должно получать
                // фокус ввода, иначе в EditText невозможно ввести текст
                // (клавиатура не откроется). FLAG_NOT_TOUCH_MODAL тоже не
                // используем: панель перехватывает все касания.
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        return lp;
    }

    /** Построение UI панели (в стиле MainActivity: тёмный фон, оранжевый акцент). */
    private void buildPanel(String questionText) {
        panel = new LinearLayout(activity);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackgroundColor(COLOR_BG);
        panel.setPadding(32, 48, 32, 32);

        TextView title = new TextView(activity);
        title.setText("⏰ Пора пройти тест");
        title.setTextSize(30);
        title.setTextColor(COLOR_ACCENT);
        title.setGravity(Gravity.CENTER);
        panel.addView(title);

        TextView sub = new TextView(activity);
        sub.setText("Разрешённое время использования телефона закончилось.\n"
                + "Реши пример, чтобы получить доступ.");
        sub.setTextSize(18);
        sub.setTextColor(COLOR_SUB);
        sub.setGravity(Gravity.CENTER);
        sub.setPadding(0, 16, 0, 24);
        panel.addView(sub);

        questionView = new TextView(activity);
        questionView.setTextSize(40);
        questionView.setTextColor(COLOR_TEXT);
        questionView.setGravity(Gravity.CENTER);
        questionView.setPadding(0, 24, 0, 12);
        panel.addView(questionView);

        rewardView = new TextView(activity);
        rewardView.setTextSize(20);
        rewardView.setTextColor(COLOR_ACCENT);
        rewardView.setGravity(Gravity.CENTER);
        rewardView.setPadding(0, 0, 0, 24);
        updateRewardView();
        panel.addView(rewardView);

        // Поле ввода ответа (как в обычном квизе: без TYPE_CLASS_NUMBER,
        // иначе на некоторых устройствах/эмуляторах ввод не открывается)
        input = new EditText(activity);
        input.setHint("Введи ответ");
        input.setTextColor(Color.WHITE);
        input.setHintTextColor(Color.WHITE);
        input.setTextSize(28);
        input.setGravity(Gravity.CENTER);
        panel.addView(input);

        submitBtn = new Button(activity);
        submitBtn.setText("Проверить");
        submitBtn.setTextSize(24);
        submitBtn.setTextColor(Color.WHITE);
        submitBtn.setBackgroundColor(COLOR_ACCENT);
        submitBtn.setHeight(60);
        submitBtn.setPadding(16, 12, 16, 12);
        submitBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { submitAnswer(); }
        });
        panel.addView(submitBtn);

        status = new TextView(activity);
        status.setText(" ");
        status.setTextSize(18);
        status.setTextColor(COLOR_SUB);
        status.setGravity(Gravity.CENTER);
        status.setPadding(0, 16, 0, 8);
        panel.addView(status);

        parentBtn = new Button(activity);
        parentBtn.setText("Родительский режим");
        parentBtn.setTextSize(18);
        parentBtn.setTextColor(Color.WHITE);
        parentBtn.setBackgroundColor(COLOR_BG);
        parentBtn.setHeight(56);
        parentBtn.setPadding(8, 8, 8, 8);
        parentBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if (callbacks != null) callbacks.onBlockerParentMode();
            }
        });
        panel.addView(parentBtn);

        // Перехват «назад»: просто закрыть панель нельзя — вместо этого подсказка.
        panel.setOnKeyListener(new View.OnKeyListener() {
            public boolean onKey(View v, int keyCode, KeyEvent event) {
                if (keyCode == KeyEvent.KEYCODE_BACK && event.getAction() == KeyEvent.ACTION_DOWN) {
                    setStatus("Сначала реши пример — просто так уйти не получится ☺", COLOR_RED);
                    return true;
                }
                return false;
            }
        });
        panel.setFocusableInTouchMode(true);
        panel.requestFocus();

        updateQuestion(questionText);

        // Просим фокус ввода и показываем клавиатуру — теперь окно не
        // помечено FLAG_NOT_FOCUSABLE, поэтому ввод будет работать.
        if (input != null) {
            input.requestFocus();
            android.view.inputmethod.InputMethodManager imm = (android.view.inputmethod.InputMethodManager)
                    activity.getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) {
                imm.showSoftInput(input, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT);
            }
        }
    }

    private void submitAnswer() {
        if (input == null) return;
        final String text = input.getText().toString().trim();
        if (text.length() == 0) {
            setStatus("Введи ответ в поле выше.", COLOR_RED);
            return;
        }
        // Временно блокируем кнопку, чтобы не было двойных отправок
        if (submitBtn != null) submitBtn.setEnabled(false);
        if (callbacks != null) callbacks.onBlockerAnswer(text);
    }

    /** Показать результат проверки ответа (вызывается из MainActivity). */
    public void showResult(final boolean correct, final String correctAnswer) {
        activity.runOnUiThread(new Runnable() {
            public void run() {
                if (submitBtn != null) submitBtn.setEnabled(true);
                if (correct) {
                    setStatus("✅ Верно! Доступ продлён на " + rewardMinutes + " мин.", COLOR_GREEN);
                } else {
                    setStatus("❌ Неверно. Правильный ответ: " + correctAnswer, COLOR_RED);
                }
                if (input != null) input.setText("");
            }
        });
    }

    private void setStatus(final String text, final int color) {
        activity.runOnUiThread(new Runnable() {
            public void run() {
                if (status != null) {
                    status.setText(text);
                    status.setTextColor(color);
                }
            }
        });
    }
}

