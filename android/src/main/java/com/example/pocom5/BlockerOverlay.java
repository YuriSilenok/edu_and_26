package com.example.pocom5;

import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Полноэкранная «мешающая» панель-заглушка, которая перекрывает весь экран,
 * когда разрешённое время использования телефона закончилось.
 *
 * Особенности:
 *  - поверх ВСЕХ окон (TYPE_APPLICATION_OVERLAY / SYSTEM_ALERT_WINDOW);
 *  - НЕ содержит поля ввода, текста вопроса и проверки ответа. На панели —
 *    только заголовок «Время вышло», пояснение, кнопка «Решить задачи»
 *    и второстепенная кнопка «Родительский режим». Решение примера выполняется
 *    в MainActivity сразу после нажатия «Решить задачи» (оверлей закрывается,
 *    MainActivity открывается с EXTRA_START_QUIZ и сразу показывает вопросы);
 *  - окно помечено FLAG_NOT_FOCUSABLE: оно НЕ принимает фокус ввода, поэтому
 *    клавиатура не вызывается и клики обрабатываются сразу, без участия IME;
 *  - кнопка «Решить задачи» скрывает панель СИНХРОННО (без Handler.post,
 *    без Thread) и вызывает callback onBlockerOpenApp — запуск MainActivity
 *    выполняется вызывающим кодом;
 *  - убирается также когда время доступа продлено (см. MonitorService.checkOnce).
 *
 * Ограничение Android: полностью «залочить» телефон обычное приложение не
 * может — пользователь может отключить разрешение «Поверх других приложений»
 * или перезагрузить устройство. Это навязчивая защита «от ребёнка», не киоск.
 */
public class BlockerOverlay {

    /** Колбэки в MainActivity. */
    public interface Callbacks {
        /** Пользователь нажал «Решить задачи»: открыть MainActivity (с дальнейшим запуском примеров). */
        void onBlockerOpenApp();
        /** Пользователь нажал «Родительский режим» (вход по паролю в MainActivity). */
        void onBlockerParentMode();
    }

    private final Context context;
    private final Callbacks callbacks;
    private final WindowManager wm;
    private Handler uiHandler;

    // Цвета (те же, что в buildPanel)
    private static final int COLOR_BG = Color.rgb(24, 26, 36);
    private static final int COLOR_ACCENT = Color.rgb(255, 159, 67);
    private static final int COLOR_SUB = Color.rgb(170, 175, 190);

    private LinearLayout panel;
    private boolean shown = false;

    // Кнопки панели (нужны только для построения; нажатия обрабатываются
    // синхронно внутри onClick — без выноса в отдельные методы).
    private Button openAppBtn;
    private Button parentBtn;

    /** Проверка наличия права «поверх других приложений». */
    public static boolean canDrawOverlays(Context ctx) {
        return Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(ctx);
    }

    public BlockerOverlay(Context context, Callbacks callbacks) {
        this.context = context;
        this.callbacks = callbacks;
        this.wm = (WindowManager) context.getSystemService(Context.WINDOW_SERVICE);
        try {
            this.uiHandler = new Handler(Looper.getMainLooper());
        } catch (Exception e) {
            this.uiHandler = null;
        }
    }

    /** Выполнить задачу на главном потоке (looper). Не зависит от жизни Activity. */
    private void onMainThread(final Runnable task) {
        if (uiHandler != null) {
            try {
                uiHandler.post(task);
                return;
            } catch (Exception e) {
                // Падение постинга — пробуем напрямую.
            }
        }
        task.run();
    }

    /** Выполнить задачу на главном потоке с задержкой. */
    private void onMainThreadDelayed(final Runnable task, long delayMs) {
        if (uiHandler != null) {
            try {
                uiHandler.postDelayed(task, delayMs);
                return;
            } catch (Exception e) {
                // Падение — выполняем сразу (норма для редких гонок).
            }
        }
        task.run();
    }

    public boolean isShown() { return shown; }

    /** Открыть системный экран выдачи разрешения «Поверх других приложений». */
    public void requestOverlayPermission() {
        try {
            if (Build.VERSION.SDK_INT >= 23 && !Settings.canDrawOverlays(context)) {
                Intent intent = new Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:" + context.getPackageName()));
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                context.startActivity(intent);
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    /**
     * Показать панель поверх всех окон.
     *
     * Сигнатура сохраняется для обратной совместимости (вызовы из MonitorService
     * и MainActivity), но questionText игнорируется: текст вопроса на панели
     * НЕ отображается (FR-OVR-01.2.1, FR-OVR-01.2.7).
     *
     * Решение о том, показывать ли оверлей при отсутствии вопросов, принимает
     * вызывающий код (MainActivity.showBlockerPanel / MonitorService.checkOnce
     * проверяют QuestionStore.hasQuestions) — здесь панель строим всегда.
     */
    public void show(final String questionText) {
        if (shown) {
            // Панель уже на экране — повторный вызов ничего не делает:
            // текст вопроса всё равно не отображается.
            return;
        }
        if (!canDrawOverlays(context)) {
            // Нет права «поверх окон» — просим выдать его (системный экран).
            requestOverlayPermission();
            return;
        }
        onMainThread(new Runnable() {
            public void run() {
                if (shown) return;
                buildPanel();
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
        onMainThread(new Runnable() {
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

    /**
     * Параметры окна: полноэкранный оверлей поверх всего.
     *
     * FLAG_NOT_FOCUSABLE (FR-OVR-02.3.1/02.3.2): окно НЕ принимает фокус ввода —
     * клавиатура не вызывается, а касания уходят сразу в кнопки панели, минуя
     * IME/фокусное окно. WindowManager подтверждает: у окна без фокуса нет
     * долгого цикла диспетчеризации, характерного для «входящих» событий.
     * FLAG_NOT_TOUCHABLE не ставим — панель должна перехватывать касания.
     * FLAG_LAYOUT_NO_LIMITS убран: на ряде прошивок (в т.ч. MEmu) он вместе с
     * MATCH_PARENT×MATCH_PARENT замедлял hit-testing полного экрана.
     */
    private WindowManager.LayoutParams makeLayoutParams() {
        int type = Build.VERSION.SDK_INT >= 26
                ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                : WindowManager.LayoutParams.TYPE_PHONE;

        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        return lp;
    }

    /** Построение UI панели (в стиле MainActivity: тёмный фон, оранжевый акцент).
     * Текста вопроса, поля ввода, кнопок проверки и строки статуса — НЕТ:
     * панель является заглушкой, всё решение примера происходит в MainActivity
     * (FR-OVR-01.2.1–01.2.5). */
    private void buildPanel() {
        LinearLayout panel = new LinearLayout(context);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackgroundColor(COLOR_BG);
        panel.setPadding(32, 48, 32, 32);

        // Заголовок: «Время вышло» — крупно и по центру.
        TextView title = new TextView(context);
        title.setText("⏰ Время вышло");
        title.setTextSize(32);
        title.setTextColor(COLOR_ACCENT);
        title.setGravity(Gravity.CENTER);
        title.setPadding(0, 0, 0, 16);
        panel.addView(title);

        // Поясняющий текст (без вопроса!): что нужно сделать.
        TextView sub = new TextView(context);
        sub.setText("Реши пример, чтобы вернуть доступ к телефону.");
        sub.setTextSize(20);
        sub.setTextColor(COLOR_SUB);
        sub.setGravity(Gravity.CENTER);
        sub.setPadding(0, 16, 0, 32);
        panel.addView(sub);

        // Главная кнопка «Решить задачи».
        // Сначала hide() — панель исчезает сразу, потом вызываем колбэк
        // (FR-OVR-02.3.6/02.3.7). Без Thread / Handler.post / Thread.sleep.
        Button openAppBtn = new Button(context);
        openAppBtn.setText("Решить задачи");
        openAppBtn.setTextSize(26);
        openAppBtn.setTextColor(Color.WHITE);
        openAppBtn.setBackgroundColor(COLOR_ACCENT);
        openAppBtn.setHeight(72);
        openAppBtn.setPadding(16, 16, 16, 16);
        openAppBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                hide();
                if (callbacks != null) callbacks.onBlockerOpenApp();
            }
        });
        panel.addView(openAppBtn);

        // Второстепенная кнопка «Родительский режим» — визуально внизу.
        Button parentBtn = new Button(context);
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

        this.panel = panel;
        this.openAppBtn = openAppBtn;
        this.parentBtn = parentBtn;
    }
}

