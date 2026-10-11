package com.example.pocom5;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.InputType;
import android.view.View;
import android.view.ViewGroup;
import android.view.KeyEvent;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import java.util.ArrayList;
import java.util.UUID;
import org.json.JSONArray;
import org.json.JSONObject;

public class MainActivity extends Activity {

    private static final int COLOR_BG = Color.rgb(24, 26, 36);
    private static final int COLOR_CARD = Color.rgb(46, 50, 66);
    private static final int COLOR_ACCENT = Color.rgb(255, 159, 67);
    private static final int COLOR_GREEN = Color.rgb(76, 200, 120);
    private static final int COLOR_RED = Color.rgb(230, 80, 80);
    private static final int COLOR_TEXT = Color.rgb(240, 240, 240);
    private static final int COLOR_SUB = Color.rgb(170, 175, 190);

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
    private TextView tvQuestion;
    private TextView tvReward;
    private TextView tvStatus;
    private TextView tvNextHint;
    private LinearLayout answersPanel;

    private EditText answerInput;

    private boolean quizPanelBuilt = false;
    private Button btnSubmitQuiz;
    private Button btnBonusDone;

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

    private boolean errorScreenBuilt = false;
    private TextView tvErrorText;
    private Button btnErrorRetry;
    private String lastErrorMsg = "";
    private boolean errorScreenShowing = false;

    private TextView tvLoading;

    private boolean permissionsScreenShowing = false;

    private boolean bonusQuiz = false;

    private static final String PREFS_OFFLINE = "offline_cache";

    // ------------------------------------------------------------------
    // Стартовый экран разрешений
    // ------------------------------------------------------------------

    private boolean haveAllPermissions() {
        return BlockerOverlay.canDrawOverlays(this)
                && hasNotificationPermission()
                && isIgnoringBatteryOptimizations();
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

    private void showPermissionsScreen() {
        permissionsScreenShowing = true;
        root.removeAllViews();

        TextView title = makeText("Настройка защиты", 28, COLOR_ACCENT, true);
        TextView sub = makeText(
                "Чтобы блокировка срабатывала вовремя — даже когда приложение "
              + "свёрнуто или экран выключен — выдайте разрешения:",
                16, COLOR_SUB, false);

        root.addView(title);
        root.addView(makeSpace(8));
        root.addView(sub);
        root.addView(makeSpace(16));

        addPermissionRow("Поверх других приложений",
                BlockerOverlay.canDrawOverlays(this),
                new Runnable() { public void run() { ensureOverlayPermission(); } });

        addPermissionRow("Уведомления",
                hasNotificationPermission(),
                new Runnable() { public void run() { requestNotificationPermission(); } });

        addPermissionRow("Игнорировать оптимизацию батареи",
                isIgnoringBatteryOptimizations(),
                new Runnable() { public void run() { requestIgnoreBatteryOptimizations(); } });

        root.addView(makeSpace(24));

        Button ok = makeButton("Продолжить");
        ok.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if (!haveAllPermissions()) {
                    toast("Часть разрешений не выдана — блокировка может работать с задержкой");
                }
                startServerFlow();
            }
        });
        root.addView(ok);
    }

    private void addPermissionRow(String label, boolean granted, final Runnable onRequest) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(8, 12, 8, 12);

        TextView t = makeText((granted ? "✅ " : "⚠️ ") + label,
                18, granted ? COLOR_GREEN : COLOR_ACCENT, true);
        row.addView(t);

        if (!granted) {
            Button b = new Button(this);
            b.setText("Выдать");
            b.setTextSize(16);
            b.setTextColor(Color.WHITE);
            b.setBackgroundColor(COLOR_ACCENT);
            b.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { onRequest.run(); }
            });
            row.addView(b);
        }
        root.addView(row);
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

    private void startServerFlow() {
        permissionsScreenShowing = false;
        new Thread(new Runnable() {
            public void run() {
                initFromServer();
            }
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
                        if (ParentGuard.checkPassword(MainActivity.this, p)) {
                            action.run();
                        } else {
                            toast("Неверный пароль");
                        }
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
        TextView st = makeText(status.toString(), 16, COLOR_SUB, false);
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

    /**
     * Стартовый флоу.
     *
     * Новая политика (локальный-first):
     *   1. Если fingerprint уже известен — сразу показываем UI из локального
     *      состояния (кэш AccessState/LocalUnlock), ничего не ждём.
     *      Синхронизацию с сервером запускаем в ФОНЕ (launchBackgroundSync).
     *   2. Если fingerprint пуст (первый запуск) — единственный блокирующий
     *      сценарий: нужна регистрация. Она всё равно выполняется в фоновом
     *      потоке (startServerFlow), а UI показывает лоадер.
     *
     * ВАЖНО: все сетевые запросы уходят в отдельные потоки и никогда —
     * в UI-поток. Показ вопросов и проверка ответов сети не требуют.
     */
    private void initFromServer() {
        boolean hasFingerprint = fingerprint != null && fingerprint.length() > 0;
        boolean hasCache = QuestionStore.hasQuestions(this);

        if (hasFingerprint) {
            // 1) Готовы к работе офлайн — показываем экран из локального
            //    состояния немедленно. Не блокируемся на сети.
            applyLocalStateAndShow();

            // 2) В фоне — мягкая синхронизация: отправить накопленную
            //    очередь ответов, подтянуть свежие веса/вопросы и state.
            if (Server.isNetworkAvailable(this)) {
                launchBackgroundSync("startup");
            }
            return;
        }

        // Первый запуск: fingerprint ещё нет — без сервера не обойтись.
        if (!Server.isNetworkAvailable(this)) {
            showError("Первый запуск требует подключения к интернету.\n"
                    + "Подключитесь и нажмите «Повторить».");
            return;
        }

        showLoading("Регистрация устройства…");
        new Thread(new Runnable() {
            public void run() {
                try {
                    JSONObject body = new JSONObject();
                    body.put("android_id", androidId);
                    JSONObject reg = Server.post("/api/register", body);
                    fingerprint = reg.optString("fingerprint");
                    QuestionStore.setFingerprint(MainActivity.this, fingerprint);

                    runOnUiThread(new Runnable() {
                        public void run() {
                            applyLocalStateAndShow();
                            // Сразу подтянем кэш вопросов и веса.
                            launchBackgroundSync("first-launch");
                        }
                    });
                } catch (final Exception e) {
                    runOnUiThread(new Runnable() {
                        public void run() {
                            showError("Нет связи с сервером\n"
                                    + Server.BASE_URL + "\n\n" + e.getMessage());
                        }
                    });
                }
            }
        }).start();
    }

    /**
     * Показывает стартовый экран из локального состояния.
     * Никаких сетевых запросов не делает — только читает SharedPreferences.
     * Безопасно вызывать из любого потока (внутри всё через runOnUiThread).
     */
    private void applyLocalStateAndShow() {
        long local = LocalUnlock.get(this);
        if (local > unlockUntil) unlockUntil = local;
        if (unlockUntil > 0) {
            AccessState.setUnlockUntil(this, unlockUntil);
        }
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

    // ==================================================================
    // Синхронизация с сервером (единая точка входа)
    // ==================================================================

    /**
     * Запускает фоновый поток синхронизации с сервером и показывает Toast.
     *
     * Что делает поток (всё в сети и всё вне UI):
     *   1. Отправляет накопленную очередь ответов (syncPending, force=true).
     *   2. Обновляет кэш вопросов и весов (refreshQuestionCacheNow).
     *   3. Подтягивает актуальный unlocked_until (GET /api/state).
     *
     * Когда вызывается:
     *   - при старте приложения, если fingerprint уже известен;
     *   - сразу после первичной регистрации;
     *   - после каждого верного ответа (см. handleAnswer);
     *   - из MonitorService при появлении сети (там свой поток).
     *
     * Если сети нет — просто тихо выходим. Toast при этом не показываем,
     * т.к. синхронизации фактически не будет.
     */
    private void launchBackgroundSync(final String reason) {
        if (fingerprint == null || fingerprint.length() == 0) return;
        if (!Server.isNetworkAvailable(this)) return;

        // Toast обязан быть на UI-потоке.
        runOnUiThread(new Runnable() {
            public void run() {
                Toast.makeText(MainActivity.this,
                        "Синхронизация с сервером…", Toast.LENGTH_SHORT).show();
            }
        });

        new Thread(new Runnable() {
            public void run() {
                // 1. Отправить накопленные ответы. force=true — игнорируем
                //    60-секундный throttle: раз пользователь ответил верно,
                //    сервер должен узнать об этом сразу.
                try {
                    QuestionStore.syncPending(MainActivity.this, fingerprint, true);
                } catch (Exception ignored) { }

                // 2. Подтянуть свежие веса/вопросы (без throttle).
                try {
                    QuestionStore.refreshQuestionCacheNow(MainActivity.this, fingerprint);
                } catch (Exception ignored) { }

                // 3. Узнать актуальный unlocked_until (вдруг родитель продлил).
                try {
                    JSONObject st = Server.get("/api/state?fingerprint=" + fingerprint);
                    long until = QuestionStore.toMillis(st.optString("unlocked_until", ""));
                    if (until > unlockUntil) {
                        unlockUntil = until;
                        AccessState.setUnlockUntil(MainActivity.this, until);
                        runOnUiThread(new Runnable() {
                            public void run() { updateUnlockTimerUi(); }
                        });
                    }
                } catch (Exception ignored) { }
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
                    updateUnlockTimerUi();
                    root.addView(tvUnlock);
                    root.addView(makeSpace(8));

                    tvLockedTitle = makeText("Телефон заблокирован", 30, COLOR_TEXT, true);
                    tvLockedSub = makeText("Чтобы получить доступ,\nреши примеры без ошибок!", 20, COLOR_SUB, false);
                    btnStartQuiz = makeButton("Начать занятия");
                    btnStartQuiz.setOnClickListener(new View.OnClickListener() {
                        public void onClick(View v) {
                            if (onUnlockedScreen) startQuestions(true);
                            else startQuestions(false);
                        }
                    });

                    root.addView(tvLockedTitle);
                    root.addView(makeSpace(24));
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
                    root.addView(makeSpace(8));
                    root.addView(tvLockedTitle);
                    root.addView(makeSpace(24));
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

    /**
     * Запуск квиза. Работает ТОЛЬКО с локальным кэшем:
     *   - вопрос берём из QuestionStore (pickNext), ни к чему не обращаемся;
     *   - если кэш пуст, но есть сеть и fingerprint — делаем РОВНО одну
     *     попытку подтянуть кэш в фоне и повторить выбор вопроса;
     *   - иначе показываем понятную ошибку.
     */
    private void startQuestions(final boolean bonus) {
        startQuestions(bonus, false);
    }

    private void startQuestions(final boolean bonus, final boolean retried) {
        JSONObject offline = pickOfflineQuestion();
        if (offline != null) {
            JSONObject wrapped = new JSONObject();
            try { wrapped.put("question", offline); } catch (Exception e) { }
            beginQuiz(wrapped, bonus);
            return;
        }

        // Кэш пуст. Одна попытка подтянуть его с сервера — в фоне.
        if (!retried
                && fingerprint != null && fingerprint.length() > 0
                && Server.isNetworkAvailable(this)) {
            showLoading("Загружаем вопросы…");
            new Thread(new Runnable() {
                public void run() {
                    try {
                        QuestionStore.refreshQuestionCacheNow(MainActivity.this, fingerprint);
                    } catch (Exception ignored) { }
                    runOnUiThread(new Runnable() {
                        public void run() { startQuestions(bonus, true); }
                    });
                }
            }).start();
            return;
        }

        if (bonus) applyAccessScreen();
        else showError("Нет вопросов для тренировки:\n"
                + "кэш пуст, а сервер недоступен");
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

    private void renderQuestion() {
        permissionsScreenShowing = false;
        errorScreenShowing = false;
        stopNextQuestionCountdown();

        JSONObject q = questions.optJSONObject(curIndex);
        if (q == null) { showError("Ошибка: вопрос не найден"); return; }

        if (!quizPanelBuilt) {
            root.removeAllViews();
            tvUnlock = makeUnlockTimerLabel();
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

            btnBonusDone = makeButton("Готово");
            btnBonusDone.setTextSize(18);
            btnBonusDone.setBackgroundColor(COLOR_BG);
            btnBonusDone.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { finishBonusQuiz(); }
            });

            tvStatus = makeText(" ", 18, COLOR_SUB, false);

            tvNextHint = makeText("", 18, COLOR_ACCENT, true);
            tvNextHint.setGravity(android.view.Gravity.CENTER);
            tvNextHint.setVisibility(View.GONE);

            root.addView(tvUnlock);
            root.addView(makeSpace(8));
            root.addView(tvQuestion);
            root.addView(makeSpace(6));
            root.addView(tvReward);
            root.addView(makeSpace(12));
            root.addView(answersPanel);
            root.addView(makeSpace(12));
            root.addView(tvStatus);
            root.addView(makeSpace(4));
            root.addView(tvNextHint);
            quizPanelBuilt = true;
        } else {
            root.removeAllViews();
            root.addView(tvUnlock);
            root.addView(makeSpace(8));
            root.addView(tvQuestion);
            root.addView(makeSpace(6));
            root.addView(tvReward);
            root.addView(makeSpace(12));
            root.addView(answersPanel);
            root.addView(makeSpace(12));
            root.addView(tvStatus);
            root.addView(makeSpace(4));
            root.addView(tvNextHint);
        }

        int minutes = questionRewardMinutes(q);
        tvQuestion.setText(q.optString("text"));
        tvReward.setText("+ " + minutes + " мин за верный ответ");
        updateUnlockTimerUi();
        if (answerInput != null) answerInput.setText("");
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

    // ------------------------------------------------------------------
    // Обратный отсчёт до следующего вопроса (после неверного ответа)
    // ------------------------------------------------------------------

    private void startNextQuestionCountdown(final long totalMs) {
        final long startMs = System.currentTimeMillis();

        runOnUiThread(new Runnable() {
            public void run() {
                if (tvNextHint == null) return;
                long left = totalMs;
                long s = Math.max(1, (left + 999) / 1000);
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
            try { countdownHandler.removeCallbacksAndMessages(null); } catch (Exception e) { }
        }
        countdownTask = null;
        if (tvNextHint != null) {
            tvNextHint.setText("");
            tvNextHint.setVisibility(View.GONE);
        }
    }

    // ------------------------------------------------------------------
    // Таймер доступа к телефону
    // ------------------------------------------------------------------

    private void startUnlockTicker() {
        if (unlockTickerHandler != null && unlockTickerTask != null) return;
        if (unlockTickerHandler == null) unlockTickerHandler = new Handler(Looper.getMainLooper());
        unlockTickerTask = new Runnable() {
            @Override
            public void run() {
                updateUnlockTimerUi();
                if (unlockTickerHandler != null) {
                    try { unlockTickerHandler.postDelayed(unlockTickerTask, 1000); } catch (Exception e) { }
                }
            }
        };
        try { unlockTickerHandler.post(unlockTickerTask); } catch (Exception e) { }
    }

    private void stopUnlockTicker() {
        if (unlockTickerHandler != null) {
            try { unlockTickerHandler.removeCallbacksAndMessages(null); } catch (Exception e) { }
        }
        unlockTickerTask = null;
    }

    private void updateUnlockTimerUi() {
        long left = unlockUntil - System.currentTimeMillis();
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

    /**
     * Отправка ответа. Работает ТОЛЬКО локально: проверяем через answerOffline,
     * продлеваем доступ, кладём ответ в очередь синхронизации. Никаких
     * сетевых вызовов здесь нет.
     */
    private void submitAnswerText() {
        if (!answering || fingerprint.length() == 0) return;
        answering = false;

        final String text = answerInput != null ? answerInput.getText().toString().trim() : "";
        final JSONObject q = questions.optJSONObject(curIndex);

        new Thread(new Runnable() {
            public void run() {
                JSONObject local = answerOffline(q, text, 0);
                if (local == null) {
                    showError("Не удалось проверить ответ:\nвопрос не найден в кэше");
                    return;
                }
                handleAnswer(local);
            }
        }).start();
    }

    /**
     * Показ результата ответа и переход к следующему вопросу.
     *
     * Единственное место, где запускается синхронизация по действию
     * пользователя: после КАЖДОГО ВЕРНОГО ответа (в нём всегда начисляется
     * минимум 1 минута к таймеру). Синхронизация идёт в отдельном потоке
     * (launchBackgroundSync) и показывает Toast.
     */
    private void handleAnswer(final JSONObject res) {
        final boolean correct = res.optBoolean("is_correct", false);
        final String correctAnswer = res.optString("correct_answer", "");
        JSONObject next = res.optJSONObject("next_question");
        if (next == null) next = pickOfflineQuestion();

        final JSONObject ar = res.optJSONObject("answer_result");
        long newUntil = 0;
        if (ar != null) newUntil = QuestionStore.toMillis(ar.optString("unlocked_until", ""));
        if (newUntil <= 0 && correct && LocalUnlock.get(MainActivity.this) > 0) newUntil = LocalUnlock.get(MainActivity.this);
        int earnedMinutes0 = 5;
        JSONObject answeredQ = questions != null ? questions.optJSONObject(curIndex) : null;
        if (ar != null && ar.has("added_minutes")) {
            earnedMinutes0 = Math.max(1, ar.optInt("added_minutes", 1));
        } else if (answeredQ != null) {
            earnedMinutes0 = questionRewardMinutes(answeredQ);
        }
        final int earnedMinutes = earnedMinutes0;
        if (newUntil <= 0 && correct) newUntil = System.currentTimeMillis() + earnedMinutes * 60 * 1000L;
        if (newUntil > 0) {
            unlockUntil = newUntil;
            AccessState.setUnlockUntil(this, newUntil);
            if (LocalUnlock.get(MainActivity.this) > 0) LocalUnlock.set(MainActivity.this, 0);
            startUnlockTicker();
            runOnUiThread(new Runnable() {
                public void run() { updateUnlockTimerUi(); }
            });
        }

        // ================================================================
        // СИНХРОНИЗАЦИЯ: пользователь ответил верно → начислена минимум
        // 1 минута → запускаем отдельный поток синхронизации с сервером.
        // Toast показывается внутри launchBackgroundSync().
        // ================================================================
        if (correct) {
            launchBackgroundSync("correct-answer");
        }

        // Пауза до следующего вопроса:
        //   верный  → фиксированные 1 с;
        //   неверный → минуты доступа / 10, но не меньше 5 с.
        long msPause = 1000;
        if (!correct) {
            long timerMinutes = Math.max(0, (unlockUntil - System.currentTimeMillis()) / 60000);
            msPause = Math.max(5000, timerMinutes / 10 * 1000L);
        }
        final long fMsPause = msPause;

        // 1. Показываем результат ответа.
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

        // 2. При неверном ответе — обратный отсчёт.
        if (!correct) {
            startNextQuestionCountdown(fMsPause);
        }

        // 3. Ждём в фоне.
        try { Thread.sleep(fMsPause); } catch (Exception e) { }

        // 4. Гарантированно прячем отсчёт перед переходом.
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

        // 5. Переходим к следующему вопросу.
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
                        applyAccessScreen();
                    } else {
                        // Больше нечего показать — можно ещё раз синхронизироваться.
                        launchBackgroundSync("no-more-questions");
                        applyAccessScreen();
                    }
                }
            }
        });
    }

    private void finishBonusQuiz() {
        bonusQuiz = false;
        answering = false;
        stopNextQuestionCountdown();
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

    private android.content.SharedPreferences offlinePrefs() {
        return getSharedPreferences(PREFS_OFFLINE, Context.MODE_PRIVATE);
    }

    private JSONArray loadQuestionCache() { return QuestionStore.loadCache(this); }

    private int questionRewardMinutes(JSONObject q) { return QuestionStore.rewardMinutes(q); }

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

    private JSONObject answerOffline(JSONObject question, String text, int seconds) {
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
            boolean correct = normalizeMathAnswer(text).equals(normalizeMathAnswer(correctAnswer));

            JSONObject ans = new JSONObject();
            String token = question.optString("answer_token", "");
            if (token.length() == 0) token = UUID.randomUUID().toString();
            ans.put("answer_token", token);
            ans.put("answer_text", text);
            ans.put("seconds", seconds);
            ans.put("question_id", qid);
            enqueuePendingAnswer(ans);

            int minutes = questionRewardMinutes(found);
            if (correct) {
                long now = System.currentTimeMillis();
                long base = Math.max(unlockUntil, Math.max(LocalUnlock.get(MainActivity.this), now));
                long extended = base + minutes * 60L * 1000L;
                LocalUnlock.set(MainActivity.this, extended);
                if (extended > AccessState.getUnlockUntil(MainActivity.this)) {
                    AccessState.setUnlockUntil(MainActivity.this, extended);
                }
                if (extended > unlockUntil) {
                    unlockUntil = extended;
                    startUnlockTicker();
                }
            }

            JSONObject result = new JSONObject();
            result.put("question_id", qid);
            result.put("is_correct", correct);
            result.put("correct_answer", correctAnswer);
            JSONObject ar = new JSONObject();
            ar.put("added_minutes", correct ? minutes : 0);
            result.put("answer_result", ar);
            result.put("next_question", pickOfflineQuestion());
            return result;
        } catch (Exception e) {
            return null;
        }
    }

    private void enqueuePendingAnswer(JSONObject ans) { QuestionStore.enqueuePendingAnswer(this, ans); }

    private long ISO8601ToMillis(String iso) { return QuestionStore.toMillis(iso); }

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

                    root.addView(tvUnlockedTitle);
                    root.addView(makeSpace(16));
                    root.addView(tvUnlockedSub);
                    root.addView(makeSpace(24));
                    root.addView(tvUnlock);
                    root.addView(makeSpace(24));
                    root.addView(btnSolve);
                    root.addView(makeSpace(12));
                    root.addView(btnClose);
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

    private LinearLayout vbox() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setPadding(16, 16, 16, 16);
        return l;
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

    @Override
    protected void onDestroy() {
        super.onDestroy();
        isActivityVisible = false;
        stopUnlockTicker();
        stopNextQuestionCountdown();
        if (blocker != null) hideBlockerPanel();
        unlockTickerHandler = null;
        unlockTickerTask = null;
        countdownHandler = null;
        countdownTask = null;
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
        if (blocker != null) hideBlockerPanel();
    }

    @Override
    protected void onResume() {
        super.onResume();
        isActivityVisible = true;
        MonitorService.start(this);
        if (permissionsScreenShowing) showPermissionsScreen();
        if (fingerprint.length() > 0) startUnlockTicker();
        if (!pendingQuizStart) {
            maybeShowBlockerOnResume();
        }
    }
}