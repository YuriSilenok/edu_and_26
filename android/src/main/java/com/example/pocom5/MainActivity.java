package com.example.pocom5;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.InputType;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.view.KeyEvent;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.util.ArrayList;
import java.util.UUID;
import org.json.JSONArray;
import org.json.JSONObject;

public class MainActivity extends Activity {

    private static final String LOG_TAG = "MainActivity";

    private static final int COLOR_BG = Color.rgb(24, 26, 36);
    private static final int COLOR_CARD = Color.rgb(46, 50, 66);
    private static final int COLOR_ACCENT = Color.rgb(255, 159, 67);
    private static final int COLOR_GREEN = Color.rgb(76, 200, 120);
    private static final int COLOR_RED = Color.rgb(230, 80, 80);
    private static final int COLOR_YELLOW = Color.rgb(230, 200, 80);
    private static final int COLOR_TEXT = Color.rgb(240, 240, 240);
    private static final int COLOR_SUB = Color.rgb(170, 175, 190);
    private static final int COLOR_DISABLED = Color.rgb(90, 90, 100);

    public static volatile long quietUntil = 0;
    public static volatile boolean isActivityVisible = false;

    private String androidId;
    private String fingerprint = "";
    private LinearLayout root;

    public static final String EXTRA_START_QUIZ = "start_quiz";

    private volatile boolean pendingQuizStart = false;

    private JSONArray questions;
    private int curIndex = 0;
    private boolean answering = false;
    private boolean penaltyActive = false;
    private boolean expiredLocked = false;   // время вышло, ждём нажатия «Следующий вопрос»

    private TextView tvQuestion;
    private TextView tvReward;
    private TextView tvStatus;
    private TextView tvNextHint;
    private TextView tvAnswerTimer;
    private LinearLayout answersPanel;

    private WebView webQuestion;
    private boolean webAnswerSent = false;

    private EditText answerInput;

    private boolean quizPanelBuilt = false;
    private Button btnSubmitQuiz;
    private Button btnBonusDone;
    private Button btnParentQuiz;
    private Button btnNextAfterTimeout;    // показывается после истечения времени

    private Handler answerTimerHandler;
    private Runnable answerTimerTask;
    private long answerTimerStartMs = 0;
    private boolean answerTimerExpired = false;

    private long unlockUntil = 0;
    private TextView tvUnlock;
    private Handler unlockTickerHandler;
    private Runnable unlockTickerTask;
    private boolean onUnlockedScreen = false;

    private Handler countdownHandler;
    private Runnable countdownTask;

    private BlockerOverlay blocker;
    private boolean blockerActive = false;

    private boolean lockedScreenBuilt = false;
    private TextView tvLockedTitle;
    private TextView tvLockedSub;
    private Button btnStartQuiz;
    private Button btnParentLocked;

    private boolean unlockedScreenBuilt = false;
    private TextView tvUnlockedTitle;
    private TextView tvUnlockedSub;
    private TextView tvCountdownBig;
    private Button btnSolve;
    private Button btnClose;
    private Button btnParentUnlocked;

    private boolean errorScreenBuilt = false;
    private TextView tvErrorText;
    private Button btnErrorRetry;
    private String lastErrorMsg = "";
    private boolean errorScreenShowing = false;

    private TextView tvLoading;

    private boolean permissionsScreenShowing = false;

    private boolean bonusQuiz = false;

    private static final String PREFS_OFFLINE = "offline_cache";
    private static final String PREFS_SETUP = "setup_flags";
    private static final String KEY_AUTOSTART_CONFIRMED = "autostart_confirmed";

    // ------------------------------------------------------------------
    // Экран разрешений
    // ------------------------------------------------------------------

    private boolean haveAllPermissions() {
        return BlockerOverlay.canDrawOverlays(this)
                && hasNotificationPermission()
                && isIgnoringBatteryOptimizations()
                && isAutostartConfirmed();
    }

    private boolean hasNotificationPermission() {
        if (Build.VERSION.SDK_INT < 33) return true;
        return checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                == android.content.pm.PackageManager.PERMISSION_GRANTED;
    }

    private boolean isIgnoringBatteryOptimizations() {
        if (Build.VERSION.SDK_INT < 23) return true;
        try {
            android.os.PowerManager pm =
                    (android.os.PowerManager) getSystemService(Context.POWER_SERVICE);
            return pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
        } catch (Exception e) {
            return false;
        }
    }

    private SharedPreferences setupPrefs() {
        return getSharedPreferences(PREFS_SETUP, Context.MODE_PRIVATE);
    }

    private boolean isAutostartConfirmed() {
        return setupPrefs().getBoolean(KEY_AUTOSTART_CONFIRMED, false);
    }

    private void setAutostartConfirmed() {
        setupPrefs().edit().putBoolean(KEY_AUTOSTART_CONFIRMED, true).apply();
    }

    private void requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33) {
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 1001);
        }
    }

    private void requestIgnoreBatteryOptimizations() {
        if (Build.VERSION.SDK_INT < 23) return;
        try {
            Intent i = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
            i.setData(Uri.parse("package:" + getPackageName()));
            startActivity(i);
        } catch (Exception e) {
            try {
                startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
            } catch (Exception e2) { }
        }
    }

    private void openAutostartSettings() {
        String manufacturer = "";
        try {
            manufacturer = Build.MANUFACTURER == null ? "" : Build.MANUFACTURER.toLowerCase();
        } catch (Exception ignored) { }

        Intent intent = null;
        try {
            if (manufacturer.contains("xiaomi") || manufacturer.contains("redmi")
                    || manufacturer.contains("poco")) {
                intent = new Intent();
                intent.setComponent(new ComponentName(
                        "com.miui.securitycenter",
                        "com.miui.permcenter.autostart.AutoStartManagementActivity"));
            } else if (manufacturer.contains("huawei") || manufacturer.contains("honor")) {
                intent = new Intent();
                intent.setComponent(new ComponentName(
                        "com.huawei.systemmanager",
                        "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"));
            } else if (manufacturer.contains("oppo") || manufacturer.contains("realme")) {
                intent = new Intent();
                intent.setComponent(new ComponentName(
                        "com.coloros.safecenter",
                        "com.coloros.safecenter.permission.startup.StartupAppListActivity"));
            } else if (manufacturer.contains("vivo")) {
                intent = new Intent();
                intent.setComponent(new ComponentName(
                        "com.vivo.permissionmanager",
                        "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"));
            } else if (manufacturer.contains("samsung")) {
                intent = new Intent();
                intent.setComponent(new ComponentName(
                        "com.samsung.android.lool",
                        "com.samsung.android.sm.ui.battery.BatteryActivity"));
            } else if (manufacturer.contains("asus")) {
                intent = new Intent();
                intent.setComponent(new ComponentName(
                        "com.asus.mobilemanager",
                        "com.asus.mobilemanager.powersaver.PowerSaverSettings"));
            } else if (manufacturer.contains("oneplus")) {
                intent = new Intent();
                intent.setComponent(new ComponentName(
                        "com.oneplus.security",
                        "com.oneplus.security.chainlaunch.view.ChainLaunchAppListActivity"));
            }
        } catch (Exception ignored) { }

        boolean started = false;
        if (intent != null) {
            try {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(intent);
                started = true;
            } catch (Exception ignored) { started = false; }
        }

        if (!started) {
            try {
                Intent fallback = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
                fallback.setData(Uri.parse("package:" + getPackageName()));
                fallback.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(fallback);
            } catch (Exception e) {
                toast("Не удалось открыть настройки — откройте «Настройки → Приложения» вручную");
            }
        }

        setAutostartConfirmed();
    }

    private void showPermissionsScreen() {
        permissionsScreenShowing = true;
        root.removeAllViews();

        ScrollView scroll = new ScrollView(this);
        scroll.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(content);

        TextView title = makeText("Настройка защиты", 28, COLOR_ACCENT, true);
        TextView sub = makeText(
                "Чтобы блокировка работала надёжно — даже когда приложение "
              + "свёрнуто, экран выключен или телефон перезагружен — "
              + "выдайте разрешения:",
                16, COLOR_SUB, false);

        content.addView(title);
        content.addView(makeSpace(8));
        content.addView(sub);
        content.addView(makeSpace(16));

        addPermissionRow(content,
                "Поверх других приложений",
                "Нужно, чтобы блокировщик появлялся поверх любых приложений.",
                BlockerOverlay.canDrawOverlays(this),
                new Runnable() { public void run() { ensureOverlayPermission(); } });

        addPermissionRow(content,
                "Уведомления",
                "Нужны, чтобы напоминание о тесте приходило в статус-бар.",
                hasNotificationPermission(),
                new Runnable() { public void run() { requestNotificationPermission(); } });

        addPermissionRow(content,
                "Отключить оптимизацию батареи",
                "Система может «усыпить» приложение и пропустить момент блокировки. "
              + "Выберите «Не ограничивать» / «Без ограничений».",
                isIgnoringBatteryOptimizations(),
                new Runnable() { public void run() { requestIgnoreBatteryOptimizations(); } });

        addPermissionRow(content,
                "Автозапуск приложения",
                autostartHintText(),
                isAutostartConfirmed(),
                new Runnable() { public void run() { openAutostartSettings(); } });

        content.addView(makeSpace(24));

        Button ok = makeButton("Продолжить");
        ok.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if (!haveAllPermissions()) {
                    toast("Часть разрешений не выдана — блокировка может работать с задержкой");
                }
                startServerFlow();
            }
        });
        content.addView(ok);

        root.addView(scroll);
    }

    private String autostartHintText() {
        String m = "";
        try { m = Build.MANUFACTURER == null ? "" : Build.MANUFACTURER.toLowerCase(); }
        catch (Exception ignored) { }

        if (m.contains("xiaomi") || m.contains("redmi") || m.contains("poco")) {
            return "На Xiaomi: Настройки → Приложения → Разрешения → Автозапуск. "
                 + "Найдите «Тренажёр» и включите переключатель.";
        }
        if (m.contains("huawei") || m.contains("honor")) {
            return "На Huawei/Honor: Настройки → Батарея → Запуск приложений. "
                 + "Для «Тренажёра» выберите «Управлять вручную» и включите все три пункта.";
        }
        if (m.contains("oppo") || m.contains("realme")) {
            return "На OPPO/realme: Настройки → Батарея → Запуск приложений. "
                 + "Разрешите «Тренажёру» автозапуск и работу в фоне.";
        }
        if (m.contains("vivo")) {
            return "На vivo: Настройки → Батарея → Запуск в фоне. "
                 + "Разрешите «Тренажёру» автозапуск и работу в фоновую работу.";
        }
        if (m.contains("samsung")) {
            return "На Samsung: Настройки → Обслуживание устройства → Батарея → "
                 + "Ограничения фоновой работы. Уберите «Тренажёр» из списка ограничений.";
        }
        return "Откройте Настройки → Приложения → Тренажёр → Батарея "
             + "и разрешите автозапуск и фоновую работу.";
    }

    private void addPermissionRow(LinearLayout parent, String label, String hint,
                                  boolean granted, final Runnable onRequest) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(8, 12, 8, 12);

        TextView t = makeText((granted ? "✅ " : "⚠️ ") + label,
                18, granted ? COLOR_GREEN : COLOR_ACCENT, true);
        row.addView(t);

        TextView h = makeText(hint, 13, COLOR_SUB, false);
        row.addView(h);

        if (!granted) {
            Button b = new Button(this);
            b.setText("Открыть настройки");
            b.setTextSize(16);
            b.setTextColor(Color.WHITE);
            b.setBackgroundColor(COLOR_ACCENT);
            b.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { onRequest.run(); }
            });
            row.addView(b);
        }
        parent.addView(row);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == 1001) {
            if (ParentGuard.hasPassword(this) && !haveAllPermissions()) {
                showPermissionsScreen();
            } else if (ParentGuard.hasPassword(this)) {
                startServerFlow();
            }
        }
    }

    @Override
    protected void onCreate(android.os.Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        androidId = Storage.getAndroidId(this);

        String cachedFp = QuestionStore.getFingerprint(this);
        if (cachedFp != null && cachedFp.length() > 0) fingerprint = cachedFp;
        Log.i(LOG_TAG, "onCreate: fingerprint="
                + (fingerprint.isEmpty() ? "<empty>" : fingerprint.substring(0, 8))
                + ", BASE_URL=" + Server.BASE_URL);

        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(COLOR_BG);
        root.setPadding(24, 24, 24, 24);
        setContentView(root);

        blocker = new BlockerOverlay(this, new BlockerOverlay.Callbacks() {
            public void onBlockerOpenApp() {
                try {
                    quietUntil = System.currentTimeMillis() + 5000;
                    Intent i = new Intent(MainActivity.this, MainActivity.class);
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                            | Intent.FLAG_ACTIVITY_SINGLE_TOP
                            | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                    i.putExtra(EXTRA_START_QUIZ, true);
                    startActivity(i);
                } catch (Exception e) { }
            }

            public void onBlockerParentMode() {
                quietUntil = System.currentTimeMillis() + 5000;
                if (ParentGuard.hasPassword(MainActivity.this)) {
                    askPassword("Введите пароль родителя", new Runnable() {
                        public void run() { showParentalPanel(); }
                    });
                } else {
                    showParentSetup();
                }
            }
        });

        if (getIntent() != null && getIntent().hasExtra(EXTRA_START_QUIZ)) {
            pendingQuizStart = true;
        }

        if (!ParentGuard.hasPassword(this)) {
            showParentSetup();
        } else if (!haveAllPermissions()) {
            showPermissionsScreen();
        } else {
            startServerFlow();
        }

        ensureOverlayPermission();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (intent != null && intent.hasExtra(EXTRA_START_QUIZ)) {
            pendingQuizStart = true;
        }
    }

    @Override
    public void onBackPressed() {
        if (penaltyActive) {
            toast("Дождитесь окончания штрафного времени");
            return;
        }
        if (expiredLocked) {
            toast("Нажмите «Следующий вопрос»");
            return;
        }
        super.onBackPressed();
    }

    private void startServerFlow() {
        permissionsScreenShowing = false;
        new Thread(new Runnable() {
            public void run() { initFromServer(); }
        }).start();
    }

    private void showParentSetup() {
        permissionsScreenShowing = false;
        root.removeAllViews();

        TextView title = makeText("Родительский контроль", 28, COLOR_ACCENT, true);
        TextView info = makeText(
                "Это приложение создано для тренажёра математики и содержит ребёнка.\n\n"
                        + "Чтобы ребёнок не смог удалить его или изменить настройки, "
                        + "задайте пароль. Приложение станет администратором устройства: "
                        + "без пароля удалить его нельзя.",
                16, COLOR_SUB, false);

        final EditText password = new EditText(this);
        password.setHint("Придумайте пароль (мин. 4 символа)");
        password.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        password.setTextSize(20);
        password.setTextColor(Color.WHITE);
        password.setHintTextColor(Color.WHITE);

        final EditText confirm = new EditText(this);
        confirm.setHint("Повторите пароль");
        confirm.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        confirm.setTextSize(20);
        confirm.setTextColor(Color.WHITE);
        confirm.setHintTextColor(Color.WHITE);

        Button ok = makeButton("Установить защиту");
        ok.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                String p1 = password.getText().toString();
                String p2 = confirm.getText().toString();
                if (p1.length() < 4) {
                    toast("Пароль слишком короткий (мин. 4 символа)");
                    return;
                }
                if (!p1.equals(p2)) {
                    toast("Пароли не совпадают");
                    return;
                }
                ParentGuard.setPassword(MainActivity.this, p1);
                ParentGuard.requestAdmin(MainActivity.this);
                toast("Защита установлена. Пароль не забудьте!");
                if (haveAllPermissions()) startServerFlow();
                else showPermissionsScreen();
            }
        });

        root.addView(title);
        root.addView(makeSpace(16));
        root.addView(info);
        root.addView(makeSpace(24));
        root.addView(password);
        root.addView(makeSpace(12));
        root.addView(confirm);
        root.addView(makeSpace(24));
        root.addView(ok);
    }

    private Button makeParentButton() {
        Button b = new Button(this);
        b.setText("Родительский режим");
        b.setTextSize(18);
        b.setTextColor(Color.WHITE);
        b.setBackgroundColor(COLOR_BG);
        b.setHeight(56);
        b.setPadding(8, 8, 8, 8);
        b.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if (penaltyActive) {
                    toast("Дождитесь окончания штрафного времени");
                    return;
                }
                askPassword("Введите пароль родителя", new Runnable() {
                    public void run() { showParentalPanel(); }
                });
            }
        });
        return b;
    }

    private void askPassword(String title, final Runnable action) {
        final EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        input.setHint("Пароль");

        android.app.AlertDialog dlg = new android.app.AlertDialog.Builder(this)
                .setTitle(title)
                .setView(input)
                .setPositiveButton("Войти", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface dialog, int which) {
                        String p = input.getText().toString();
                        if (ParentGuard.checkPassword(MainActivity.this, p)) action.run();
                        else toast("Неверный пароль");
                    }
                })
                .setNegativeButton("Отмена", null)
                .create();
        dlg.show();
    }

    private void showParentalPanel() {
        permissionsScreenShowing = false;
        root.removeAllViews();

        TextView title = makeText("Родительский режим", 28, COLOR_ACCENT, true);
        root.addView(title);
        root.addView(makeSpace(16));

        StringBuilder status = new StringBuilder();
        status.append("• Администратор устройства: ")
              .append(ParentGuard.isAdmin(this) ? "активен" : "не активен").append("\n");
        status.append("• Полный контроль (Device Owner): ")
              .append(ParentGuard.isDeviceOwner(this) ? "включён" : "не назначен").append("\n");
        if (ParentGuard.isDeviceOwner(this)) {
            status.append("• Блокировка удаления: включена\n");
        }
        status.append("• Отложенных синхронизаций: ")
              .append(QuestionStore.getPendingCount(this)).append("\n");
        status.append("• Среднее время ответа: ")
              .append(String.format(java.util.Locale.US, "%.1f", QuestionStore.getAvgAnswerSeconds(this)))
              .append(" сек\n");
        status.append("• Отметка 1 (без штрафа): ")
              .append(String.format(java.util.Locale.US, "%.1f", QuestionStore.getTimeMark1(this)))
              .append(" сек\n");
        status.append("• Отметка 2 (просрочено): ")
              .append(String.format(java.util.Locale.US, "%.1f", QuestionStore.getTimeMark2(this)))
              .append(" сек\n");
        status.append("• Сервер: ").append(Server.BASE_URL).append("\n");
        if (Server.isRunningOnMEmu()) {
            status.append("• MEmu: используются локальные адреса\n");
        }
        TextView st = makeText(status.toString(), 15, COLOR_SUB, false);
        root.addView(st);
        root.addView(makeSpace(24));

        Button change = makeButton("Изменить пароль");
        change.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { showChangePasswordDialog(); }
        });
        root.addView(change);
        root.addView(makeSpace(16));

        Button lock = makeButton("Заблокировать экран сейчас");
        lock.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { ParentGuard.lockScreen(MainActivity.this); }
        });
        root.addView(lock);
        root.addView(makeSpace(16));

        Button cacheBtn = makeButton("Показать кэш вопросов");
        cacheBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { showCacheScreen(); }
        });
        root.addView(cacheBtn);
        root.addView(makeSpace(16));

        Button perms = makeButton("Проверить разрешения");
        perms.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { showPermissionsScreen(); }
        });
        root.addView(perms);
        root.addView(makeSpace(16));

        Button disable = makeButton("Снять защиту (разрешить удаление)");
        disable.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                confirmDialog(
                        "Снять защиту?",
                        "Пароль будет сброшен, а администратор устройства отключён. "
                                + "После этого приложение можно будет удалить обычным способом. Продолжить?",
                        new Runnable() {
                            public void run() {
                                MonitorService.stop(MainActivity.this);
                                AccessState.clear(MainActivity.this);
                                ParentGuard.unblockUninstall(MainActivity.this);
                                ParentGuard.disableAdmin(MainActivity.this);
                                ParentGuard.clear(MainActivity.this);
                                showMessageDialog(
                                        "Защита снята",
                                        "Теперь приложение можно удалить. Если поставите пароль заново — "
                                                + "защита вернётся.");
                            }
                        });
            }
        });
        root.addView(disable);
        root.addView(makeSpace(16));

        Button back = makeButton("Назад");
        back.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { startServerFlow(); }
        });
        root.addView(back);
    }

    // ------------------------------------------------------------------
    // Экран кэша
    // ------------------------------------------------------------------

    private void showCacheScreen() {
        permissionsScreenShowing = false;
        root.removeAllViews();

        JSONArray cache = QuestionStore.loadCache(this);
        int size = cache == null ? 0 : cache.length();
        int totalWeight = QuestionStore.getTotalWeight(this);
        int pending = QuestionStore.getPendingCount(this);

        TextView title = makeText("Кэш вопросов (" + size + ")", 22, COLOR_ACCENT, true);
        root.addView(title);
        root.addView(makeSpace(8));

        StringBuilder header = new StringBuilder();
        header.append("totalWeight=").append(totalWeight)
              .append("  min=200  pending=").append(pending).append("\n");
        header.append("avg=").append(String.format(java.util.Locale.US, "%.1f",
                QuestionStore.getAvgAnswerSeconds(this)))
              .append("  t1=").append(String.format(java.util.Locale.US, "%.1f",
                QuestionStore.getTimeMark1(this)))
              .append("  t2=").append(String.format(java.util.Locale.US, "%.1f",
                QuestionStore.getTimeMark2(this)))
              .append("\n\n");
        TextView tvHead = makeText(header.toString(), 12, COLOR_SUB, false);
        tvHead.setTypeface(android.graphics.Typeface.MONOSPACE);
        root.addView(tvHead);

        java.text.SimpleDateFormat fmt =
                new java.text.SimpleDateFormat("HH:mm:ss dd.MM", java.util.Locale.getDefault());

        java.util.Map<String, Long> shown = new java.util.HashMap<String, Long>();
        try {
            String s = getSharedPreferences(PREFS_OFFLINE, Context.MODE_PRIVATE)
                    .getString("shown_question_ids", "{}");
            JSONObject o = new JSONObject(s);
            java.util.Iterator<String> it = o.keys();
            while (it.hasNext()) {
                String k = it.next();
                shown.put(k, o.optLong(k, 0));
            }
        } catch (Exception ignored) { }

        java.util.List<JSONObject> rows = new java.util.ArrayList<JSONObject>();
        if (cache != null) {
            for (int i = 0; i < cache.length(); i++) {
                JSONObject q = cache.optJSONObject(i);
                if (q != null) rows.add(q);
            }
        }

        java.util.Collections.sort(rows, new java.util.Comparator<JSONObject>() {
            @Override
            public int compare(JSONObject a, JSONObject b) {
                int wa = a.optInt("weight", 0);
                int wb = b.optInt("weight", 0);
                if (wa != wb) return Integer.compare(wb, wa);
                int ida = a.optInt("question_id", 0);
                int idb = b.optInt("question_id", 0);
                return Integer.compare(ida, idb);
            }
        });

        final String ROW_FMT    = "%5s  %4s  %2s  %-14s  %s\n";
        final String HEADER_ROW = String.format(ROW_FMT, "id", "w", "s", "shown", "text");

        StringBuilder body = new StringBuilder();
        body.append(HEADER_ROW);
        body.append("────────────────────────────────────────────────\n");

        for (int i = 0; i < rows.size(); i++) {
            JSONObject q = rows.get(i);

            String idStr = String.valueOf(q.optInt("question_id", 0));
            String wStr  = String.valueOf(q.optInt("weight", 0));

            String sStr;
            if (!q.has("answer_token")) sStr = "·";
            else if (q.optBoolean("synced", false)) sStr = "+";
            else sStr = "-";

            long shownAt = shown.containsKey(idStr)
                    ? shown.get(idStr)
                    : q.optLong("shown_at_ms", 0);
            String shownStr = shownAt > 0
                    ? fmt.format(new java.util.Date(shownAt))
                    : "—";

            String text = q.optString("text", "");
            if (q.optString("html_content", "").length() > 0) {
                text = "[html] " + text;
            }

            body.append(String.format(ROW_FMT, idStr, wStr, sStr, shownStr, text));
        }

        TextView tvBody = makeText(body.toString(), 12, COLOR_TEXT, false);
        tvBody.setTypeface(android.graphics.Typeface.MONOSPACE);

        ScrollView scroll = new ScrollView(this);
        scroll.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        scroll.addView(tvBody);
        root.addView(scroll);

        root.addView(makeSpace(16));

        Button back = makeButton("Назад");
        back.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { showParentalPanel(); }
        });
        root.addView(back);
    }

    // ------------------------------------------------------------------
    // Стартовый флоу
    // ------------------------------------------------------------------

    private void initFromServer() {
        if (!Server.isNetworkAvailable(this)) {
            if (fingerprint == null || fingerprint.length() == 0) {
                showError("Первый запуск требует подключения к интернету.\n"
                        + "Подключитесь и нажмите «Повторить».");
                return;
            }
            applyLocalStateAndShow();
            return;
        }

        showLoading("Синхронизация с сервером…");
        new Thread(new Runnable() {
            public void run() {
                try {
                    JSONObject body = new JSONObject();
                    body.put("android_id", androidId);
                    JSONObject reg = Server.post("/api/register", body);
                    fingerprint = reg.optString("fingerprint", fingerprint);
                    QuestionStore.setFingerprint(MainActivity.this, fingerprint);

                    double avg = reg.optDouble("avg_answer_seconds", 5.0);
                    double t1 = reg.optDouble("time_mark_1", avg * 1.1);
                    double t2 = reg.optDouble("time_mark_2", avg * 2.0);
                    QuestionStore.setTimeMarks(MainActivity.this, avg, t1, t2);

                    String untilIso = reg.optString("unlocked_until", "");
                    long until = QuestionStore.toMillis(untilIso);
                    if (until > 0) {
                        LocalUnlock.set(MainActivity.this, until);
                    }

                    runOnUiThread(new Runnable() {
                        public void run() {
                            applyLocalStateAndShow();
                            launchBackgroundSync("startup");
                        }
                    });
                } catch (final Exception e) {
                    runOnUiThread(new Runnable() {
                        public void run() {
                            if (fingerprint != null && fingerprint.length() > 0) {
                                applyLocalStateAndShow();
                            } else {
                                showError("Нет связи с сервером\n"
                                        + Server.BASE_URL + "\n\n" + e.getMessage());
                            }
                        }
                    });
                }
            }
        }).start();
    }

    private void applyLocalStateAndShow() {
        unlockUntil = LocalUnlock.get(this);
        AccessState.setUnlockUntil(this, unlockUntil);
        MonitorService.start(this);
        applyAccessScreen();
        maybeAutoStartQuiz();
    }

    private void applyAccessScreen() {
        startUnlockTicker();
        if (unlockUntil > System.currentTimeMillis()) {
            showUnlocked(unlockUntil);
        } else {
            showLocked();
        }
    }

    private void maybeAutoStartQuiz() {
        if (!pendingQuizStart) return;
        if (fingerprint == null || fingerprint.isEmpty()) return;
        pendingQuizStart = false;
        runOnUiThread(new Runnable() {
            @Override
            public void run() { startQuestions(false); }
        });
    }

    private void launchBackgroundSync(final String reason) {
        if (fingerprint == null || fingerprint.length() == 0) return;
        if (!Server.isNetworkAvailable(this)) return;

        new Thread(new Runnable() {
            public void run() {
                try { QuestionStore.startupSync(MainActivity.this, fingerprint); }
                catch (Exception ignored) { }
            }
        }).start();
    }

    private void showLocked() {
        runOnUiThread(new Runnable() {
            public void run() {
                permissionsScreenShowing = false;
                onUnlockedScreen = false;
                errorScreenShowing = false;

                if (!lockedScreenBuilt) {
                    root.removeAllViews();
                    tvUnlock = makeUnlockTimerLabel();
                    tvUnlock.setTextSize(28);
                    updateUnlockTimerUi();
                    root.addView(tvUnlock);
                    root.addView(makeSpace(16));

                    tvLockedSub = makeText(
                            "Чтобы получить доступ,\nреши примеры без ошибок!",
                            20, COLOR_SUB, false);
                    tvLockedSub.setGravity(android.view.Gravity.CENTER);

                    btnStartQuiz = makeButton("Начать занятия");
                    btnStartQuiz.setOnClickListener(new View.OnClickListener() {
                        public void onClick(View v) { startQuestions(false); }
                    });

                    root.addView(tvLockedSub);
                    root.addView(makeSpace(24));
                    root.addView(btnStartQuiz);
                    root.addView(makeSpace(24));
                    btnParentLocked = makeParentButton();
                    root.addView(btnParentLocked);
                    lockedScreenBuilt = true;
                } else {
                    root.removeAllViews();
                    root.addView(tvUnlock);
                    root.addView(makeSpace(16));
                    root.addView(tvLockedSub);
                    root.addView(makeSpace(24));
                    root.addView(btnStartQuiz);
                    root.addView(makeSpace(24));
                    root.addView(btnParentLocked);
                }
                updateUnlockTimerUi();
            }
        });
    }

    private void startQuestions(final boolean bonus) {
        startQuestions(bonus, false);
    }

    private void startQuestions(final boolean bonus, final boolean retried) {
        if (QuestionStore.getTotalWeight(this) < 200
                && !retried
                && fingerprint != null && fingerprint.length() > 0
                && Server.isNetworkAvailable(this)) {
            showLoading("Загружаем вопросы…");
            new Thread(new Runnable() {
                public void run() {
                    try {
                        QuestionStore.fetchQuestionList(MainActivity.this, fingerprint);
                    } catch (Exception ignored) { }
                    runOnUiThread(new Runnable() {
                        public void run() { startQuestions(bonus, true); }
                    });
                }
            }).start();
            return;
        }

        JSONObject offline = pickOfflineQuestion();
        if (offline != null) {
            JSONObject wrapped = new JSONObject();
            try { wrapped.put("question", offline); } catch (Exception e) { }
            beginQuiz(wrapped, bonus);
            return;
        }

        if (QuestionStore.hasQuestions(this)) {
            long nextMs = QuestionStore.earliestAvailableMs(this);
            long now = System.currentTimeMillis();
            if (nextMs > now) {
                final long remain = nextMs - now;
                runOnUiThread(new Runnable() {
                    public void run() {
                        Toast.makeText(MainActivity.this,
                                "Все вопросы уже показаны за последний час.\n"
                                        + "Следующий появится через "
                                        + formatRemaining(remain),
                                Toast.LENGTH_LONG).show();
                        applyAccessScreen();
                    }
                });
                return;
            }
        }

        if (bonus) applyAccessScreen();
        else showError("Нет вопросов для тренировки:\n"
                + "кэш пуст, а сервер недоступен");
    }

    private String formatRemaining(long ms) {
        if (ms < 0) ms = 0;
        long totalMin = ms / 60000L;
        long h = totalMin / 60;
        long m = totalMin % 60;
        if (h > 0 && m > 0) return h + " ч " + m + " мин";
        if (h > 0) return h + " ч";
        if (m > 0) return m + " мин";
        return "меньше минуты";
    }

    private void showLoading(String msg) {
        final String fMsg = msg;
        runOnUiThread(new Runnable() {
            public void run() {
                permissionsScreenShowing = false;
                errorScreenShowing = false;
                root.removeAllViews();
                if (tvLoading == null) tvLoading = makeText("", 22, COLOR_SUB, false);
                tvLoading.setText(fMsg);
                root.addView(tvLoading);
            }
        });
    }

    private void beginQuiz(JSONObject quiz, boolean bonus) {
        JSONObject single = quiz.optJSONObject("question");
        JSONArray arr = quiz.optJSONArray("questions");
        if (single != null) {
            questions = new JSONArray();
            questions.put(single);
        } else if (arr != null && arr.length() > 0) {
            questions = arr;
        } else {
            questions = new JSONArray();
        }
        if (questions.length() == 0) {
            if (bonus) applyAccessScreen();
            else showError("Нет вопросов для тренировки");
            return;
        }
        bonusQuiz = bonus;
        curIndex = 0;
        runOnUiThread(new Runnable() {
            public void run() { renderQuestion(); }
        });
    }

    // ------------------------------------------------------------------
    // Отрисовка вопроса + таймер
    // ------------------------------------------------------------------

    private void renderQuestion() {
        permissionsScreenShowing = false;
        errorScreenShowing = false;
        stopNextQuestionCountdown();
        stopAnswerTimer();

        // Сбрасываем состояние «время вышло» при переходе к новому вопросу.
        expiredLocked = false;

        JSONObject q = questions.optJSONObject(curIndex);
        if (q == null) { showError("Ошибка: вопрос не найден"); return; }

        if (!quizPanelBuilt) {
            root.removeAllViews();
            tvUnlock = makeUnlockTimerLabel();
            tvAnswerTimer = makeText("", 20, COLOR_SUB, true);
            tvAnswerTimer.setGravity(android.view.Gravity.CENTER);
            tvQuestion = makeText("", 44, COLOR_TEXT, true);
            tvReward = makeText("", 20, COLOR_ACCENT, true);
            tvReward.setGravity(android.view.Gravity.CENTER);

            answerInput = new EditText(MainActivity.this);
            answerInput.setHint("Введи ответ");
            answerInput.setTextColor(Color.WHITE);
            answerInput.setHintTextColor(Color.WHITE);
            answerInput.setTextSize(28);
            answerInput.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_GO);
            answerInput.setSingleLine(true);
            answerInput.setOnEditorActionListener(new android.widget.TextView.OnEditorActionListener() {
                public boolean onEditorAction(android.widget.TextView v, int actionId, KeyEvent event) {
                    if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_GO
                            || actionId == android.view.inputmethod.EditorInfo.IME_ACTION_DONE
                            || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER)) {
                        submitAnswerText();
                        return true;
                    }
                    return false;
                }
            });

            answersPanel = new LinearLayout(MainActivity.this);
            answersPanel.setOrientation(LinearLayout.VERTICAL);
            answersPanel.setPadding(8, 8, 8, 8);

            btnSubmitQuiz = makeButton("Ответить");
            btnSubmitQuiz.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { submitAnswerText(); }
            });

            answersPanel.addView(makeSpace(8));
            answersPanel.addView(answerInput);
            answersPanel.addView(makeSpace(12));
            answersPanel.addView(btnSubmitQuiz);

            // Кнопка «Следующий вопрос», которая появляется после истечения
            // времени. По умолчанию скрыта.
            btnNextAfterTimeout = makeButton("Показать следующий вопрос");
            btnNextAfterTimeout.setTextSize(20);
            btnNextAfterTimeout.setVisibility(View.GONE);
            btnNextAfterTimeout.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { goToNextAfterTimeout(); }
            });
            answersPanel.addView(btnNextAfterTimeout);

            btnBonusDone = makeButton("Готово");
            btnBonusDone.setTextSize(18);
            btnBonusDone.setBackgroundColor(COLOR_BG);
            btnBonusDone.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    if (penaltyActive) {
                        toast("Дождитесь окончания штрафного времени");
                        return;
                    }
                    finishBonusQuiz();
                }
            });

            tvStatus = makeText(" ", 18, COLOR_SUB, false);
            tvNextHint = makeText("", 18, COLOR_ACCENT, true);
            tvNextHint.setGravity(android.view.Gravity.CENTER);
            tvNextHint.setVisibility(View.GONE);

            btnParentQuiz = makeParentButton();

            root.addView(tvUnlock);
            root.addView(makeSpace(8));
            root.addView(tvAnswerTimer);
            root.addView(makeSpace(4));
            root.addView(tvQuestion);

            webQuestion = new WebView(this);
            try {
                webQuestion.getSettings().setJavaScriptEnabled(true);
                webQuestion.getSettings().setDomStorageEnabled(true);
            } catch (Exception e) { }
            webQuestion.setWebViewClient(new WebViewClient());
            webQuestion.addJavascriptInterface(new QuestionBridge(), "Android");
            webQuestion.setVisibility(View.GONE);
            LinearLayout.LayoutParams webLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
            webQuestion.setLayoutParams(webLp);
            root.addView(webQuestion);

            root.addView(makeSpace(6));
            root.addView(tvReward);
            root.addView(makeSpace(12));
            root.addView(answersPanel);
            root.addView(makeSpace(12));
            root.addView(tvStatus);
            root.addView(makeSpace(4));
            root.addView(tvNextHint);
            root.addView(makeSpace(24));
            root.addView(btnParentQuiz);
            quizPanelBuilt = true;
        } else {
            root.removeAllViews();
            root.addView(tvUnlock);
            root.addView(makeSpace(8));
            root.addView(tvAnswerTimer);
            root.addView(makeSpace(4));
            root.addView(tvQuestion);
            root.addView(webQuestion);
            root.addView(makeSpace(6));
            root.addView(tvReward);
            root.addView(makeSpace(12));
            root.addView(answersPanel);
            root.addView(makeSpace(12));
            root.addView(tvStatus);
            root.addView(makeSpace(4));
            root.addView(tvNextHint);
            root.addView(makeSpace(24));
            root.addView(btnParentQuiz);
        }

        int minutes = questionRewardMinutes(q);
        String html = q.optString("html_content", "");

        // Возвращаем нормальную видимость элементов после возможного
        // «время вышло» на предыдущем вопросе.
        try {
            btnNextAfterTimeout.setVisibility(View.GONE);
            btnSubmitQuiz.setVisibility(View.VISIBLE);
            answerInput.setVisibility(View.VISIBLE);
        } catch (Exception ignored) { }

        if (html.length() > 0) {
            tvQuestion.setVisibility(View.GONE);
            webQuestion.setVisibility(View.VISIBLE);
            answerInput.setVisibility(View.GONE);
            btnSubmitQuiz.setVisibility(View.GONE);
            webAnswerSent = false;
            try {
                webQuestion.loadDataWithBaseURL(
                        Server.BASE_URL + "/",
                        html, "text/html", "UTF-8", null);
            } catch (Exception e) {
                showError("Не удалось загрузить интерактивный вопрос");
                return;
            }
        } else {
            tvQuestion.setVisibility(View.VISIBLE);
            tvQuestion.setText(q.optString("text"));
            webQuestion.setVisibility(View.GONE);
            try { webQuestion.loadUrl("about:blank"); } catch (Exception ignored) { }
            answerInput.setVisibility(View.VISIBLE);
            btnSubmitQuiz.setVisibility(View.VISIBLE);
        }

        tvReward.setText("+ " + minutes + " мин за верный ответ");
        updateUnlockTimerUi();
        if (answerInput != null && html.length() == 0) answerInput.setText("");
        if (tvStatus != null) {
            tvStatus.setText("");
            tvStatus.setTextColor(COLOR_SUB);
        }
        if (tvNextHint != null) {
            tvNextHint.setText("");
            tvNextHint.setVisibility(View.GONE);
        }

        if (btnBonusDone.getParent() == null && bonusQuiz) {
            answersPanel.addView(makeSpace(8));
            answersPanel.addView(btnBonusDone);
        } else if (btnBonusDone.getParent() != null && !bonusQuiz) {
            answersPanel.removeView(btnBonusDone);
        }

        answering = true;
        startAnswerTimer();

        if (html.length() == 0) {
            answerInput.requestFocus();
            answerInput.post(new Runnable() {
                public void run() {
                    android.view.inputmethod.InputMethodManager imm =
                            (android.view.inputmethod.InputMethodManager)
                                    MainActivity.this.getSystemService(Context.INPUT_METHOD_SERVICE);
                    if (imm != null) {
                        imm.showSoftInput(answerInput,
                                android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT);
                    }
                }
            });
        }
    }

    // ------------------------------------------------------------------
    // Таймер ответа
    // ------------------------------------------------------------------

    private void startAnswerTimer() {
        stopAnswerTimer();
        answerTimerStartMs = System.currentTimeMillis();
        answerTimerExpired = false;

        final double t1 = QuestionStore.getTimeMark1(this);
        final double t2 = QuestionStore.getTimeMark2(this);

        answerTimerHandler = new Handler(Looper.getMainLooper());
        answerTimerTask = new Runnable() {
            @Override
            public void run() {
                long elapsedMs = System.currentTimeMillis() - answerTimerStartMs;
                double elapsedSec = elapsedMs / 1000.0;

                if (tvAnswerTimer != null) {
                    String text = String.format(java.util.Locale.US, "⏱ %.1f с", elapsedSec);
                    if (elapsedSec > t2) {
                        tvAnswerTimer.setTextColor(COLOR_RED);
                        text += "  (время вышло)";
                    } else if (elapsedSec > t1) {
                        tvAnswerTimer.setTextColor(COLOR_YELLOW);
                    } else {
                        tvAnswerTimer.setTextColor(COLOR_SUB);
                    }
                    tvAnswerTimer.setText(text);
                }

                if (!answerTimerExpired && elapsedSec > t2) {
                    answerTimerExpired = true;
                    onAnswerTimeExpired();
                    return;
                }

                if (answerTimerHandler != null) {
                    try { answerTimerHandler.postDelayed(answerTimerTask, 200); }
                    catch (Exception ignored) { }
                }
            }
        };
        try { answerTimerHandler.post(answerTimerTask); } catch (Exception e) { }
    }

    private void stopAnswerTimer() {
        if (answerTimerHandler != null) {
            try { answerTimerHandler.removeCallbacksAndMessages(null); }
            catch (Exception ignored) { }
        }
        answerTimerTask = null;
    }

    private double getCurrentAnswerSeconds() {
        if (answerTimerStartMs <= 0) return 0.0;
        long elapsedMs = System.currentTimeMillis() - answerTimerStartMs;
        return Math.max(0.0, elapsedMs / 1000.0);
    }

    /**
     * Время вышло: скрываем поле ввода и кнопку «Ответить», показываем
     * кнопку «Показать следующий вопрос». Сам ответ на сервер уходит сразу —
     * как «просрочено», чтобы вес обновился и среднее время не поехало.
     */
    private void onAnswerTimeExpired() {
        if (!answering) return;
        answering = false;
        expiredLocked = true;

        final double seconds = getCurrentAnswerSeconds();
        final JSONObject q = questions.optJSONObject(curIndex);

        // Прячем ввод и кнопку «Ответить».
        runOnUiThread(new Runnable() {
            public void run() {
                try {
                    if (answerInput != null) answerInput.setVisibility(View.GONE);
                    if (btnSubmitQuiz != null) btnSubmitQuiz.setVisibility(View.GONE);
                    if (btnNextAfterTimeout != null) {
                        btnNextAfterTimeout.setVisibility(View.VISIBLE);
                    }
                    if (tvStatus != null) {
                        tvStatus.setTextColor(COLOR_RED);
                        tvStatus.setText("⏰ Время вышло. Вес вопроса +1");
                    }
                } catch (Exception ignored) { }
            }
        });

        // Отправляем «просрочено» на сервер в фоне. Переход к следующему
        // вопросу произойдёт только по нажатию кнопки.
        new Thread(new Runnable() {
            public void run() {
                try {
                    answerOffline(q, "", seconds, true);
                } catch (Exception ignored) { }
            }
        }).start();
    }

    /**
     * Нажатие «Показать следующий вопрос» после истечения времени.
     */
    private void goToNextAfterTimeout() {
        expiredLocked = false;
        if (btnNextAfterTimeout != null) {
            btnNextAfterTimeout.setVisibility(View.GONE);
        }

        // Возвращаем «Ответить» и поле ввода — они понадобятся для
        // следующего вопроса.
        if (btnSubmitQuiz != null) btnSubmitQuiz.setVisibility(View.VISIBLE);
        if (answerInput != null) answerInput.setVisibility(View.VISIBLE);

        // Выбираем следующий вопрос и отрисовываем.
        JSONObject next = pickOfflineQuestion();
        if (next != null) {
            try {
                questions = new JSONArray();
                questions.put(next);
                curIndex = 0;
                renderQuestion();
            } catch (Exception e) {
                showError("Ошибка перехода к следующему вопросу:\n" + e.getMessage());
            }
        } else {
            if (bonusQuiz && unlockUntil > System.currentTimeMillis()) {
                bonusQuiz = false;
            }
            startQuestions(false);
        }
    }

    // ------------------------------------------------------------------
    // Отправка ответа
    // ------------------------------------------------------------------

    private class QuestionBridge {
        @JavascriptInterface
        public void onAnswer(String answer) {
            if (webAnswerSent || expiredLocked) return;
            webAnswerSent = true;
            final String a = answer == null ? "" : answer;
            runOnUiThread(new Runnable() {
                public void run() { submitAnswerFromWeb(a); }
            });
        }
    }

    private void submitAnswerFromWeb(final String answer) {
        if (!answering || fingerprint.length() == 0) {
            webAnswerSent = false;
            return;
        }
        answering = false;
        final double seconds = getCurrentAnswerSeconds();
        stopAnswerTimer();

        final JSONObject q = questions.optJSONObject(curIndex);
        Log.i(LOG_TAG, "submitAnswerFromWeb: answer='" + answer
                + "', sec=" + seconds
                + ", qid=" + (q == null ? -1 : q.optInt("question_id")));

        new Thread(new Runnable() {
            public void run() {
                JSONObject local = answerOffline(q, answer, seconds, false);
                if (local == null) {
                    showError("Не удалось проверить ответ");
                    return;
                }
                handleAnswer(local);
            }
        }).start();
    }

    private void submitAnswerText() {
        if (!answering || fingerprint.length() == 0) return;
        answering = false;
        final double seconds = getCurrentAnswerSeconds();
        stopAnswerTimer();

        final String text = answerInput != null ? answerInput.getText().toString().trim() : "";
        final JSONObject q = questions.optJSONObject(curIndex);

        new Thread(new Runnable() {
            public void run() {
                JSONObject local = answerOffline(q, text, seconds, false);
                if (local == null) {
                    showError("Не удалось проверить ответ:\nвопрос не найден в кэше");
                    return;
                }
                handleAnswer(local);
            }
        }).start();
    }

    private void handleAnswer(final JSONObject res) {
        final boolean correct = res.optBoolean("is_correct", false);
        final boolean expired = res.optBoolean("expired", false);
        final String correctAnswer = res.optString("correct_answer", "");
        JSONObject next = res.optJSONObject("next_question");
        if (next == null) next = pickOfflineQuestion();

        final JSONObject ar = res.optJSONObject("answer_result");
        long newUntil = LocalUnlock.get(MainActivity.this);
        if (ar != null) newUntil = QuestionStore.toMillis(ar.optString("unlocked_until", ""));
        if (newUntil <= 0 && correct && !expired
                && LocalUnlock.get(MainActivity.this) > 0) {
            newUntil = LocalUnlock.get(MainActivity.this);
        }

        int earnedMinutes0 = 5;
        JSONObject answeredQ = questions != null ? questions.optJSONObject(curIndex) : null;
        if (ar != null && ar.has("added_minutes")) {
            earnedMinutes0 = Math.max(1, ar.optInt("added_minutes", 1));
        } else if (answeredQ != null) {
            earnedMinutes0 = questionRewardMinutes(answeredQ);
        }
        final int earnedMinutes = earnedMinutes0;

        if (newUntil <= 0 && correct && !expired) {
            newUntil = System.currentTimeMillis() + earnedMinutes * 60 * 1000L;
        }
        if (newUntil > 0) {
            unlockUntil = newUntil;
            AccessState.setUnlockUntil(this, newUntil);
            LocalUnlock.set(this, newUntil);
            startUnlockTicker();
            runOnUiThread(new Runnable() {
                public void run() { updateUnlockTimerUi(); }
            });
        }

        long msPause = 1000;
        if (!correct && !expired) {
            int newWeight = 1;
            if (ar != null && ar.has("new_weight")) {
                newWeight = Math.max(1, ar.optInt("new_weight", 1));
            }
            msPause = newWeight * 1000L;
        }
        if (expired) {
            msPause = 0;
        }
        final long fMsPause = msPause;

        if (!expired) {
            runOnUiThread(new Runnable() {
                public void run() {
                    if (correct) {
                        tvStatus.setTextColor(COLOR_GREEN);
                        tvStatus.setText("✅ Верно! +" + earnedMinutes + " минут");
                        if (tvNextHint != null) tvNextHint.setVisibility(View.GONE);
                    } else {
                        tvStatus.setTextColor(COLOR_RED);
                        tvStatus.setText("❌ Неверно. Правильный ответ: " + correctAnswer);
                    }
                    if (tvUnlock != null) updateUnlockTimerUi();
                }
            });
        }

        if (!correct && !expired) {
            penaltyActive = true;
            setPenaltyButtonsLocked(true);
            startNextQuestionCountdown(fMsPause);
        }

        if (fMsPause > 0) {
            try { Thread.sleep(fMsPause); } catch (Exception e) { }
        }

        if (!correct && !expired) {
            penaltyActive = false;
            setPenaltyButtonsLocked(false);
        }

        runOnUiThread(new Runnable() {
            public void run() {
                if (tvNextHint != null) {
                    tvNextHint.setText("");
                    tvNextHint.setVisibility(View.GONE);
                }
            }
        });
        if (Looper.myLooper() == Looper.getMainLooper()) {
            stopNextQuestionCountdown();
        } else {
            runOnUiThread(new Runnable() {
                public void run() { stopNextQuestionCountdown(); }
            });
        }

        // Если время истекло — НЕ переходим к следующему вопросу здесь.
        // Ждём нажатия кнопки «Показать следующий вопрос».
        if (expired) {
            return;
        }

        final JSONObject fNext = next;
        runOnUiThread(new Runnable() {
            public void run() {
                if (fNext != null) {
                    try {
                        questions = new JSONArray();
                        questions.put(fNext);
                        curIndex = 0;
                        renderQuestion();
                    } catch (Exception e) {
                        showError("Ошибка перехода к следующему вопросу:\n" + e.getMessage());
                    }
                } else {
                    if (bonusQuiz && unlockUntil > System.currentTimeMillis()) {
                        bonusQuiz = false;
                    }
                    startQuestions(false);
                }
            }
        });
    }

    private void finishBonusQuiz() {
        if (penaltyActive) {
            toast("Дождитесь окончания штрафного времени");
            return;
        }
        bonusQuiz = false;
        answering = false;
        stopNextQuestionCountdown();
        stopAnswerTimer();
        applyAccessScreen();
    }

    private static final class LocalUnlock {
        private static final String KEY_UNLOCK = "local_unlock_until";
        static long get(Context ctx) {
            return ctx.getSharedPreferences(PREFS_OFFLINE, Context.MODE_PRIVATE).getLong(KEY_UNLOCK, 0);
        }
        static void set(Context ctx, long v) {
            ctx.getSharedPreferences(PREFS_OFFLINE, Context.MODE_PRIVATE).edit().putLong(KEY_UNLOCK, v).commit();
        }
    }

    private JSONArray loadQuestionCache() { return QuestionStore.loadCache(this); }

    private int questionRewardMinutes(JSONObject q) { return QuestionStore.rewardMinutes(this, q); }

    private String normalizeMathAnswer(String text) {
        String t = (text == null ? "" : text).trim();
        if (t.length() == 0) return "";
        try {
            double num = Double.parseDouble(t.replace(",", "."));
            if (num == Math.floor(num) && !Double.isInfinite(num)) return String.valueOf((long) num);
            return String.valueOf(num);
        } catch (Exception e) {
            return t.toLowerCase();
        }
    }

    private JSONObject pickOfflineQuestion() { return QuestionStore.pickNext(this); }

    private JSONObject answerOffline(JSONObject question, String text,
                                      double seconds, boolean expired) {
        try {
            JSONArray cache = loadQuestionCache();
            int qid = question.optInt("question_id");
            JSONObject found = null;
            for (int i = 0; i < cache.length(); i++) {
                JSONObject q = cache.optJSONObject(i);
                if (q.optInt("question_id") == qid) { found = q; break; }
            }
            if (found == null) return null;

            String correctAnswer = found.optString("correct_answer", "");
            boolean correct = !expired
                    && normalizeMathAnswer(text).equals(normalizeMathAnswer(correctAnswer));

            int minutes = questionRewardMinutes(found);

            int newWeight = QuestionStore.applyAnswerToWeight(
                    MainActivity.this, qid, correct, seconds, expired);

            QuestionStore.setAnswerFields(
                    MainActivity.this, qid, correct, newWeight, text, seconds, expired);

            QuestionStore.pushAnswerInBackground(
                    MainActivity.this, fingerprint, qid);

            if (correct && !expired) {
                long now = System.currentTimeMillis();
                long base = Math.max(unlockUntil,
                        Math.max(LocalUnlock.get(MainActivity.this), now));
                long extended = base + minutes * 60L * 1000L;
                LocalUnlock.set(MainActivity.this, extended);
                AccessState.setUnlockUntil(MainActivity.this, extended);
                if (extended > unlockUntil) {
                    unlockUntil = extended;
                    startUnlockTicker();
                }
            }

            JSONObject result = new JSONObject();
            result.put("question_id", qid);
            result.put("is_correct", correct);
            result.put("correct_answer", correctAnswer);
            result.put("expired", expired);
            JSONObject ar = new JSONObject();
            ar.put("added_minutes", (correct && !expired) ? minutes : 0);
            ar.put("new_weight", newWeight);
            result.put("answer_result", ar);
            return result;
        } catch (Exception e) {
            Log.e(LOG_TAG, "answerOffline: упал", e);
            return null;
        }
    }

    private void showUnlocked(long untilMillis) {
        unlockUntil = untilMillis;
        AccessState.setUnlockUntil(this, unlockUntil);
        startUnlockTicker();
        runOnUiThread(new Runnable() {
            public void run() {
                permissionsScreenShowing = false;
                onUnlockedScreen = true;
                errorScreenShowing = false;

                if (!unlockedScreenBuilt) {
                    root.removeAllViews();
                    tvUnlockedTitle = makeText("🎉 Доступ разрешён!", 30, COLOR_GREEN, true);
                    tvUnlockedSub = makeText("Каждый верный ответ прибавляет минуты (зависит от веса вопроса).", 18, COLOR_SUB, false);
                    tvUnlock = makeText("--:--", 40, COLOR_ACCENT, true);
                    updateUnlockTimerUi();

                    btnSolve = makeButton("Решать задачи");
                    btnSolve.setOnClickListener(new View.OnClickListener() {
                        public void onClick(View v) { startQuestions(true); }
                    });

                    btnClose = makeButton("Пользоваться телефоном");
                    btnClose.setOnClickListener(new View.OnClickListener() {
                        public void onClick(View v) { finish(); }
                    });

                    btnParentUnlocked = makeParentButton();

                    root.addView(tvUnlockedTitle);
                    root.addView(makeSpace(16));
                    root.addView(tvUnlockedSub);
                    root.addView(makeSpace(24));
                    root.addView(tvUnlock);
                    root.addView(makeSpace(24));
                    root.addView(btnSolve);
                    root.addView(makeSpace(12));
                    root.addView(btnClose);
                    root.addView(makeSpace(24));
                    root.addView(btnParentUnlocked);
                    unlockedScreenBuilt = true;
                } else {
                    root.removeAllViews();
                    root.addView(tvUnlockedTitle);
                    root.addView(makeSpace(16));
                    root.addView(tvUnlockedSub);
                    root.addView(makeSpace(24));
                    root.addView(tvUnlock);
                    root.addView(makeSpace(24));
                    root.addView(btnSolve);
                    root.addView(makeSpace(12));
                    root.addView(btnClose);
                    root.addView(makeSpace(24));
                    root.addView(btnParentUnlocked);
                }
                updateUnlockTimerUi();
            }
        });
    }

    private void showError(final String msg) {
        runOnUiThread(new Runnable() {
            public void run() {
                permissionsScreenShowing = false;
                root.removeAllViews();
                errorScreenShowing = true;
                lastErrorMsg = msg;

                if (!errorScreenBuilt) {
                    tvErrorText = makeText("", 20, COLOR_RED, false);
                    btnErrorRetry = makeButton("Повторить");
                    btnErrorRetry.setOnClickListener(new View.OnClickListener() {
                        public void onClick(View v) {
                            new Thread(new Runnable() {
                                public void run() { initFromServer(); }
                            }).start();
                        }
                    });
                    root.addView(tvErrorText);
                    root.addView(makeSpace(16));
                    root.addView(btnErrorRetry);
                    errorScreenBuilt = true;
                } else {
                    root.addView(tvErrorText);
                    root.addView(makeSpace(16));
                    root.addView(btnErrorRetry);
                }
                tvErrorText.setText(msg);
            }
        });
    }

    private TextView makeText(String text, int size, int color, boolean bold) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(size);
        tv.setTextColor(color);
        tv.setPadding(8, 8, 8, 8);
        return tv;
    }

    private Button makeButton(String text) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextSize(24);
        b.setTextColor(Color.WHITE);
        b.setBackgroundColor(COLOR_ACCENT);
        b.setHeight(60);
        b.setPadding(16, 12, 16, 12);
        return b;
    }

    private View makeSpace(int px) {
        android.widget.Space v = new android.widget.Space(this);
        v.setLayoutParams(new ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, px));
        return v;
    }

    private void showChangePasswordDialog() {
        final EditText current = new EditText(this);
        current.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        current.setHint("Текущий пароль");

        final EditText fresh = new EditText(this);
        fresh.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        fresh.setHint("Новый пароль (мин. 4 символа)");

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(24, 16, 24, 0);
        box.addView(current);
        box.addView(makeSpace(12));
        box.addView(fresh);

        new android.app.AlertDialog.Builder(this)
                .setTitle("Изменить пароль")
                .setView(box)
                .setPositiveButton("Сохранить", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface dialog, int which) {
                        if (!ParentGuard.checkPassword(MainActivity.this, current.getText().toString())) {
                            toast("Неверный текущий пароль");
                            return;
                        }
                        String np = fresh.getText().toString();
                        if (np.length() < 4) {
                            toast("Новый пароль слишком короткий (мин. 4 символа)");
                            return;
                        }
                        ParentGuard.setPassword(MainActivity.this, np);
                        toast("Пароль изменён");
                    }
                })
                .setNegativeButton("Отмена", null)
                .show();
    }

    private void showMessageDialog(String title, String message) {
        new android.app.AlertDialog.Builder(this)
                .setTitle(title)
                .setMessage(message)
                .setPositiveButton("OK", null)
                .show();
    }

    private void confirmDialog(String title, String message, final Runnable action) {
        new android.app.AlertDialog.Builder(this)
                .setTitle(title)
                .setMessage(message)
                .setPositiveButton("Да", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface dialog, int which) { action.run(); }
                })
                .setNegativeButton("Отмена", null)
                .show();
    }

    private void toast(final String msg) {
        runOnUiThread(new Runnable() {
            public void run() {
                Toast.makeText(MainActivity.this, msg, Toast.LENGTH_LONG).show();
            }
        });
    }

    // ------------------------------------------------------------------
    // Служебные таймеры
    // ------------------------------------------------------------------

    private void startNextQuestionCountdown(final long totalMs) {
        if (totalMs <= 0) return;
        final long startMs = System.currentTimeMillis();

        runOnUiThread(new Runnable() {
            public void run() {
                if (tvNextHint == null) return;
                long s = Math.max(1, (totalMs + 999) / 1000);
                tvNextHint.setText("⏱ Следующий вопрос через " + s + " с");
                tvNextHint.setTextColor(COLOR_ACCENT);
                tvNextHint.setVisibility(View.VISIBLE);
            }
        });

        countdownHandler = new Handler(Looper.getMainLooper());
        countdownTask = new Runnable() {
            @Override
            public void run() {
                long elapsed = System.currentTimeMillis() - startMs;
                long left = totalMs - elapsed;
                if (left <= 0) {
                    if (tvNextHint != null) tvNextHint.setVisibility(View.GONE);
                    return;
                }
                if (tvNextHint != null) {
                    long s = Math.max(1, (left + 999) / 1000);
                    tvNextHint.setText("⏱ Следующий вопрос через " + s + " с");
                }
                if (countdownHandler != null) {
                    try { countdownHandler.postDelayed(countdownTask, 200); } catch (Exception e) { }
                }
            }
        };
        try { countdownHandler.post(countdownTask); } catch (Exception e) { }
    }

    private void stopNextQuestionCountdown() {
        if (countdownHandler != null) {
            try { countdownHandler.removeCallbacksAndMessages(null); } catch (Exception ignored) { }
        }
        countdownTask = null;
        if (tvNextHint != null) {
            tvNextHint.setText("");
            tvNextHint.setVisibility(View.GONE);
        }
    }

    private void setPenaltyButtonsLocked(final boolean locked) {
        runOnUiThread(new Runnable() {
            public void run() {
                if (btnBonusDone != null) {
                    btnBonusDone.setEnabled(!locked);
                    btnBonusDone.setBackgroundColor(locked ? COLOR_DISABLED : COLOR_BG);
                    btnBonusDone.setTextColor(locked ? COLOR_SUB : Color.WHITE);
                }
                if (btnParentQuiz != null) {
                    btnParentQuiz.setEnabled(!locked);
                    btnParentQuiz.setBackgroundColor(locked ? COLOR_DISABLED : COLOR_BG);
                    btnParentQuiz.setTextColor(locked ? COLOR_SUB : Color.WHITE);
                }
            }
        });
    }

    private void startUnlockTicker() {
        if (unlockTickerHandler != null && unlockTickerTask != null) return;
        if (unlockTickerHandler == null) unlockTickerHandler = new Handler(Looper.getMainLooper());
        unlockTickerTask = new Runnable() {
            @Override
            public void run() {
                updateUnlockTimerUi();
                if (unlockTickerHandler != null) {
                    try { unlockTickerHandler.postDelayed(unlockTickerTask, 1000); } catch (Exception ignored) { }
                }
            }
        };
        try { unlockTickerHandler.post(unlockTickerTask); } catch (Exception e) { }
    }

    private void stopUnlockTicker() {
        if (unlockTickerHandler != null) {
            try { unlockTickerHandler.removeCallbacksAndMessages(null); } catch (Exception ignored) { }
        }
        unlockTickerTask = null;
    }

    private void updateUnlockTimerUi() {
        long now = System.currentTimeMillis();
        long left = unlockUntil - now;

        if (tvUnlock != null) {
            if (left > 0) {
                long m = left / 60000;
                long s = (left % 60000) / 1000;
                tvUnlock.setText("⏳ Заблокируется через " + String.format("%d:%02d", m, s));
                tvUnlock.setTextColor(COLOR_ACCENT);
            } else {
                tvUnlock.setText("🔒 Телефон заблокирован");
                tvUnlock.setTextColor(COLOR_RED);
            }
        }

        if (left <= 0 && onUnlockedScreen) {
            onUnlockedScreen = false;
            showLocked();
        }
    }

    private TextView makeUnlockTimerLabel() {
        TextView t = makeText("", 18, COLOR_SUB, true);
        t.setTextSize(18);
        return t;
    }

    private void maybeShowBlockerOnResume() {
        if (pendingQuizStart) return;
        if (System.currentTimeMillis() < quietUntil) return;

        long now = System.currentTimeMillis();
        if (unlockUntil > 0 && now >= unlockUntil && !onUnlockedScreen && !blockerActive) {
            if (BlockerOverlay.canDrawOverlays(this)) showBlockerPanel();
            else ensureOverlayPermission();
        }
    }

    private void ensureOverlayPermission() {
        if (Build.VERSION.SDK_INT >= 23 && !Settings.canDrawOverlays(this)) {
            try {
                Intent intent = new Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:" + getPackageName()));
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(intent);
            } catch (Exception e) { e.printStackTrace(); }
        }
    }

    private void showBlockerPanel() {
        if (blockerActive) return;
        if (fingerprint.length() == 0) { ReminderNotifier.show(this); return; }
        JSONObject q = QuestionStore.pickNext(this);
        if (q == null) {
            try {
                JSONArray cache = QuestionStore.loadCache(this);
                if (cache.length() > 0) q = cache.optJSONObject(0);
            } catch (Exception e) { }
        }
        if (q == null) { ReminderNotifier.show(this); return; }
        final String questionText = q.optString("text", "");
        blocker.show(questionText);
        blockerActive = true;
    }

    private void hideBlockerPanel() {
        blocker.hide();
        blockerActive = false;
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        isActivityVisible = false;
        stopUnlockTicker();
        stopNextQuestionCountdown();
        stopAnswerTimer();
        if (blocker != null) hideBlockerPanel();
        if (webQuestion != null) {
            try {
                webQuestion.removeJavascriptInterface("Android");
                webQuestion.loadUrl("about:blank");
                webQuestion.destroy();
            } catch (Exception ignored) { }
            webQuestion = null;
        }
        unlockTickerHandler = null;
        unlockTickerTask = null;
        countdownHandler = null;
        countdownTask = null;
        answerTimerHandler = null;
        answerTimerTask = null;
        tvAnswerTimer = null;
        tvQuestion = null;
        tvReward = null;
        tvStatus = null;
        tvNextHint = null;
        tvUnlock = null;
        answerInput = null;
        answersPanel = null;
        tvLockedTitle = null;
        tvLockedSub = null;
        btnStartQuiz = null;
        btnParentLocked = null;
        tvUnlockedTitle = null;
        tvUnlockedSub = null;
        tvCountdownBig = null;
        btnSolve = null;
        btnClose = null;
        btnParentUnlocked = null;
        btnParentQuiz = null;
        btnNextAfterTimeout = null;
        tvErrorText = null;
        btnErrorRetry = null;
        tvLoading = null;
        lockedScreenBuilt = false;
        unlockedScreenBuilt = false;
        errorScreenBuilt = false;
        quizPanelBuilt = false;
        permissionsScreenShowing = false;
    }

    @Override
    protected void onPause() {
        super.onPause();
        isActivityVisible = false;
        stopUnlockTicker();
        stopNextQuestionCountdown();
        // Таймер ответа на паузу НЕ останавливаем: ученик мог свернуть
        // приложение, а лимит времени идёт от момента показа.
        if (blocker != null) hideBlockerPanel();
        if (webQuestion != null) {
            try { webQuestion.onPause(); } catch (Exception ignored) { }
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        isActivityVisible = true;
        if (fingerprint == null || fingerprint.length() == 0) {
            String fp = QuestionStore.getFingerprint(this);
            if (fp != null && fp.length() > 0) fingerprint = fp;
        }
        MonitorService.start(this);
        if (permissionsScreenShowing) showPermissionsScreen();
        if (fingerprint.length() > 0) startUnlockTicker();
        if (!pendingQuizStart) {
            maybeShowBlockerOnResume();
        }
        if (webQuestion != null) {
            try { webQuestion.onResume(); } catch (Exception ignored) { }
        }
    }
}