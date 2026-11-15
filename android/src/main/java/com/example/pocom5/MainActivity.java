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
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.util.ArrayList;
import org.json.JSONArray;
import org.json.JSONObject;

public class MainActivity extends Activity {

    private static final String LOG_TAG = "MainActivity";


    public static volatile long quietUntil = 0;
    public static volatile boolean isActivityVisible = false;

    private volatile boolean localReady = false;
    private volatile boolean initializing = false;
    private LinearLayout root;
    private ParentDashboard parentDashboard;
    private volatile boolean parentMode=false;
    private boolean parentDetailOpen=false;
    private volatile int quizGeneration=0;
    private boolean permissionsFromParent=false;
    private long parentAuthenticatedAt=0;
    private boolean returnToThemeSettings;
    private static final class ThemeReturn {
        final long authenticatedAt;
        ThemeReturn(long value){authenticatedAt=value;}
    }
    @Override public Object onRetainNonConfigurationInstance() {
        return returnToThemeSettings&&parentMode ? new ThemeReturn(parentAuthenticatedAt) : null;
    }
    private BundledAudio audio;
    private long audioStartedAt=0, audioPausedMs=0;
    private Button btnListenQuestion,btnListenHelp,btnListenFeedback;

    public static final String EXTRA_START_QUIZ = "start_quiz";

    private volatile boolean pendingQuizStart = false;

    private JSONArray questions;
    private int curIndex = 0;
    private boolean answering = false;
    private boolean penaltyActive = false;
    private boolean expiredLocked = false;

    private TextView tvQuestion;
    private TextView tvReward;
    private TextView tvStatus;
    private TextView tvNextHint;
    private TextView tvAnswerTimer;
    private LinearLayout answersPanel;


    private EditText answerInput;

    private boolean quizPanelBuilt = false;
    private Button btnSubmitQuiz;
    private Button btnBonusDone;
    private Button btnParentQuiz;
    private Button btnNextAfterTimeout;

    private Handler answerTimerHandler;
    private Runnable answerTimerTask;
    private long answerTimerStartMs = 0;
    private boolean answerTimerExpired = false;

    private long unlockUntil = 0;
    private TextView tvUnlock;
    private Handler unlockTickerHandler;
    private Runnable unlockTickerTask;
    private boolean onUnlockedScreen = false;
    private LearningSession learningSession;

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

    }

    private void showPermissionsScreen() {
        quietUntil=System.currentTimeMillis()+300000L;
        permissionsScreenShowing = true;
        clearRoot();

        ScrollView scroll = new ScrollView(this);
        scroll.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(content);

        TextView title = makeText("Настройка защиты", 28, UiStyle.BLUE, true);
        TextView sub = makeText(
                "Чтобы блокировка работала надёжно — даже когда приложение "
              + "свёрнуто, экран выключен или телефон перезагружен — "
              + "выдайте разрешения:",
                16, UiStyle.SECONDARY, false);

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

        Button confirmAutostart = makeButton("Я разрешил автозапуск и работу в фоне");
        confirmAutostart.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                setAutostartConfirmed();
                showPermissionsScreen();
            }
        });
        content.addView(confirmAutostart);
        content.addView(makeText("На POCO/Xiaomi дополнительно закрепите приложение замком в недавних. "
                + "Названия пунктов зависят от версии системы. Автозапуск подтверждается вами вручную. "
                + "После принудительной остановки Android не запустит приложение сам — откройте его снова. "
                + "После перезагрузки разблокируйте телефон. Никакая настройка не гарантирует, что система никогда не завершит процесс.",
                15,UiStyle.SECONDARY,false));
        content.addView(makeSpace(24));

        Button ok = makeButton("Продолжить");
        ok.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if (!haveAllPermissions()) {
                    toast("Часть разрешений не выдана — блокировка может работать с задержкой");
                }
                if(permissionsFromParent) {permissionsFromParent=false;openParentWorkspace(false);}
                else startLocalFlow();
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
                 + "Разрешите «Тренажёру» автозапуск и фоновую работу.";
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
        UiStyle.card(row);
        LinearLayout.LayoutParams rowParams=new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.WRAP_CONTENT);
        rowParams.bottomMargin=UiStyle.dp(this,12);
        row.setLayoutParams(rowParams);

        TextView t = makeText((granted ? "✅ " : "⚠️ ") + label,
                18, granted ? UiStyle.SUCCESS : UiStyle.BLUE, true);
        row.addView(t);

        TextView h = makeText(hint, 13, UiStyle.SECONDARY, false);
        row.addView(h);

        if (!granted) {
            Button b = new Button(this);
            UiStyle.button(b,true);
            b.setText("Открыть настройки");
            b.setTextSize(16);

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
                if(permissionsFromParent) showPermissionsScreen();else startLocalFlow();
            }
        }
    }

    @Override
    protected void onCreate(android.os.Bundle savedInstanceState) {
        setTheme(UiStyle.theme(this));
        super.onCreate(savedInstanceState);

        audio=new BundledAudio(this);
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(UiStyle.BACKGROUND);
        root.setPadding(UiStyle.dp(this,20),UiStyle.dp(this,16),UiStyle.dp(this,20),UiStyle.dp(this,16));
        android.widget.FrameLayout page = new android.widget.FrameLayout(this);
        page.setBackgroundColor(UiStyle.BACKGROUND);
        int width = Math.min(getResources().getDisplayMetrics().widthPixels,UiStyle.dp(this,640));
        page.addView(root,new android.widget.FrameLayout.LayoutParams(width,ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.Gravity.TOP | android.view.Gravity.CENTER_HORIZONTAL));
        setContentView(page);
        getWindow().setStatusBarColor(UiStyle.BACKGROUND);
        getWindow().setNavigationBarColor(UiStyle.BACKGROUND);
        int systemUi = UiStyle.isDark(this)?0:View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
        if (Build.VERSION.SDK_INT>=26 && !UiStyle.isDark(this)) systemUi |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        getWindow().getDecorView().setSystemUiVisibility(systemUi);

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
        } else if (getLastNonConfigurationInstance() instanceof ThemeReturn &&
                android.os.SystemClock.elapsedRealtime()-((ThemeReturn)getLastNonConfigurationInstance()).authenticatedAt<300000L) {
            parentMode=true;parentAuthenticatedAt=((ThemeReturn)getLastNonConfigurationInstance()).authenticatedAt;
            openParentWorkspace(!ChildProfile.configured(this));
            if(ChildProfile.configured(this))parentDashboard.openSettings();
        } else if (!haveAllPermissions()) {
            showPermissionsScreen();
        } else {
            startLocalFlow();
        }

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
        if(learningSession!=null) {
            if(learningSession.back()) return;
            closeLearning();applyLocalStateAndShow();return;
        }
        if(parentMode) {
            if(parentDetailOpen) {openParentWorkspace(false);return;}
            if(permissionsScreenShowing) {permissionsFromParent=false;openParentWorkspace(false);return;}
            if(parentDashboard!=null && parentDashboard.back()) return;
            startLocalFlow();return;
        }
        if (penaltyActive) {
            toast("Дождитесь окончания штрафного времени");
            return;
        }
        if (expiredLocked) {
            toast("Нажмите «Решать дальше»");
            return;
        }
        super.onBackPressed();
    }

    private void startLocalFlow() {
        closeLearning();
        quietUntil=System.currentTimeMillis()+5000L;
        leaveParentWorkspace();
        permissionsScreenShowing = false;
        if(!ChildProfile.configured(this)) {
            clearRoot();
            root.addView(makeText("Настройте занятия ребёнка",26,UiStyle.TEXT,true));
            root.addView(makeText("Родитель выбирает возраст и направления занятий. Прежний прогресс сохранён.",17,UiStyle.SECONDARY,false));
            root.addView(makeParentButton());
            return;
        }
        if (initializing) return;
        if (localReady) { applyLocalStateAndShow(); return; }
        initializing = true;
        showLoading("Подготовка таблицы умножения…");
        new Thread(new Runnable() {
            public void run() {
                try {
                    QuestionStore.initialize(MainActivity.this);
                    runOnUiThread(new Runnable() {
                        public void run() {
                            initializing = false;
                            localReady = true;
                            applyLocalStateAndShow();
                        }
                    });
                } catch (final Exception e) {
                    initializing = false;
                    showError("Не удалось открыть локальную базу: " + e.getMessage());
                }
            }
        }, "local-init").start();
    }

    private void showParentSetup() {
        permissionsScreenShowing = false;
        clearRoot();

        TextView title = makeText("Родительский контроль", 28, UiStyle.BLUE, true);
        TextView info = makeText(
                "Таблица умножения, маленькие шаги и понятный прогресс.\n\n"
                        + "Чтобы защитить настройки от случайного изменения, "
                        + "задайте пароль. Приложение станет администратором устройства: "
                        + "обычного администратора можно отключить в настройках Android.",
                16, UiStyle.SECONDARY, false);

        final EditText password = new EditText(this);
        password.setHint("Придумайте пароль (мин. 4 символа)");
        password.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        password.setTextSize(20);
        password.setTextColor(UiStyle.TEXT);
        UiStyle.input(password);

        final EditText confirm = new EditText(this);
        confirm.setHint("Повторите пароль");
        confirm.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        confirm.setTextSize(20);
        confirm.setTextColor(UiStyle.TEXT);
        UiStyle.input(confirm);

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
                openParentWorkspace(true);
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
        scrollPageContent();
    }

    private Button makeParentButton() {
        Button b = new Button(this);
        b.setText("Родительский режим");
        UiStyle.button(b,true);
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
        UiStyle.input(input);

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

    private void showParentalPanel() { openParentWorkspace(!ChildProfile.configured(this)); }

    private void leaveParentWorkspace() {
        if(parentDashboard!=null) {parentDashboard.close();parentDashboard=null;}
        parentMode=false;
    }
    private void openParentWorkspace(final boolean onboarding) {
        closeLearning();
        quizGeneration++;
        penaltyActive=false;expiredLocked=false;
        parentDetailOpen=false;
        quietUntil=System.currentTimeMillis()+300000L;
        if(!parentMode) parentAuthenticatedAt=android.os.SystemClock.elapsedRealtime();
        if(parentDashboard!=null) parentDashboard.close();
        parentMode=true;
        permissionsScreenShowing=false;
        onUnlockedScreen=false;
        answering=false;
        stopAnswerTimer();stopNextQuestionCountdown();stopUnlockTicker();
        audio.stop();
        if(answerInput!=null) {
            android.view.inputmethod.InputMethodManager input=(android.view.inputmethod.InputMethodManager)getSystemService(INPUT_METHOD_SERVICE);
            if(input!=null) input.hideSoftInputFromWindow(answerInput.getWindowToken(),0);
        }
        clearRoot();
        parentDashboard=new ParentDashboard(this,root,new ParentDashboard.Actions() {
            public void leave() {startLocalFlow();}
            public void themeChanged() {returnToThemeSettings=true;CountdownWidgetProvider.updateAll(MainActivity.this);recreate();}
            public void permissions() {permissionsFromParent=true;showPermissionsScreen();}
            public void password() {showChangePasswordDialog();}
            public void weights() {showAnalytics(0,"all");}
            public void lock() {ParentGuard.lockScreen(MainActivity.this);}
            public String protectionStatus() {
                return "Поверх приложений: "+(BlockerOverlay.canDrawOverlays(MainActivity.this) ? "разрешено" : "нужно разрешение")
                    +"\nУведомления: "+(hasNotificationPermission() ? "разрешены" : "нужно разрешение")
                    +"\nБатарея: "+(isIgnoringBatteryOptimizations() ? "без оптимизации" : "проверьте ограничения")
                    +"\nАвтозапуск: "+(isAutostartConfirmed() ? "подтверждён вами" : "не подтверждён")
                    +"\nАдминистратор: "+(ParentGuard.isAdmin(MainActivity.this) ? "активен" : "не активен");
            }
            public void profileSaved(boolean first) {
                toast("Программа сохранена. Прогресс не сброшен.");
                if(first) {
                    leaveParentWorkspace();
                    if(haveAllPermissions()) startLocalFlow();else showPermissionsScreen();
                }
            }
            public void disable() {
                confirmDialog("Снять защиту?","Монитор будет остановлен, родительский пароль удалён. Прогресс обучения сохранится.",new Runnable() {
                    public void run() {
                        leaveParentWorkspace();MonitorService.stop(MainActivity.this);AccessState.clear(MainActivity.this);
                        LocalUnlock.set(MainActivity.this,0);unlockUntil=0;
                        ParentGuard.unblockUninstall(MainActivity.this);ParentGuard.disableAdmin(MainActivity.this);ParentGuard.clear(MainActivity.this);
                        showParentSetup();
                    }
                });
            }
        });
        parentDashboard.open(onboarding);
    }

    private void showCompleted() {
        answering=false;
        onUnlockedScreen=false;
        permissionsScreenShowing=false;
        stopAnswerTimer();
        stopNextQuestionCountdown();
        stopUnlockTicker();
        hideBlockerPanel();
        clearRoot();
        root.addView(makeText("Выбранные примеры освоены!",28,UiStyle.SUCCESS,true));
        root.addView(makeText("Все примеры выбранного диапазона имеют нулевой вес. Родитель может расширить диапазон или начать повторение.",18,UiStyle.TEXT,false));
        root.addView(makeParentButton());
        Button close=makeButton("Закрыть");
        close.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { finish(); }
        });
        root.addView(close);
    }

    private void showCacheScreen() { showAnalytics(0, "all"); }

    private void showAnalytics(final int page, final String filter) {
        parentDetailOpen=true;
        permissionsScreenShowing = false;
        clearRoot();
        root.addView(makeText("Умножение до "+ChildProfile.range(this)+" — веса",22,UiStyle.BLUE,true));
        final JSONArray window = QuestionStore.selection(this);
        int sum = 0;
        java.util.Map<Integer, Integer> selected = new java.util.HashMap<Integer, Integer>();
        for (int i=0; i<window.length(); i++) {
            JSONObject q = window.optJSONObject(i);
            int w = q.optInt("weight");
            sum += w;
            selected.put(q.optInt("question_id"),w);
        }
        root.addView(makeText("Выборка: " + window.length() + " вопросов, вес " + sum
                + ". Вероятность = вес / вес выборки. Нулевые веса исключены.", 14, UiStyle.SECONDARY, false));
        LinearLayout filters = new LinearLayout(this);
        String[] keys = {"all", "active", "mastered", "window"};
        String[] labels = {"Все", "В работе", "Освоено", "Сейчас"};
        for (int i=0; i<keys.length; i++) {
            final String key = keys[i];
            Button b = makeButton(labels[i]);
            b.setTextSize(12);
            b.setPadding(UiStyle.dp(this,4),UiStyle.dp(this,12),UiStyle.dp(this,4),UiStyle.dp(this,12));
            b.setEnabled(!filter.equals(key));
            b.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { showAnalytics(0,key); }
            });
            LinearLayout.LayoutParams chipParams=new LinearLayout.LayoutParams(0,ViewGroup.LayoutParams.WRAP_CONTENT,1f);
            chipParams.setMargins(i==0 ? 0 : UiStyle.dp(this,4),UiStyle.dp(this,8),0,UiStyle.dp(this,8));
            filters.addView(b,chipParams);
        }
        root.addView(filters);
        JSONArray rows = "window".equals(filter) ? window : QuestionStore.analytics(this,page,filter);
        int count = "window".equals(filter) ? window.length() : QuestionStore.count(this,filter);
        int start = "window".equals(filter) ? page*100 : 0;
        int end = Math.min(rows.length(),start+100);
        StringBuilder body = new StringBuilder();
        for (int i=start; i<end; i++) {
            JSONObject q = rows.optJSONObject(i);
            int id = q.optInt("question_id");
            double chance = sum>0 && selected.containsKey(id) ? selected.get(id)*100.0/sum : 0;
            body.append(q.optString("text")).append("  вес: ").append(q.optInt("weight"))
                .append(String.format(java.util.Locale.getDefault(),"  шанс: %.2f%%",chance))
                .append("\nОтветов: ").append(q.optInt("attempts"))
                .append(", верных: ").append(q.optInt("correct")).append("\n\n");
        }
        if (rows.length()==0) body.append("В этой группе пока нет вопросов.");
        ScrollView scroll = new ScrollView(this);
        TextView details=makeText(body.toString(),16,UiStyle.TEXT,false);
        UiStyle.card(details);
        scroll.addView(details);
        root.addView(scroll,new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,0,1f));
        root.addView(makeText("Страница " + (page+1) + " / " + Math.max(1,(count+99)/100),14,UiStyle.SECONDARY,false));
        LinearLayout nav = new LinearLayout(this);
        Button prev = makeButton("←"); prev.setEnabled(page>0);
        prev.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { showAnalytics(page-1,filter); }
        });
        Button next = makeButton("→"); next.setEnabled((page+1)*100<count);
        next.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { showAnalytics(page+1,filter); }
        });
        nav.addView(prev,new LinearLayout.LayoutParams(0,ViewGroup.LayoutParams.WRAP_CONTENT,1f));
        nav.addView(next,new LinearLayout.LayoutParams(0,ViewGroup.LayoutParams.WRAP_CONTENT,1f));
        root.addView(nav);
        Button back=makeButton("Родительский режим");
        back.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { showParentalPanel(); }
        });
        root.addView(back);
    }

    private void applyLocalStateAndShow() {
        unlockUntil = LocalUnlock.get(this);
        AccessState.setUnlockUntil(this, unlockUntil);
        MonitorService.start(this);
        applyAccessScreen();
        maybeAutoStartQuiz();
    }

    private void applyAccessScreen() {
        if (!QuestionStore.hasQuestions(this) && LearningStore.selected(this).size()==1 && LearningStore.selected(this).contains("multiplication")) { showCompleted(); return; }
        startUnlockTicker();
        if (unlockUntil > System.currentTimeMillis()) {
            showUnlocked(unlockUntil);
        } else {
            showLocked();
        }
    }

    private void maybeAutoStartQuiz() {
        if (!pendingQuizStart) return;
        pendingQuizStart = false;
        runOnUiThread(new Runnable() {
            @Override
            public void run() { startQuestions(false); }
        });
    }

    private void showLocked() {
        runOnUiThread(new Runnable() {
            public void run() {
                permissionsScreenShowing = false;
                onUnlockedScreen = false;
                errorScreenShowing = false;

                if (!lockedScreenBuilt) {
                    clearRoot();
                    tvUnlock = makeUnlockTimerLabel();
                    tvUnlock.setTextSize(28);
                    updateUnlockTimerUi();
                    root.addView(tvUnlock);
                    root.addView(makeSpace(16));

                    tvLockedSub = makeText(
                            "Чтобы получить доступ,\nреши примеры без ошибок!",
                            20, UiStyle.SECONDARY, false);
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
                    clearRoot();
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

    private void closeLearning() {
        if(learningSession!=null) {learningSession.close();learningSession=null;}
    }
    private void showLearningCatalog() {
        closeLearning();quizGeneration++;answering=false;onUnlockedScreen=false;
        stopAnswerTimer();stopNextQuestionCountdown();stopUnlockTicker();audio.stop();clearRoot();
        learningSession=new LearningSession(this,root,new LearningSession.Actions() {
            public void multiplication(){closeLearning();startMultiplication(false);}
            public void parent(){askPassword("Введите пароль родителя",()->showParentalPanel());}
            public void home(){closeLearning();applyLocalStateAndShow();}
            public void reward(int minutes){
                if(minutes<=0)return;
                unlockUntil=Math.max(LocalUnlock.get(MainActivity.this),System.currentTimeMillis())+minutes*60000L;
                LocalUnlock.set(MainActivity.this,unlockUntil);AccessState.setUnlockUntil(MainActivity.this,unlockUntil);
            }
        });
        learningSession.catalog();
    }
    private void startQuestions(final boolean bonus, final boolean retried) {
        if(!LearningStore.selected(this).equals(new java.util.HashSet<>(java.util.Arrays.asList("multiplication")))) {showLearningCatalog();return;}
        startMultiplication(bonus);
    }
    private void startMultiplication(final boolean bonus) {
        JSONObject offline = pickOfflineQuestion();
        if (offline != null) {
            JSONObject wrapped = new JSONObject();
            try { wrapped.put("question", offline); } catch (Exception e) { }
            beginQuiz(wrapped, bonus);
            return;
        }

        showCompleted();
    }

    private void showLoading(String msg) {
        final String fMsg = msg;
        runOnUiThread(new Runnable() {
            public void run() {
                permissionsScreenShowing = false;
                errorScreenShowing = false;
                clearRoot();
                if (tvLoading == null) tvLoading = makeText("", 22, UiStyle.SECONDARY, false);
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

    private void renderQuestion() {
        permissionsScreenShowing = false;
        errorScreenShowing = false;
        audio.stop();
        stopNextQuestionCountdown();
        stopAnswerTimer();

        expiredLocked = false;

        JSONObject q = questions.optJSONObject(curIndex);
        if (q == null) { showError("Ошибка: вопрос не найден"); return; }

        if (!quizPanelBuilt) {
            clearRoot();
            tvUnlock = makeUnlockTimerLabel();
            tvAnswerTimer = makeText("", 20, UiStyle.SECONDARY, true);
            tvAnswerTimer.setGravity(android.view.Gravity.CENTER);
            tvQuestion = makeText("", 42, UiStyle.TEXT, true);
            tvQuestion.setGravity(android.view.Gravity.CENTER);
            tvQuestion.setMinHeight(UiStyle.dp(this,136));
            tvQuestion.setBackground(UiStyle.surface(this,UiStyle.PALE_BLUE,UiStyle.BORDER,24));
            tvQuestion.setPadding(UiStyle.dp(this,20),UiStyle.dp(this,24),UiStyle.dp(this,20),UiStyle.dp(this,24));
            tvReward = makeText("", 20, UiStyle.BLUE, true);
            tvReward.setGravity(android.view.Gravity.CENTER);

            answerInput = new EditText(MainActivity.this);
            answerInput.setHint("Введи ответ");
            answerInput.setTextColor(UiStyle.TEXT);
            UiStyle.input(answerInput);
            answerInput.setTextSize(28);
            answerInput.setGravity(android.view.Gravity.CENTER);
            answerInput.setInputType(InputType.TYPE_CLASS_NUMBER);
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
            answersPanel.setPadding(0,0,0,0);

            btnSubmitQuiz = makeButton("Ответить");
            btnSubmitQuiz.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { submitAnswerText(); }
            });

            answersPanel.addView(makeSpace(8));
            answersPanel.addView(answerInput);
            answersPanel.addView(makeSpace(12));
            answersPanel.addView(btnSubmitQuiz);

            btnNextAfterTimeout = makeButton("Решать дальше");
            btnNextAfterTimeout.setTextSize(20);
            btnNextAfterTimeout.setVisibility(View.GONE);
            btnNextAfterTimeout.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { goToNextAfterTimeout(); }
            });
            answersPanel.addView(btnNextAfterTimeout);

            btnBonusDone = makeButton("Готово");
            btnBonusDone.setTextSize(18);
            UiStyle.button(btnBonusDone,true);
            btnBonusDone.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    if (penaltyActive) {
                        toast("Дождитесь окончания штрафного времени");
                        return;
                    }
                    finishBonusQuiz();
                }
            });

            tvStatus = makeText(" ", 18, UiStyle.SECONDARY, false);
            tvNextHint = makeText("", 18, UiStyle.BLUE, true);
            tvNextHint.setGravity(android.view.Gravity.CENTER);
            tvNextHint.setVisibility(View.GONE);

            btnListenQuestion=makeButton("Послушать пример");UiStyle.button(btnListenQuestion,true);
            btnListenQuestion.setOnClickListener(v->{
                if(answering) playQuestionAudio();
            });
            btnListenHelp=makeButton("Как отвечать");UiStyle.button(btnListenHelp,true);
            btnListenHelp.setOnClickListener(v->{if(answering) playLearningAudio("instruction");});
            btnListenFeedback=makeButton("Послушать результат");UiStyle.button(btnListenFeedback,true);
            btnListenFeedback.setVisibility(View.GONE);
            btnListenFeedback.setOnClickListener(v->playLearningAudio(answerTimerExpired ? "expired" : "incorrect"));
            btnParentQuiz = makeParentButton();

            root.addView(tvUnlock);
            root.addView(makeSpace(8));
            root.addView(tvAnswerTimer);
            root.addView(makeSpace(4));
            root.addView(tvQuestion);
            root.addView(btnListenQuestion);
            root.addView(btnListenHelp);

            root.addView(makeSpace(6));
            root.addView(tvReward);
            root.addView(makeSpace(12));
            root.addView(answersPanel);
            root.addView(makeSpace(12));
            root.addView(tvStatus);
            root.addView(btnListenFeedback);
            root.addView(makeSpace(4));
            root.addView(tvNextHint);
            root.addView(makeSpace(24));
            root.addView(btnParentQuiz);
            quizPanelBuilt = true;
        } else {
            clearRoot();
            root.addView(tvUnlock);
            root.addView(makeSpace(8));
            root.addView(tvAnswerTimer);
            root.addView(makeSpace(4));
            root.addView(tvQuestion);
            root.addView(btnListenQuestion);
            root.addView(btnListenHelp);
            root.addView(makeSpace(6));
            root.addView(tvReward);
            root.addView(makeSpace(12));
            root.addView(answersPanel);
            root.addView(makeSpace(12));
            root.addView(tvStatus);
            root.addView(btnListenFeedback);
            root.addView(makeSpace(4));
            root.addView(tvNextHint);
            root.addView(makeSpace(24));
            root.addView(btnParentQuiz);
        }

        btnListenQuestion.setEnabled(true);btnListenHelp.setEnabled(true);
        btnListenFeedback.setVisibility(View.GONE);
        int minutes = questionRewardMinutes(q);

        try {
            btnNextAfterTimeout.setVisibility(View.GONE);
            btnSubmitQuiz.setVisibility(View.VISIBLE);
            answerInput.setVisibility(View.VISIBLE);
        } catch (Exception ignored) { }

        tvQuestion.setText(q.optString("text"));
        answerInput.setVisibility(View.VISIBLE);
        btnSubmitQuiz.setVisibility(View.VISIBLE);

        tvReward.setText("+ " + minutes + " мин за верный ответ");
        updateUnlockTimerUi();
        if (answerInput != null) answerInput.setText("");
        if (tvStatus != null) {
            tvStatus.setText("");
            tvStatus.setTextColor(UiStyle.SECONDARY);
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

        scrollPageContent();
        answering = true;
        startAnswerTimer();

        {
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

    private void playQuestionAudio() {
        JSONObject question=questions.optJSONObject(curIndex);
        if(question!=null) playLearningAudio("number_"+question.optInt("a"),"multiply","number_"+question.optInt("b"),"question");
    }
    private void playLearningAudio(String... names) {
        audio.stop();
        if(answering) audioStartedAt=android.os.SystemClock.elapsedRealtime();
        audio.play(()->{
            if(audioStartedAt>0) {
                audioPausedMs+=android.os.SystemClock.elapsedRealtime()-audioStartedAt;
                audioStartedAt=0;
            }
        },names);
    }

    private void startAnswerTimer() {
        stopAnswerTimer();
        answerTimerStartMs = android.os.SystemClock.elapsedRealtime();
        audioStartedAt=0;audioPausedMs=0;
        answerTimerExpired = false;

        final double t1 = QuestionStore.getTimeMark1(this);
        final double t2 = QuestionStore.getTimeMark2(this);

        answerTimerHandler = new Handler(Looper.getMainLooper());
        answerTimerTask = new Runnable() {
            @Override
            public void run() {
                double elapsedSec = getCurrentAnswerSeconds();

                if (tvAnswerTimer != null) {
                    String text = String.format(java.util.Locale.US, "⏱ %.1f с", elapsedSec);
                    if (elapsedSec > t2) {
                        tvAnswerTimer.setTextColor(UiStyle.ERROR);
                        text += "  (время вышло)";
                    } else if (elapsedSec > t1) {
                        tvAnswerTimer.setTextColor(UiStyle.WARNING);
                    } else {
                        tvAnswerTimer.setTextColor(UiStyle.SECONDARY);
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
        long now=android.os.SystemClock.elapsedRealtime();
        long paused=audioPausedMs+(audioStartedAt>0 ? now-audioStartedAt : 0);
        return Math.max(0.0,(now-answerTimerStartMs-paused)/1000.0);
    }

    private void onAnswerTimeExpired() {
        if (!answering) return;
        answering = false;
        expiredLocked = true;
        final int ticket=quizGeneration;
        btnListenQuestion.setEnabled(false);btnListenHelp.setEnabled(false);
        btnListenFeedback.setVisibility(View.VISIBLE);

        final double seconds = getCurrentAnswerSeconds();
        final JSONObject q = questions.optJSONObject(curIndex);
        final int qid = (q == null) ? -1 : q.optInt("question_id", -1);

        // Штрафная пауза — как при неверном ответе: «новый вес» секунд.
        int newWeight = 1;
        if (qid > 0) {
            newWeight = QuestionStore.computeWeightAfter(
                    this, qid, false, seconds, true);
        }
        final long fMsPause = Math.max(1000L, newWeight * 1000L);

        runOnUiThread(new Runnable() {
            public void run() {
                try {
                    if (answerInput != null) answerInput.setVisibility(View.GONE);
                    if (btnSubmitQuiz != null) btnSubmitQuiz.setVisibility(View.GONE);
                    if (btnNextAfterTimeout != null) {
                        btnNextAfterTimeout.setVisibility(View.GONE);
                    }
                    if (tvStatus != null) {
                        tvStatus.setTextColor(UiStyle.ERROR);
                        tvStatus.setText("⏰ Время вышло. Вес вопроса +1");
                    }
                } catch (Exception ignored) { }
            }
        });

        // Сначала запускаем штрафной таймер, как при неверном ответе...
        penaltyActive = true;
        setPenaltyButtonsLocked(true);
        startNextQuestionCountdown(fMsPause);

        new Thread(new Runnable() {
            public void run() {
                try {
                    answerOffline(q, "", seconds, true);
                } catch (Exception ignored) { }
                try { Thread.sleep(fMsPause); } catch (Exception e) { }
                if(ticket!=quizGeneration || isFinishing()) return;
                penaltyActive = false;
                setPenaltyButtonsLocked(false);
                runOnUiThread(new Runnable() {
                    public void run() {
                        stopNextQuestionCountdown();
                        // ...а уже после неё показываем кнопку «Решать дальше».
                        if (btnNextAfterTimeout != null) {
                            btnNextAfterTimeout.setVisibility(View.VISIBLE);
                        }
                    }
                });
            }
        }).start();
    }

    private void goToNextAfterTimeout() {
        expiredLocked = false;
        if (btnNextAfterTimeout != null) {
            btnNextAfterTimeout.setVisibility(View.GONE);
        }
        if (btnSubmitQuiz != null) btnSubmitQuiz.setVisibility(View.VISIBLE);
        if (answerInput != null) answerInput.setVisibility(View.VISIBLE);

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

    private void submitAnswerText() {
        if (!answering) return;
        audio.stop();
        final double seconds = getCurrentAnswerSeconds();
        if(seconds>QuestionStore.getTimeMark2(this)) {answerTimerExpired=true;onAnswerTimeExpired();return;}
        answering = false;
        final int ticket=quizGeneration;
        stopAnswerTimer();

        final String text = answerInput != null ? answerInput.getText().toString().trim() : "";
        final JSONObject q = questions.optJSONObject(curIndex);

        new Thread(new Runnable() {
            public void run() {
                JSONObject local = answerOffline(q, text, seconds, false);
                if (local == null) {
                    showError("Не удалось проверить ответ:\nвопрос не найден в локальной базе");
                    return;
                }
                handleAnswer(local,ticket);
            }
        }).start();
    }

    /**
     * Начисление минут — только локально, из веса вопроса ДО его изменения.
     * `answer_result.added_minutes` уже содержит это значение (см. answerOffline).
     */
    private void handleAnswer(final JSONObject res,final int ticket) {
        final boolean correct = res.optBoolean("is_correct", false);
        final boolean expired = res.optBoolean("expired", false);
        final String correctAnswer = res.optString("correct_answer", "");
        JSONObject next = res.optJSONObject("next_question");
        if (next == null) next = pickOfflineQuestion();

        runOnUiThread(()->{
            if(ticket!=quizGeneration || isFinishing()) return;
            btnListenQuestion.setEnabled(false);btnListenHelp.setEnabled(false);
            btnListenFeedback.setVisibility(correct ? View.GONE : View.VISIBLE);
        });
        final JSONObject ar = res.optJSONObject("answer_result");

        // Берём значение как есть, без Math.max — иначе любой ответ даёт +1.
        int earnedMinutes = 0;
        if (ar != null && ar.has("added_minutes")) {
            earnedMinutes = Math.max(0, ar.optInt("added_minutes", 0));
        }

        // Локальное продление доступа — единственное место, где таймер растёт.
        if (correct && !expired && earnedMinutes > 0) {
            long now = System.currentTimeMillis();
            long base = Math.max(LocalUnlock.get(this), now);
            long extended = base + earnedMinutes * 60L * 1000L;
            LocalUnlock.set(this, extended);
            AccessState.setUnlockUntil(this, extended);
            unlockUntil = extended;
            if(!parentMode) startUnlockTicker();
            runOnUiThread(new Runnable() {
                public void run() {
                if(ticket!=quizGeneration || isFinishing()) return; updateUnlockTimerUi(); }
            });
        }

        if(ticket!=quizGeneration || isFinishing()) return;
        long msPause = 1000;
        if (!correct && !expired) {
            int newWeight = 1;
            if (ar != null && ar.has("new_weight")) {
                newWeight = Math.max(1, ar.optInt("new_weight", 1));
            }
            msPause = newWeight * 1000L;
        }
        if (expired) msPause = 0;
        final long fMsPause = msPause;

        if (!expired) {
            final int fEarned = earnedMinutes;
            runOnUiThread(new Runnable() {
                public void run() {
                if(ticket!=quizGeneration || isFinishing()) return;
                    if (correct) {
                        tvStatus.setTextColor(UiStyle.SUCCESS);
                        tvStatus.setText("✅ Верно! +" + fEarned + " минут");
                        if (tvNextHint != null) tvNextHint.setVisibility(View.GONE);
                    } else {
                        tvStatus.setTextColor(UiStyle.ERROR);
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

        if(ticket!=quizGeneration || isFinishing()) return;
        if (!correct && !expired) {
            penaltyActive = false;
            setPenaltyButtonsLocked(false);
        }

        runOnUiThread(new Runnable() {
            public void run() {
                if(ticket!=quizGeneration || isFinishing()) return;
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
                public void run() {
                if(ticket!=quizGeneration || isFinishing()) return; stopNextQuestionCountdown(); }
            });
        }

        if (expired) return;

        final JSONObject fNext = next;
        runOnUiThread(new Runnable() {
            public void run() {
                if(ticket!=quizGeneration || isFinishing()) return;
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
        quizGeneration++;
        audio.stop();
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

    private int questionRewardMinutes(JSONObject q) { return QuestionStore.rewardMinutes(this,q); }
    private JSONObject pickOfflineQuestion() { return QuestionStore.pickNext(this); }
    private JSONObject answerOffline(JSONObject question,String text,double seconds,boolean expired) {
        try {
            return QuestionStore.recordAnswer(this,question.optInt("question_id"),text,seconds,expired);
        } catch (Exception e) {
            Log.e(LOG_TAG,"Local answer failed",e);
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
                    clearRoot();
                    tvUnlockedTitle = makeText("🎉 Доступ разрешён!", 30, UiStyle.SUCCESS, true);
                    tvUnlockedSub = makeText("Каждый верный ответ прибавляет минуты (зависит от веса вопроса).", 18, UiStyle.SECONDARY, false);
                    tvUnlock = makeText("--:--", 40, UiStyle.BLUE, true);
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
                    clearRoot();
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
                clearRoot();
                errorScreenShowing = true;
                lastErrorMsg = msg;

                if (!errorScreenBuilt) {
                    tvErrorText = makeText("", 20, UiStyle.ERROR, false);
                    btnErrorRetry = makeButton("Повторить");
                    btnErrorRetry.setOnClickListener(new View.OnClickListener() {
                        public void onClick(View v) {
                            startLocalFlow();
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

    private void clearRoot() {
        root.removeAllViews();
        View[] cached = {tvUnlock,tvLockedTitle,tvLockedSub,btnStartQuiz,btnParentLocked,
                tvUnlockedTitle,tvUnlockedSub,tvCountdownBig,btnSolve,btnClose,btnParentUnlocked,
                tvQuestion,tvReward,tvStatus,tvNextHint,tvAnswerTimer,answersPanel,btnParentQuiz,
                tvErrorText,btnErrorRetry,tvLoading,btnListenQuestion,btnListenHelp,btnListenFeedback};
        for (View child:cached) {
            if (child!=null && child.getParent() instanceof ViewGroup) {
                ((ViewGroup)child.getParent()).removeView(child);
            }
        }
    }

    private void scrollPageContent() {
        LinearLayout content=new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        while(root.getChildCount()>0) {
            View child=root.getChildAt(0);
            root.removeViewAt(0);
            content.addView(child);
        }
        ScrollView scroll=new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        scroll.addView(content);
        root.addView(scroll,new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,0,1f));
    }

    private TextView makeText(String text, int size, int color, boolean bold) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(size);
        tv.setTextColor(color);
        UiStyle.text(tv,bold);
        return tv;
    }

    private Button makeButton(String text) {
        Button b = new Button(this);
        b.setText(text);
        UiStyle.button(b,false);
        return b;
    }

    private View makeSpace(int px) {
        android.widget.Space v = new android.widget.Space(this);
        v.setLayoutParams(new ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, UiStyle.dp(this,px)));
        return v;
    }

    private void showChangePasswordDialog() {
        final EditText current = new EditText(this);
        current.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        current.setHint("Текущий пароль");
        UiStyle.input(current);

        final EditText fresh = new EditText(this);
        fresh.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        fresh.setHint("Новый пароль (мин. 4 символа)");
        UiStyle.input(fresh);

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

    private void startNextQuestionCountdown(final long totalMs) {
        if (totalMs <= 0) return;
        final long startMs = android.os.SystemClock.elapsedRealtime();

        runOnUiThread(new Runnable() {
            public void run() {
                if (tvNextHint == null) return;
                long s = Math.max(1, (totalMs + 999) / 1000);
                tvNextHint.setText("⏱ Следующий вопрос через " + s + " с");
                tvNextHint.setTextColor(UiStyle.BLUE);
                tvNextHint.setVisibility(View.VISIBLE);
            }
        });

        countdownHandler = new Handler(Looper.getMainLooper());
        countdownTask = new Runnable() {
            @Override
            public void run() {
                long elapsed = android.os.SystemClock.elapsedRealtime() - startMs;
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

                }
                if (btnParentQuiz != null) {
                    btnParentQuiz.setEnabled(!locked);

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
                tvUnlock.setTextColor(UiStyle.BLUE);
            } else {
                tvUnlock.setText("🔒 Телефон заблокирован");
                tvUnlock.setTextColor(UiStyle.ERROR);
            }
        }

        if (left <= 0 && onUnlockedScreen) {
            onUnlockedScreen = false;
            showLocked();
        }
    }

    private TextView makeUnlockTimerLabel() {
        TextView t = makeText("", 18, UiStyle.SECONDARY, true);
        t.setTextSize(18);
        return t;
    }

    private void maybeShowBlockerOnResume() {
        if (pendingQuizStart || parentMode || learningSession!=null) return;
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
        if (!localReady || !QuestionStore.hasQuestions(this)) return;
        JSONObject q = QuestionStore.pickNext(this);
        if (q == null) return;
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
        closeLearning();
        quizGeneration++;
        if(parentDashboard!=null) parentDashboard.close();
        if(audio!=null) audio.stop();
        if(learningSession!=null) learningSession.pause();
        isActivityVisible = false;
        stopUnlockTicker();
        stopNextQuestionCountdown();
        stopAnswerTimer();
        if (blocker != null) hideBlockerPanel();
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
        if(audio!=null) audio.stop();
        if(learningSession!=null) learningSession.pause();
        isActivityVisible = false;
        stopUnlockTicker();
        stopNextQuestionCountdown();
        if (blocker != null) hideBlockerPanel();
    }

    @Override
    protected void onResume() {
        super.onResume();
        isActivityVisible = true;
        if (localReady && ParentGuard.hasPassword(this)) MonitorService.start(this);
        if (permissionsScreenShowing) showPermissionsScreen();
        if(parentMode && android.os.SystemClock.elapsedRealtime()-parentAuthenticatedAt>300000L) {
            permissionsFromParent=false;startLocalFlow();return;
        }
        if (localReady && !parentMode && learningSession==null) startUnlockTicker();
        if (!pendingQuizStart) {
            maybeShowBlockerOnResume();
        }
    }
}