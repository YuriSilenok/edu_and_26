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
 *    только заголовок «Время вышло», пояснение и кнопка «Решить задачи».
 *    Кнопки «Родительский режим» на панели нет: попасть в него можно через
 *    приложение (MainActivity) — с разблокированного экрана, экрана решения
 *    или (если приложение открыто ребёнком) через ту же кнопку внутри
 *    интерфейса MainActivity. Это упрощает панель и убирает соблазн для
 *    ребёнка тыкать туда;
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

    /**
     * Колбэки в MainActivity.
     *
     * onBlockerParentMode сохранён для совместимости с вызывающим кодом
     * (MainActivity, MonitorService), но панель его больше не вызывает:
     * кнопки «Родительский режим» здесь нет.
     */
    public interface Callbacks {
        /** Пользователь нажал «Решить задачи»: открыть MainActivity (с дальнейшим запуском примеров). */
        void onBlockerOpenApp();
        /** Оставлено для совместимости; панель этот метод не вызывает. */
        void onBlockerParentMode();
    }

    private final Context context;
    private final Callbacks callbacks;
    private final WindowManager wm;
    private Handler uiHandler;

    // Цвета
    private static final int COLOR_BG = UiStyle.BACKGROUND;
    private static final int COLOR_ACCENT = UiStyle.BLUE;
    private static final int COLOR_SUB = UiStyle.SECONDARY;

    private LinearLayout panel;
    private boolean shown = false;

    // Кнопка панели — нужна только для построения. Нажатие обрабатывается
    // синхронно внутри onClick.
    private Button openAppBtn;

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
                // Падение — выполняем сразу.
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
     * НЕ отображается.
     */
    public void show(final String questionText) {
        if (shown) {
            return;
        }
        if (!canDrawOverlays(context)) {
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
     * FLAG_NOT_FOCUSABLE: окно НЕ принимает фокус ввода — клавиатура не
     * вызывается, а касания уходят сразу в кнопки панели, минуя IME.
     * FLAG_NOT_TOUCHABLE не ставим — панель должна перехватывать касания.
     * FLAG_LAYOUT_NO_LIMITS убран: на ряде прошивок он замедлял hit-testing.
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

    /**
     * Построение UI панели.
     *
     * Текста вопроса, поля ввода, кнопок проверки и строки статуса — НЕТ.
     * Кнопки «Родительский режим» — тоже НЕТ.
     */
    private void buildPanel() {
        LinearLayout panel = new LinearLayout(context);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackgroundColor(COLOR_BG);
        panel.setPadding(UiStyle.dp(context,28),UiStyle.dp(context,48),UiStyle.dp(context,28),UiStyle.dp(context,32));
        panel.setGravity(Gravity.CENTER);

        // Заголовок: «Время вышло» — крупно и по центру.
        TextView title = new TextView(context);
        title.setText("Пора немного позаниматься");
        title.setTextSize(30);
        UiStyle.text(title,true);
        title.setTextColor(COLOR_ACCENT);
        title.setGravity(Gravity.CENTER);
        title.setPadding(0,0,0,UiStyle.dp(context,16));
        panel.addView(title);

        // Поясняющий текст (без вопроса!): что нужно сделать.
        TextView sub = new TextView(context);
        sub.setText("Реши пример, чтобы вернуть доступ к телефону.");
        sub.setTextSize(20);
        sub.setTextColor(COLOR_SUB);
        sub.setGravity(Gravity.CENTER);
        sub.setPadding(0,UiStyle.dp(context,16),0,UiStyle.dp(context,32));
        panel.addView(sub);

        // Главная и единственная кнопка «Решить задачи».
        // Сначала hide() — панель исчезает сразу, потом вызываем колбэк.
        Button openAppBtn = new Button(context);
        openAppBtn.setText("Решить задачи");
        UiStyle.button(openAppBtn,false);
        openAppBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                hide();
                if (callbacks != null) callbacks.onBlockerOpenApp();
            }
        });
        panel.addView(openAppBtn);

        this.panel = panel;
        this.openAppBtn = openAppBtn;
    }
}