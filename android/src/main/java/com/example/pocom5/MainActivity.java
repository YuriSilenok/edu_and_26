package com.example.pocom5;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.text.InputType;
import android.view.View;
import android.view.ViewGroup;
import android.view.KeyEvent;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.util.Timer;
import java.util.TimerTask;
import java.util.ArrayList;
import java.util.UUID;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Тренажёр по математике для ученика 4 класса.
 *
 * Телефон заблокирован, пока ученик решает примеры.
 * За каждый верный ответ доступ к телефону продлевается на число минут,
 * равное весу вопроса (вес: целое число, по умолчанию 5).
 * Когда доступ уже есть, можно решать примеры заранее («Решать задачи»),
 * чтобы накопить время на будущее.
 * Сервер: FastAPI (server/). Адрес сервера настраивается в Server.BASE_URL.
 */
public class MainActivity extends Activity {

    private static final int COLOR_BG = Color.rgb(24, 26, 36);       // тёмный фон
    private static final int COLOR_CARD = Color.rgb(46, 50, 66);     // карточка
    private static final int COLOR_ACCENT = Color.rgb(255, 159, 67); // оранжевый
    private static final int COLOR_GREEN = Color.rgb(76, 200, 120);
    private static final int COLOR_RED = Color.rgb(230, 80, 80);
    private static final int COLOR_TEXT = Color.rgb(240, 240, 240);
    private static final int COLOR_SUB = Color.rgb(170, 175, 190);

    // Флаг видимости Activity. MonitorService читает его, чтобы не показывать
    // свой оверлей, когда MainActivity открыта и сама показывает панель.
    // В фоне / после finish() / убийства процесса флаг = false — оверлей
    // берёт на себя сервис.
    public static volatile boolean isActivityVisible = false;

    private String androidId;
    private String fingerprint = "";
    private LinearLayout root;

    // Вопросы
    private JSONArray questions;
    private int curIndex = 0;
    private boolean answering = false;
    private TextView tvQuestion;
    private TextView tvReward;       // «+N минут за верный ответ» под вопросом
    private TextView tvStatus;
    private LinearLayout answersPanel;

    // Ответ вводится учеником вручную (без готовых вариантов)
    private EditText answerInput;

    // Таймер доступа к телефону — виден всегда, в том числе во время тестирования
    private long unlockUntil = 0;          // момент разблокировки (мс), 0 = заблокирован
    private TextView tvUnlock;             // строка «Заблокируется через m:ss» на экранах
    private Timer unlockTicker;            // обновление таймера доступа 1 раз/сек
    private boolean onUnlockedScreen = false;  // сейчас показан экран «Доступ разрешён»

    // Треб.: проверка «время закончилось» выполняется в MonitorService
    // (foreground service), а не здесь — таймер в Activity умирал бы вместе с ней.

    // Полноэкранная «мешающая» панель-блокировщик (поверх всех окон)
    private BlockerOverlay blocker;
    private boolean blockerActive = false; // панель сейчас показана

    // Добровольная тренировка, когда доступ уже есть: решаем примеры
    // заранее, чтобы накопить минуты на будущее (кнопка «Решать задачи»).
    // Сколько минут даёт верный ответ — зависит от веса вопроса.
    private boolean bonusQuiz = false;

    // Офлайн-режим (треб. 5): кэш вопросов + очередь ответов
    private static final String PREFS_OFFLINE = "offline_cache";
    private static final String KEY_QS_CACHE = "questions_cache";      // JSON-массив вопросов (с correct_answer)
    private static final String KEY_LAST_SYNC = "last_sync_ms";        // когда обновляли кэш
    private static final String KEY_PENDING = "pending_answers";       // JSON-массив неотправленных ответов
    private static final int SYNC_NEEDED_MIN = 10; // синхронизируем ответы реже, чтобы не грузить сервер
    private long lastSyncMs = 0;

    @Override
    protected void onCreate(android.os.Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        androidId = Storage.getAndroidId(this);

        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(COLOR_BG);
        root.setPadding(24, 24, 24, 24);
        setContentView(root);

        // Оверлей-блокировщик: показывается, когда время доступа истекло.
        // Колбэки обрабатываем на UI-потоке MainActivity.
        blocker = new BlockerOverlay(this, new BlockerOverlay.Callbacks() {
            public void onBlockerOpenApp() {
                // Панель уже скрыта в BlockerOverlay (hide() вызывается первым
                // действием в onClick). Здесь — только вывести Activity на
                // передний план. Флаги FR-OVR-02.3.7: NEW_TASK обязателен для
                // старта Activity из оверлея/сервиса, SINGLE_TOP + CLEAR_TOP —
                // чтобы не плодить лишние экземпляры.
                try {
                    Intent i = new Intent(MainActivity.this, MainActivity.class);
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                            | Intent.FLAG_ACTIVITY_SINGLE_TOP
                            | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                    startActivity(i);
                } catch (Exception e) {
                    // Игнорируем: тренажёр может быть недоступен (например,
                    // приложение закрывается) — панель просто останется.
                }
            }
            public void onBlockerParentMode() {
                if (ParentGuard.hasPassword(MainActivity.this)) {
                    askPassword("Введите пароль родителя", new Runnable() {
                        public void run() { showParentalPanel(); }
                    });
                } else {
                    showParentSetup();
                }
            }
        });

        // Родительский контроль:
        //  - при первом запуске просим задать пароль и активировать защиту;
        //  - при повторных запусках ребёнок пользуется тренажёром.
        if (!ParentGuard.hasPassword(this)) {
            showParentSetup();
        } else {
            startServerFlow();
        }

        // Право «поверх других приложений» нужно для оверлея-блокировщика.
        ensureOverlayPermission();
    }

    /** Основной рабочий сценарий: регистрация + проверка доступа. */
    private void startServerFlow() {
        // Асинхронная инициализация: авторегистрация + проверка доступа
        new Thread(new Runnable() {
            public void run() {
                initFromServer();
            }
        }).start();
    }

    // ------------------------------------------------------------------
    // Родительский контроль (пароль, Device Admin, Device Owner)
    // ------------------------------------------------------------------

    /** Экран первого запуска: задать пароль. */
    private void showParentSetup() {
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
        // Тёмный фон root — делаем текст и подсказку белыми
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
                // Активируем администратора устройства (системный диалог).
                ParentGuard.requestAdmin(MainActivity.this);
                toast("Защита установлена. Пароль не забудьте!");
                startServerFlow();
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

    /** Кнопка доступа в родительский режим (появляется на главных экранах). */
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

    /** Спрашивает пароль и при верном пароле выполняет action. */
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

    /** Панель родителя: статус защиты и действия. */
    private void showParentalPanel() {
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

        // Изменить пароль
        Button change = makeButton("Изменить пароль");
        change.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                showChangePasswordDialog();
            }
        });
        root.addView(change);
        root.addView(makeSpace(16));

        // Заблокировать экран
        Button lock = makeButton("Заблокировать экран сейчас");
        lock.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                ParentGuard.lockScreen(MainActivity.this);
            }
        });
        root.addView(lock);
        root.addView(makeSpace(16));

        // Снять защиту
        Button disable = makeButton("Снять защиту (разрешить удаление)");
        disable.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                confirmDialog(
                        "Снять защиту?",
                        "Пароль будет сброшен, а администратор устройства отключён. "
                                + "После этого приложение можно будет удалить обычным способом. Продолжить?",
                        new Runnable() {
                            public void run() {
                                // Останавливаем фоновый монитор и сбрасываем состояние
                                // доступа: защита снимается, блокировать больше нечего.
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
            public void onClick(View v) {
                startServerFlow();
            }
        });
        root.addView(back);
    }
    /** Регистрация устройства и проверка доступа. */
    private void initFromServer() {
        try {
            JSONObject body = new JSONObject();
            body.put("android_id", androidId);
            JSONObject reg = Server.post("/api/register", body);
            fingerprint = reg.optString("fingerprint");
            refreshState();
        } catch (Exception e) {
            showError("Нет связи с сервером\n" + Server.BASE_URL + "\n\n" + e.getMessage());
        }
    }

    private void refreshState() {
        try {
            // Синхронизируем накопленные офлайн-ответы и обновляем кэш вопросов
            syncPendingAnswers();
            refreshQuestionCache();

            JSONObject st = Server.get("/api/state?fingerprint=" + fingerprint);
            long until = ISO8601ToMillis(st.optString("unlocked_until", ""));
            // НЕ затираем локальное продление времени: если сервер вернул 0
            // или значение меньше текущего (например, офлайн-ответ ещё не
            // синхронизирован), оставляем то, что уже есть.
            if (until > unlockUntil) {
                unlockUntil = until;
                // Дублируем в AccessState — сервис читает состояние оттуда.
                AccessState.setUnlockUntil(this, unlockUntil);
            }
            applyAccessScreen();
            // Сервис-монитор работает в фоне независимо от Activity.
            MonitorService.start(this);
        } catch (Exception e) {
            // Сервер мог быть недоступен только что (напр., ответ ушёл,
            // но следующий запрос не прошёл). Если локальное время доступа
            // уже известно и ещё не истекло — показываем разблокировку,
            // а не экран ошибки.
            if (unlockUntil > System.currentTimeMillis()) {
                applyAccessScreen();
            } else {
                showError("Ошибка: " + e.getMessage());
            }
        }
    }

    /** Единая точка показа экрана «Доступ разрешён»/«Заблокирован» после обновления времени. */
    private void applyAccessScreen() {
        startUnlockTicker();
        if (unlockUntil > System.currentTimeMillis()) {
            showUnlocked(unlockUntil);
        } else {
            showLocked();
        }
    }

    /** Экран блокировки: нужно отвечать на вопросы. */
    private void showLocked() {
        runOnUiThread(new Runnable() {
            public void run() {
                root.removeAllViews();
                onUnlockedScreen = false;

                tvUnlock = makeUnlockTimerLabel();
                updateUnlockTimerUi();
                root.addView(tvUnlock);
                root.addView(makeSpace(8));

                TextView title = makeText("Телефон заблокирован", 30, COLOR_TEXT, true);
                TextView sub = makeText("Чтобы получить доступ,\nреши примеры без ошибок!", 20, COLOR_SUB, false);
                Button start = makeButton("Начать занятия");
                start.setOnClickListener(new View.OnClickListener() {
                    public void onClick(View v) {
                        if (onUnlockedScreen) {
                            // Доступ уже есть — запускаем добровольную тренировку,
                            // чтобы накопить время на будущее.
                            startQuestions(true);
                        } else {
                            startQuestions(false);
                        }
                    }
                });

                root.addView(title);
                root.addView(makeSpace(24));
                root.addView(sub);
                root.addView(makeSpace(24));
                root.addView(start);
                root.addView(makeSpace(24));
                root.addView(makeParentButton());
            }
        });
    }

    /**
     * Получить следующий вопрос: с сервера (по весам, не чаще 24ч);
     * при ошибке сети — из кэша. При bonus=true это добровольная тренировка,
     * когда доступ к телефону уже есть (копим время на будущее).
     */
    private void startQuestions(final boolean bonus) {
        showLoading("Загружаем вопросы…");
        new Thread(new Runnable() {
            public void run() {
                try {
                    JSONObject body = new JSONObject();
                    body.put("fingerprint", fingerprint);
                    JSONObject quiz = Server.post("/api/questions/start", body);
                    beginQuiz(quiz, bonus);
                } catch (Exception e) {
                    // Нет сети — пробуем офлайн из кэша
                    JSONObject offline = pickOfflineQuestion();
                    if (offline != null) {
                        beginQuiz(offline, bonus);
                        toast("Нет связи — вопросы из кэша");
                    } else {
                        if (bonus) {
                            // Бонусную тренировку можно пропустить — возвращаемся к таймеру
                            applyAccessScreen();
                        } else {
                            showError("Не удалось загрузить вопросы:\n" + e.getMessage());
                        }
                    }
                }
            }
        }).start();
    }

    private void showLoading(String msg) {
        runOnUiThread(new Runnable() {
            public void run() {
                root.removeAllViews();
                TextView t = makeText(msg, 22, COLOR_SUB, false);
                root.addView(t);
            }
        });
    }

    private void beginQuiz(JSONObject quiz, boolean bonus) {
        // Новый формат: сервер/кэш возвращают один вопрос в поле «question».
        // Для совместимости со старым клиентским рендером кладём его в массив из одного элемента.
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
            if (bonus) {
                // Бонусную тренировку можно пропустить — возвращаемся к таймеру
                applyAccessScreen();
            } else {
                showError("Нет вопросов для тренировки");
            }
            return;
        }
        bonusQuiz = bonus;
        curIndex = 0;
        runOnUiThread(new Runnable() {
            public void run() {
                renderQuestion();
            }
        });
    }

    /** Отрисовка текущего вопроса. */
    private void renderQuestion() {
        root.removeAllViews();
        onUnlockedScreen = false;

        JSONObject q = questions.optJSONObject(curIndex);
        tvQuestion = makeText(q.optString("text"), 44, COLOR_TEXT, true);

        // Сколько минут доступа принесёт верный ответ (поле приходит с сервера
        // в «minutes»; в старом кэше может отсутствовать — тогда берём вес).
        int minutes = questionRewardMinutes(q);
        tvReward = makeText("+ " + minutes + " мин за верный ответ", 20, COLOR_ACCENT, true);
        tvReward.setGravity(android.view.Gravity.CENTER);

        // Таймер доступа виден и во время тестирования
        tvUnlock = makeUnlockTimerLabel();
        updateUnlockTimerUi();

        // Ответ вводится учеником вручную (без готовых вариантов ответа)
        answerInput = new EditText(MainActivity.this);
        answerInput.setHint("Введи ответ");
        // Треб.: вводимый текст и подсказка — белые (на тёмном фоне)
        answerInput.setTextColor(Color.WHITE);
        answerInput.setHintTextColor(Color.WHITE);
        answerInput.setTextSize(28);
        // Enter на клавиатуре = кнопка «Ответить»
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

        Button submit = makeButton("Ответить");
        submit.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { submitAnswerText(); }
        });

        answersPanel.addView(makeSpace(8));
        answersPanel.addView(answerInput);
        answersPanel.addView(makeSpace(12));
        answersPanel.addView(submit);

        // В добровольной тренировке (доступ уже есть) можно закончить досрочно —
        // копим время на будущее и возвращаемся к таймеру доступа.
        if (bonusQuiz) {
            answersPanel.addView(makeSpace(8));
            Button done = makeButton("Готово");
            done.setTextSize(18);
            done.setBackgroundColor(COLOR_BG);
            done.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { finishBonusQuiz(); }
            });
            answersPanel.addView(done);
        }

        tvStatus = makeText(" ", 18, COLOR_SUB, false);

        root.addView(tvUnlock);
        root.addView(makeSpace(8));
        root.addView(tvQuestion);
        root.addView(makeSpace(6));
        root.addView(tvReward);
        root.addView(makeSpace(12));
        root.addView(answersPanel);
        root.addView(makeSpace(12));
        root.addView(tvStatus);

        answering = true;

        // Каретка (фокус) должна быть в поле ввода, а клавиатура открыта.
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
    // Таймер доступа к телефону (unlocked_until) — виден на всех экранах
    // ------------------------------------------------------------------

    /** Запуск/перезапуск секундного обновления счётчика до разблокировки. */
    private void startUnlockTicker() {
        if (unlockTicker != null) {
            try { unlockTicker.cancel(); } catch (Exception e) { }
        }
        unlockTicker = new Timer();
        unlockTicker.scheduleAtFixedRate(new TimerTask() {
            public void run() {
                runOnUiThread(new Runnable() {
                    public void run() {
                        updateUnlockTimerUi();
                    }
                });
            }
        }, 1000, 1000);
    }

    private void stopUnlockTicker() {
        if (unlockTicker != null) {
            try { unlockTicker.cancel(); } catch (Exception e) { }
            unlockTicker = null;
        }
    }

    /**
     * Обновление текста «Заблокируется через m:ss» и, при истечении времени, возврат к блокировке.
     * Должно вызываться из потока UI.
     */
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

    /** Создаёт строку состояния таймера доступа поверх текущего экрана. */
    private TextView makeUnlockTimerLabel() {
        TextView t = makeText("", 18, COLOR_SUB, true);
        t.setTextSize(18);
        return t;
    }

    // ------------------------------------------------------------------
    // Проверка «время закончилось» — теперь живёт в MonitorService
    // (foreground service), который работает независимо от Activity:
    // приложение свёрнуто / закрыто / процесс убит / после перезагрузки.
    // Здесь остаётся только показ панели, когда Activity сама активна.
    // ------------------------------------------------------------------

    /** При возврате в приложение: если время истекло — снова показать панель. */
    private void maybeShowBlockerOnResume() {
        long now = System.currentTimeMillis();
        if (unlockUntil > 0 && now >= unlockUntil && !onUnlockedScreen && !blockerActive) {
            if (BlockerOverlay.canDrawOverlays(this)) {
                showBlockerPanel();
            } else {
                ensureOverlayPermission();
            }
        }
    }

    /** Обеспечить право «поверх других приложений» (без него не покажем оверлей). */
    private void ensureOverlayPermission() {
        if (Build.VERSION.SDK_INT >= 23 && !Settings.canDrawOverlays(this)) {
            try {
                Intent intent = new Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:" + getPackageName()));
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(intent);
            } catch (Exception e) {
                e.printStackTrace();
            }
        }
    }

    /** Показать «мешающую» панель-заглушку (вопрос берём из кэша/сервера как подсказку). */
    private void showBlockerPanel() {
        if (blockerActive) return;
        // Без зарегистрированного устройства показывать панель нечем:
        // вопрос берётся только через fingerprint. Показываем уведомление.
        if (fingerprint.length() == 0) {
            ReminderNotifier.show(this);
            return;
        }
        // Подбираем вопрос: сначала офлайн-кэш (как в QuestionStore), потом
        // первый вопрос кэша. Если вопроса нет — оверлей не показываем:
        // требование «не показывать панель без вопросов» сохраняем (показываем
        // системное уведомление) — это отдельное поведение, см. also MonitorService.
        JSONObject q = QuestionStore.pickNext(this);
        if (q == null) {
            try {
                JSONArray cache = QuestionStore.loadCache(this);
                if (cache.length() > 0) q = cache.optJSONObject(0);
            } catch (Exception e) { }
        }
        if (q == null) {
            // Вопросов нет — вместо оверлея системное уведомление.
            ReminderNotifier.show(this);
            return;
        }
        final String questionText = q.optString("text", "");
        // Текст вопроса на панели НЕ отображается (FR-OVR-01.2.7): метод show
        // сохраняет сигнатуру, но игнорирует переданный текст. Берём вопрос
        // только чтобы соблюсти правило «не показывать оверлей без вопросов».
        blocker.show(questionText);
        blockerActive = true;
    }

    /** Убрать панель и снять флаг. */
    private void hideBlockerPanel() {
        blocker.hide();
        blockerActive = false;
    }

    /** Отправка ответа ученика на сервер (введён вручную); при отсутствии сети — офлайн. */
    private void submitAnswerText() {
        if (!answering || fingerprint.length() == 0) return;
        answering = false;

        final String text = answerInput != null ? answerInput.getText().toString().trim() : "";
        final JSONObject q = questions.optJSONObject(curIndex);

        new Thread(new Runnable() {
            public void run() {
                try {
                    JSONObject body = new JSONObject();
                    body.put("fingerprint", fingerprint);
                    body.put("question_id", q.optInt("question_id"));
                    if (q.has("answer_token")) {
                        body.put("answer_token", q.optString("answer_token"));
                    }
                    body.put("answer_text", text);
                    body.put("seconds", 0.0);
                    JSONObject res = Server.post("/api/questions/answer", body);
                    handleAnswer(res);
                } catch (Exception e) {
                    // Нет сети — отвечаем локально по кэшу и кладём ответ в очередь
                    JSONObject local = answerOffline(q, text, 0);
                    if (local != null) {
                        handleAnswer(local);
                        toast("Нет связи — ответ сохранён локально");
                    } else {
                        showError("Ошибка отправки ответа:\n" + e.getMessage());
                    }
                }
            }
        }).start();
    }

    /** Показ результата ответа и переход к следующему вопросу (онлайн или офлайн). */
    private void handleAnswer(final JSONObject res) {
        final boolean correct = res.optBoolean("is_correct", false);
        final String correctAnswer = res.optString("correct_answer", "");
        JSONObject next = res.optJSONObject("next_question");

        // Офлайн-режим (кэш): если серверного next нет — берём следующий вопрос из кэша
        if (next == null) {
            next = pickOfflineQuestion();
        }

        // При верном ответе сервер присылает новый unlocked_until — обновляем таймер
        final JSONObject ar = res.optJSONObject("answer_result");
        long newUntil = 0;
        if (ar != null) newUntil = ISO8601ToMillis(ar.optString("unlocked_until", ""));
        if (newUntil <= 0 && correct && LocalUnlock.get(MainActivity.this) > 0) newUntil = LocalUnlock.get(MainActivity.this);
        // Страховка: если сервер вернул correct=true, но без валидного unlocked_until —
        // добавляем минуты локально (см. вопрос, по которому ответили).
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
            // Немедленно обновляем таймер доступа на экране, иначе будет
            // казаться, что минуты не прибавились.
            startUnlockTicker();
            runOnUiThread(new Runnable() {
                public void run() { updateUnlockTimerUi(); }
            });
        }
        final long fNewUntil = newUntil;

        // 1. Показываем результат ответа
        runOnUiThread(new Runnable() {
            public void run() {
                if (correct) {
                    tvStatus.setTextColor(COLOR_GREEN);
                    tvStatus.setText("✅ Верно! +" + earnedMinutes + " минут");
                } else {
                    tvStatus.setTextColor(COLOR_RED);
                    tvStatus.setText("❌ Неверно. Правильный ответ: " + correctAnswer);
                }
                if (tvUnlock != null) updateUnlockTimerUi();
            }
        });

        // 2. Небольшая пауза, чтобы ученик увидел результат
        try { Thread.sleep(900); } catch (Exception e) { }

        // 3. Переходим к следующему вопросу (сервер возвращает его в next_question)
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
                    // Вопросов больше нет.
                    if (bonusQuiz && unlockUntil > System.currentTimeMillis()) {
                        // Доступ ещё есть — возвращаемся к экрану «Доступ разрешён»,
                        // а не к блокировке: ученик сам решил позаниматься.
                        bonusQuiz = false;
                        applyAccessScreen();
                    } else {
                        // Время шло на блокировке — снова показываем блокировку.
                        refreshState();
                    }
                }
            }
        });
    }

    /** Завершение добровольной тренировки (кнопка «Готово»): возврат к таймеру доступа. */
    private void finishBonusQuiz() {
        bonusQuiz = false;
        answering = false;
        applyAccessScreen();
    }

    // ------------------------------------------------------------------
    // Офлайн-режим (треб. 5): кэш вопросов + очередь ответов + синхронизация
    // ------------------------------------------------------------------

    /** Локальная «продлёнка» при офлайн-верных ответах.
     *  Хранится в SharedPreferences, чтобы переживать перезапуск приложения
     *  и не теряться между вызовами (refreshState / handleAnswer). */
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

    /** Загрузка офлайн-кэша вопросов (JSON-массив с correct_answer). */
    private JSONArray loadQuestionCache() {
        // Общий хелпер в QuestionStore (используется и MonitorService).
        return QuestionStore.loadCache(this);
    }

    /** Обновление кэша вопросов с сервера (вызывается при появлении сети). */
    private void refreshQuestionCache() {
        if (fingerprint.length() == 0) return;
        new Thread(new Runnable() {
            public void run() {
                try {
                    JSONObject cache = Server.get("/api/questions/cache?fingerprint=" + fingerprint);
                    JSONArray qs = cache.optJSONArray("questions");
                    if (qs != null && qs.length() > 0) {
                        offlinePrefs().edit()
                                .putString(KEY_QS_CACHE, qs.toString())
                                .putLong(KEY_LAST_SYNC, System.currentTimeMillis())
                                .commit();
                        lastSyncMs = System.currentTimeMillis();
                    }
                } catch (Exception e) {
                    // нет сети — молча пропускаем, кэш остаётся старым
                }
            }
        }).start();
    }

    /** Сколько минут доступа принесёт верный ответ на этот вопрос (офлайн-кэш/сервер). */
    private int questionRewardMinutes(JSONObject q) {
        // Общий хелпер в QuestionStore.
        return QuestionStore.rewardMinutes(q);
    }

    /** Нормализация ответа как на сервере: ' 7 '→'7', '07'→'7', '7.0'→'7'. */
    private String normalizeMathAnswer(String text) {
        String t = (text == null ? "" : text).trim();
        if (t.length() == 0) return "";
        try {
            double num = Double.parseDouble(t.replace(",", "."));
            if (num == Math.floor(num) && !Double.isInfinite(num)) {
                return String.valueOf((long) num);
            }
            return String.valueOf(num);
        } catch (Exception e) {
            return t.toLowerCase();
        }
    }

    /** Выбор следующего вопроса из кэша по весам (как random.choices) с правилом 24ч. */
    private JSONObject pickOfflineQuestion() {
        // Общая логика вынесена в QuestionStore: она используется и
        // MainActivity, и MonitorService.
        return QuestionStore.pickNext(this);
    }

    /** Офлайн-ответ: проверяем по кэшу, кладём в очередь, продлеваем локально на вес-минуты при верном ответе. */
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

            // Сохраняем ответ в очередь синхронизации (токен генерим локально, если его нет)
            JSONObject ans = new JSONObject();
            String token = question.optString("answer_token", "");
            if (token.length() == 0) token = UUID.randomUUID().toString();
            ans.put("answer_token", token);
            ans.put("answer_text", text);
            ans.put("seconds", seconds);
            ans.put("question_id", qid);
            enqueuePendingAnswer(ans);

            // При верном ответе локально продлеваем доступ на минуты вопроса.
            // Продлеваем ОТ текущего конца (unlockUntil / LocalUnlock / now),
            // а не от «сейчас» — иначе ответы подряд затирают друг друга:
            // за 5 верных ответов начислялось бы 5 минут вместо 25.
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
            // следующий вопрос — из кэша
            result.put("next_question", pickOfflineQuestion());
            return result;
        } catch (Exception e) {
            return null;
        }
    }

    /** Добавляет офлайн-ответ в очередь неотправленного на сервер. */
    private void enqueuePendingAnswer(JSONObject ans) {
        try {
            JSONArray pending = new JSONArray(offlinePrefs().getString(KEY_PENDING, "[]"));
            // Не дублируем одинаковые токены
            boolean dup = false;
            for (int i = 0; i < pending.length(); i++) {
                JSONObject p = pending.optJSONObject(i);
                if (p.optString("answer_token").equals(ans.optString("answer_token"))) { dup = true; break; }
            }
            if (!dup) pending.put(ans);
            offlinePrefs().edit().putString(KEY_PENDING, pending.toString()).commit();
        } catch (Exception e) { }
    }

    /** Отправляет накопленные офлайн-ответы на сервер и очищает очередь. */
    private void syncPendingAnswers() {
        if (fingerprint.length() == 0) return;
        try {
            JSONArray pending = new JSONArray(offlinePrefs().getString(KEY_PENDING, "[]"));
            if (pending.length() == 0) return;

            JSONObject body = new JSONObject();
            body.put("fingerprint", fingerprint);
            body.put("items", pending);
            JSONObject res = Server.post("/api/questions/sync", body);

            long newUntil = ISO8601ToMillis(res.optString("unlocked_until", ""));
            if (newUntil > 0) {
                unlockUntil = newUntil;
                // Сервер уже учёл все синхронизированные ответы — локальная
                // «продлёнка» больше не нужна (если она не длиннее серверной).
                long local = LocalUnlock.get(MainActivity.this);
                if (newUntil >= local) LocalUnlock.set(MainActivity.this, 0);
                startUnlockTicker();
            }

            // Очередь чистим от ВСЕХ ответов, о которых сервер дал ответ.
            // Статус "applied" — ответ принят и применён, можно удалять.
            // Статус "skipped" — ответ уже обработан ранее (повтор), либо вопрос
            // удалён/отвечен недавно: это конечное состояние, держать его в
            // очереди нельзя — иначе тот же ответ будет улетать на сервер при
            // каждой синхронизации вечно (и через 7 дней снова применится,
            // дав двойную награду).
            java.util.Set<String> done = new java.util.HashSet<String>();
            JSONArray results = res.optJSONArray("results");
            if (results != null) {
                for (int i = 0; i < results.length(); i++) {
                    JSONObject r = results.optJSONObject(i);
                    String token = r.optString("answer_token", "");
                    String status = r.optString("status", "");
                    if ("applied".equals(status) || "skipped".equals(status)) {
                        if (token.length() > 0) done.add(token);
                    }
                }
            }
            JSONArray remaining = new JSONArray();
            for (int i = 0; i < pending.length(); i++) {
                JSONObject p = pending.optJSONObject(i);
                if (!done.contains(p.optString("answer_token"))) remaining.put(p);
            }
            offlinePrefs().edit().putString(KEY_PENDING, remaining.toString()).commit();
        } catch (Exception e) {
            // нет сети — очередь остаётся
        }
    }

    /**
     * Парсер ISO-даты (yyyy-MM-ddTHH:mm:ss[.sss][±HH:MM|Z]) -> миллисекунды (UTC-момент).
     *
     * Важно: если в строке указан часовой пояс (например, сервер отдаёт UTC
     * с суффиксом +00:00), его НУЖНО учесть. Иначе значение трактуется как
     * локальное время устройства, и на эмуляторе с другим часовым поясом
     * (Asia/Shanghai) доступ считался бы уже истёкшим.
     */
    private long ISO8601ToMillis(String iso) {
        if (iso == null) return 0;
        try {
            String s = iso.replace("T", " ").trim();
            if (s.length() < 19) return 0;

            // Ищем суффикс часового пояса: '+'/'-' после позиции 10 или 'Z'.
            int tzIdx = -1;
            boolean zulu = false;
            for (int i = 10; i < s.length(); i++) {
                char c = s.charAt(i);
                if (c == '+' || c == '-') { tzIdx = i; break; }
                if (c == 'Z' || c == 'z') { tzIdx = i; zulu = true; break; }
            }
            long valueOffsetMs = 0;
            boolean hasZone = false;
            if (tzIdx > 0) {
                hasZone = true;
                String tz = s.substring(tzIdx);
                s = s.substring(0, tzIdx);
                if (!zulu) {
                    String digits = tz.substring(1).replace(":", "");
                    if (digits.length() >= 4) {
                        int hh = Integer.parseInt(digits.substring(0, 2));
                        int mm = Integer.parseInt(digits.substring(2, 4));
                        valueOffsetMs = (hh * 60L + mm) * 60L * 1000L;
                    } else if (digits.length() >= 2) {
                        int hh = Integer.parseInt(digits.substring(0, 2));
                        valueOffsetMs = hh * 60L * 60L * 1000L;
                    }
                    if (tz.charAt(0) == '-') valueOffsetMs = -valueOffsetMs;
                }
            }
            // отрезаем миллисекунды
            int dot = s.indexOf('.');
            if (dot > 0) s = s.substring(0, dot);

            // формат: yyyy-MM-dd HH:mm:ss
            String[] dateParts = s.split(" ")[0].split("-");
            String[] timeParts = s.split(" ")[1].split(":");
            java.util.Calendar cal = java.util.Calendar.getInstance();
            cal.set(Integer.parseInt(dateParts[0]), Integer.parseInt(dateParts[1]) - 1,
                    Integer.parseInt(dateParts[2]),
                    Integer.parseInt(timeParts[0]), Integer.parseInt(timeParts[1]),
                    Integer.parseInt(timeParts[2]));
            cal.set(java.util.Calendar.MILLISECOND, 0);
            long millis = cal.getTimeInMillis();
            if (hasZone) {
                // Calendar посчитал «настенное» время в локальной зоне.
                // Приводим к UTC: millis = waitingUtc + localOffset - valueOffset.
                long localOffsetMs = cal.get(java.util.Calendar.ZONE_OFFSET)
                        + cal.get(java.util.Calendar.DST_OFFSET);
                millis = millis + localOffsetMs - valueOffsetMs;
            }
            return millis;
        } catch (Exception e) {
            return 0;
        }
    }

    /** Экран «Доступ разрешён» с обратным отсчётом до блокировки. */
    private void showUnlocked(long untilMillis) {
        unlockUntil = untilMillis;
        AccessState.setUnlockUntil(this, unlockUntil);
        startUnlockTicker();
        runOnUiThread(new Runnable() {
            public void run() {
                root.removeAllViews();
                onUnlockedScreen = true;

                TextView title = makeText("🎉 Доступ разрешён!", 30, COLOR_GREEN, true);
                TextView sub = makeText("Каждый верный ответ прибавляет минуты (зависит от веса вопроса).", 18, COLOR_SUB, false);
                tvUnlock = makeText("--:--", 40, COLOR_ACCENT, true);
                updateUnlockTimerUi();

                root.addView(title);
                root.addView(makeSpace(16));
                root.addView(sub);
                root.addView(makeSpace(24));
                root.addView(tvUnlock);
                root.addView(makeSpace(24));

                Button solve = makeButton("Решать задачи");
                solve.setOnClickListener(new View.OnClickListener() {
                    public void onClick(View v) {
                        // Добровольная тренировка: решаем примеры заранее,
                        // чтобы накопить время на будущее.
                        startQuestions(true);
                    }
                });

                Button close = makeButton("Пользоваться телефоном");
                close.setOnClickListener(new View.OnClickListener() {
                    public void onClick(View v) {
                        // Закрываем Activity (возврат к рабочему столу)
                        finish();
                    }
                });
                root.addView(solve);
                root.addView(makeSpace(12));
                root.addView(close);
            }
        });
    }

    /** Экран ошибки. */
    private void showError(final String msg) {
        runOnUiThread(new Runnable() {
            public void run() {
                root.removeAllViews();
                TextView t = makeText(msg, 20, COLOR_RED, false);
                root.addView(t);
                Button retry = makeButton("Повторить");
                retry.setOnClickListener(new View.OnClickListener() {
                    public void onClick(View v) {
                        new Thread(new Runnable() {
                            public void run() { initFromServer(); }
                        }).start();
                    }
                });
                root.addView(makeSpace(16));
                root.addView(retry);
            }
        });
    }

    // ------------------------------------------------------------------
    // UI-хелперы
    // ------------------------------------------------------------------
    private TextView makeText(String text, int size, int color, boolean bold) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(size);
        tv.setTextColor(color);
        tv.setPadding(8, 8, 8, 8);
        // Жирное начертание не используем — Typeface API слишком низкоуровневый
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

    /** Диалог смены пароля (требует текущий пароль ещё раз). */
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

    /** Простой диалог с одной кнопкой. */
    private void showMessageDialog(String title, String message) {
        new android.app.AlertDialog.Builder(this)
                .setTitle(title)
                .setMessage(message)
                .setPositiveButton("OK", null)
                .show();
    }

    /** Диалог подтверждения опасного действия. */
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

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        isActivityVisible = false;
        stopUnlockTicker();
        // Свой оверлей убираем (Activity умирает), но MonitorService — НЕ
        // останавливаем: он продолжит блокировать телефон в фоне.
        if (blocker != null) hideBlockerPanel();
    }

    @Override
    protected void onPause() {
        super.onPause();
        // Activity уходит в фон — оверлей и проверку времени берёт MonitorService.
        isActivityVisible = false;
        stopUnlockTicker();
        if (blocker != null) hideBlockerPanel();
    }

    @Override
    protected void onResume() {
        super.onResume();
        isActivityVisible = true;
        // Фоновый монитор должен работать всегда, пока защита активна.
        MonitorService.start(this);
        if (fingerprint.length() > 0) {
            startUnlockTicker();
        }
        // Если за время фона доступ закончился — снова показываем оверлей.
        maybeShowBlockerOnResume();
    }
}
