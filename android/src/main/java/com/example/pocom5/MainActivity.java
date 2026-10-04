package com.example.pocom5;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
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

    // Треб.: раз в минуту проверяем, не закончилось ли время — и напоминаем поверх окон
    private Timer minuteCheckTimer;        // тикер раз в минуту
    private boolean reminderShown = false; // чтобы не спамить напоминанием

    // Полноэкранная «мешающая» панель-блокировщик (поверх всех окон)
    private BlockerOverlay blocker;
    private boolean blockerActive = false; // панель сейчас показана
    // Вопрос, который реально видит пользователь на панели. Именно его
    // отправляем на проверку — иначе ответ сверяется с другим вопросом и
    // верный ответ считается неверным (панель не исчезает).
    private volatile JSONObject blockerQuestion;

    // Добровольная тренировка, когда доступ уже есть: решаем примеры
    // заранее, чтобы накопить минуты на будущее (кнопка «Решать задачи»).
    // Сколько минут даёт верный ответ — зависит от веса вопроса.
    private boolean bonusQuiz = false;

    // Офлайн-режим (треб. 5): кэш вопросов + очередь ответов
    private static final String PREFS_OFFLINE = "offline_cache";
    private static final String KEY_QS_CACHE = "questions_cache";      // JSON-массив вопросов (с correct_answer)
    private static final String KEY_LAST_SYNC = "last_sync_ms";        // когда обновляли кэш
    private static final String KEY_PENDING = "pending_answers";       // JSON-массив неотправленных ответов
    private static final String KEY_SHOWN_IDS = "shown_question_ids";  // вопрос → метка времени последнего показа (для 24ч правила офлайн)
    private static final long H24_MS = 24L * 3600L * 1000L;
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
            public void onBlockerAnswer(String text) {
                handleBlockerAnswer(text);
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
            }
            applyAccessScreen();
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
        startMinuteCheck();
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
    // Проверка «время закончилось» раз в минуту (треб. 2)
    // ------------------------------------------------------------------

    /** Запуск минутного тикера: если время доступа истекло — напоминаем поверх окон. */
    private void startMinuteCheck() {
        if (minuteCheckTimer != null) {
            try { minuteCheckTimer.cancel(); } catch (Exception e) { }
        }
        reminderShown = false;
        minuteCheckTimer = new Timer();
        minuteCheckTimer.scheduleAtFixedRate(new TimerTask() {
            public void run() {
                long now = System.currentTimeMillis();
                if (unlockUntil > 0 && now >= unlockUntil) {
                    runOnUiThread(new Runnable() {
                        public void run() { maybeShowReminder(); }
                    });
                } else {
                    reminderShown = false; // время ещё есть — можно напоминать снова после истечения
                }
            }
        }, 60 * 1000, 60 * 1000);
    }

    private void stopMinuteCheck() {
        if (minuteCheckTimer != null) {
            try { minuteCheckTimer.cancel(); } catch (Exception e) { }
            minuteCheckTimer = null;
        }
    }

    /** Показывает полноэкранную «мешающую» панель поверх других окон (не спамит). */
    private void maybeShowReminder() {
        if (reminderShown) return; // уже напомнили
        if (onUnlockedScreen) return; // уже на экране блокировки/вопроса
        reminderShown = true;

        // Если приложение активно и есть право оверлея — показываем панель-блокировщик.
        // Если активность ушла в фон или право не выдано — уведомление в статус-баре.
        try {
            if (BlockerOverlay.canDrawOverlays(this)) {
                showBlockerPanel();
            } else {
                showReminderNotification();
            }
        } catch (Exception e) {
            // Экран недоступен — уведомление в статус-баре
            showReminderNotification();
        }
    }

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

    /** Показать «мешающую» панель с вопросом (вопрос берём из кэша/сервера). */
    private void showBlockerPanel() {
        if (blockerActive) return;
        if (fingerprint.length() == 0) {
            // Ещё нет отпечатка — просто показываем панель без вопроса.
            blockerQuestion = null;
            blocker.show(null);
            blockerActive = true;
            return;
        }
        // Подбираем вопрос: сначала из кэша (быстро), потом пробуем с сервера.
        JSONObject q = pickOfflineQuestion();
        if (q == null) {
            q = loadFirstCacheQuestion();
        }
        // Запоминаем ровно тот вопрос, который показан: его будем проверять.
        blockerQuestion = q;
        final String questionText = (q != null) ? q.optString("text", "") : "Реши пример, чтобы продолжить";
        blocker.setRewardMinutes(q != null ? questionRewardMinutes(q) : 5);
        blocker.show(questionText);
        blockerActive = true;

        // Пробуем освежить вопрос с сервера в фоне (не критично, если не выйдет).
        startBlockerQuestionFetch();
    }

    /** Первый вопрос из кэша (просто показать что-то осмысленное). */
    private JSONObject loadFirstCacheQuestion() {
        try {
            JSONArray cache = loadQuestionCache();
            if (cache.length() > 0) return cache.optJSONObject(0);
        } catch (Exception e) { }
        return null;
    }

    /** Фоновая подгрузка вопроса для панели с сервера. */
    private void startBlockerQuestionFetch() {
        new Thread(new Runnable() {
            public void run() {
                try {
                    JSONObject body = new JSONObject();
                    body.put("fingerprint", fingerprint);
                    JSONObject quiz = Server.post("/api/questions/start", body);
                    JSONObject single = quiz.optJSONObject("question");
                    if (single != null) {
                        final String text = single.optString("text", "");
                        // Обновляем и текст на панели, и сохраняем именно этот
                        // вопрос для последующей проверки ответа.
                        blockerQuestion = single;
                        blocker.updateQuestionText(text);
                        blocker.setRewardMinutes(questionRewardMinutes(single));
                    }
                } catch (Exception e) {
                    // нет сети — оставляем вопрос из кэша
                }
            }
        }).start();
    }

    /** Убрать панель и снять флаг. */
    private void hideBlockerPanel() {
        blocker.hide();
        blockerActive = false;
    }

    /** Обработка ответа из «мешающей» панели. */
    private void handleBlockerAnswer(final String text) {
        new Thread(new Runnable() {
            public void run() {
                submitBlockerAnswerThread(text);
            }
        }).start();
    }

    /** Проверка ответа из панели: онлайн через сервер или офлайн по кэшу. */
    private void submitBlockerAnswerThread(final String text) {
        // Проверяем ИМЕННО тот вопрос, который показан на панели. Раньше здесь
        // заново вызывался pickOfflineQuestion(), из-за чего на проверку уходил
        // другой случайный вопрос, и верный ответ считался неверным.
        JSONObject shown = blockerQuestion;
        if (shown == null) shown = pickOfflineQuestion();
        if (shown == null) shown = loadFirstCacheQuestion();
        try {
            if (fingerprint.length() > 0 && shown != null) {
                JSONObject body = new JSONObject();
                body.put("fingerprint", fingerprint);
                body.put("question_id", shown.optInt("question_id"));
                String token = shown.optString("answer_token", "");
                if (token.length() > 0) body.put("answer_token", token);
                body.put("answer_text", text);
                body.put("seconds", 0.0);
                JSONObject res = Server.post("/api/questions/answer", body);
                handleBlockerServerResult(res);
                return;
            }
        } catch (Exception e) {
            // Нет сети — переходим к офлайн-проверке ниже (по кэшу).
        }
        // Нет сети/вопросов — пробуем офлайн
        try {
            JSONObject q = shown;
            if (q == null) q = pickOfflineQuestion();
            if (q == null) q = loadFirstCacheQuestion();
            if (q == null) {
                runOnUiThread(new Runnable() {
                    public void run() {
                        blocker.showResult(false, "");
                        toast("Пока нет вопросов. Подключись к серверу и попробуй ещё раз.");
                    }
                });
                return;
            }
            JSONObject res = answerOffline(q, text, 0);
            if (res != null) {
                handleBlockerOfflineResult(res);
            } else {
                runOnUiThread(new Runnable() {
                    public void run() {
                        blocker.showResult(false, "");
                        toast("Ошибка проверки ответа. Попробуй ещё раз.");
                    }
                });
            }
        } catch (Exception e) {
            runOnUiThread(new Runnable() {
                public void run() {
                    blocker.showResult(false, "");
                    toast("Ошибка: " + e.getMessage());
                }
            });
        }
    }

    /** Обработка ответа от сервера (для блокера). */
    private void handleBlockerServerResult(final JSONObject res) {
        final boolean correct = res.optBoolean("is_correct", false);
        JSONObject ar = res.optJSONObject("answer_result");
        long newUntil = 0;
        if (ar != null) newUntil = ISO8601ToMillis(ar.optString("unlocked_until", ""));
        int earned0 = 5;
        if (ar != null && ar.has("added_minutes")) {
            earned0 = Math.max(1, ar.optInt("added_minutes", 1));
        } else if (blockerQuestion != null) {
            earned0 = questionRewardMinutes(blockerQuestion);
        }
        final int earned = earned0;
        if (newUntil <= 0 && correct) newUntil = System.currentTimeMillis() + earned * 60 * 1000L;

        if (correct && newUntil > 0) {
            unlockUntil = newUntil;
            runOnUiThread(new Runnable() {
                public void run() {
                    blocker.showResult(true, res.optString("correct_answer", ""));
                    toast("Верно! Доступ продлён на " + earned + " минут.");
                    hideBlockerPanel();
                    // Немедленно показываем экран «Доступ разрешён» (таймер пошёл),
                    // а фоном синхронизируем состояние с сервером.
                    applyAccessScreen();
                    new Thread(new Runnable() {
                        public void run() { refreshState(); }
                    }).start();
                }
            });
        } else {
            runOnUiThread(new Runnable() {
                public void run() {
                    blocker.showResult(false, res.optString("correct_answer", ""));
                    toast("Неверно. Попробуй ещё раз.");
                }
            });
        }
    }

    /** Обработка офлайн-ответа для блокера. */
    private void handleBlockerOfflineResult(final JSONObject res) {
        final boolean correct = res.optBoolean("is_correct", false);
        final String ca = res.optString("correct_answer", "");
        final int earned = correct ? Math.max(1, res.optJSONObject("answer_result") != null
                ? res.optJSONObject("answer_result").optInt("added_minutes", 5) : 5) : 0;
        runOnUiThread(new Runnable() {
            public void run() {
                if (correct) {
                    long newUntil = LocalUnlock.get(MainActivity.this);
                    if (newUntil > 0) unlockUntil = newUntil;
                    blocker.showResult(true, ca);
                    toast("Верно! Доступ продлён на " + earned + " минут (офлайн).");
                    hideBlockerPanel();
                    // Немедленно показываем экран «Доступ разрешён», чтобы таймер
                    // пошёл даже без сети, а фоном пробуем синхронизировать.
                    applyAccessScreen();
                    new Thread(new Runnable() {
                        public void run() { refreshState(); }
                    }).start();
                } else {
                    blocker.showResult(false, ca);
                    toast("Неверно. Попробуй ещё раз.");
                }
            }
        });
    }

    /** Уведомление в статус-баре, чтобы напоминание видели даже поверх других приложений. */
    private void showReminderNotification() {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            String channelId = "trainer_reminders";
            if (Build.VERSION.SDK_INT >= 26) {
                NotificationChannel ch = new NotificationChannel(
                        channelId, "Напоминания о тесте", NotificationManager.IMPORTANCE_HIGH);
                nm.createNotificationChannel(ch);
            }
            Intent intent = new Intent(this, MainActivity.class);
            intent.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            PendingIntent pi = PendingIntent.getActivity(
                    this, 0, intent,
                    Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
                                                : PendingIntent.FLAG_UPDATE_CURRENT);
            Notification.Builder b = Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(this, channelId)
                    : new Notification.Builder(this);
            b.setSmallIcon(android.R.drawable.ic_popup_reminder)
                    .setContentTitle("Пора пройти тест")
                    .setContentText("Разрешённое время использования телефона закончилось. Реши примеры!")
                    .setContentIntent(pi)
                    .setAutoCancel(true)
                    .setPriority(Notification.PRIORITY_HIGH);
            nm.notify(1001, b.build());
        } catch (Exception e) {
            // Игнорируем: если уведомления не работают, ничего страшного
        }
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
            LocalUnlock.set(MainActivity.this, 0);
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
        try {
            String s = offlinePrefs().getString(KEY_QS_CACHE, "");
            if (s.length() > 0) return new JSONArray(s);
        } catch (Exception e) { }
        return new JSONArray();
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
        if (q == null) return 0;
        if (q.has("minutes")) return Math.max(1, q.optInt("minutes", 1));
        // Старый кэш без поля «minutes» — награда равна весу вопроса (до 1).
        int w = (int) Math.round(q.optDouble("weight", 5.0));
        return Math.max(1, w);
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
        try {
            JSONArray cache = loadQuestionCache();
            if (cache.length() == 0) return null;

            // метки показов для 24-часового правила
            java.util.Map<String, Long> shown = new java.util.HashMap<String, Long>();
            try {
                String s = offlinePrefs().getString(KEY_SHOWN_IDS, "{}");
                JSONObject o = new JSONObject(s);
                java.util.Iterator<String> it = o.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    shown.put(k, o.optLong(k, 0));
                }
            } catch (Exception e) { }

            long now = System.currentTimeMillis();
            // Кандидаты: те, что не показывались за 24 часа
            JSONArray candidates = new JSONArray();
            double totalWeight = 0;
            for (int i = 0; i < cache.length(); i++) {
                JSONObject q = cache.optJSONObject(i);
                String qid = String.valueOf(q.optInt("question_id"));
                Long last = shown.get(qid);
                if (last == null || (now - last) >= H24_MS) {
                    candidates.put(q);
                    totalWeight += Math.max(q.optDouble("weight", 1.0), 0.001);
                }
            }
            if (candidates.length() == 0) {
                // Все показаны за 24 часа — берём самый старый показ
                String oldestId = null;
                long oldest = Long.MAX_VALUE;
                for (java.util.Map.Entry<String, Long> e : shown.entrySet()) {
                    if (e.getValue() < oldest) { oldest = e.getValue(); oldestId = e.getKey(); }
                }
                if (oldestId != null) {
                    for (int i = 0; i < cache.length(); i++) {
                        JSONObject q = cache.optJSONObject(i);
                        if (String.valueOf(q.optInt("question_id")).equals(oldestId)) {
                            markQuestionShown(q.optInt("question_id"));
                            return q;
                        }
                    }
                }
                return null;
            }

            // random.choices по весам
            double r = Math.random() * totalWeight;
            double acc = 0;
            for (int i = 0; i < candidates.length(); i++) {
                JSONObject q = candidates.optJSONObject(i);
                acc += Math.max(q.optDouble("weight", 1.0), 0.001);
                if (r <= acc) {
                    markQuestionShown(q.optInt("question_id"));
                    return q;
                }
            }
            JSONObject last = candidates.optJSONObject(candidates.length() - 1);
            markQuestionShown(last.optInt("question_id"));
            return last;
        } catch (Exception e) {
            return null;
        }
    }

    /** Помечает вопрос как показанный сейчас (для 24-часового правила офлайн). */
    private void markQuestionShown(int questionId) {
        try {
            JSONObject o = new JSONObject(offlinePrefs().getString(KEY_SHOWN_IDS, "{}"));
            o.put(String.valueOf(questionId), System.currentTimeMillis());
            offlinePrefs().edit().putString(KEY_SHOWN_IDS, o.toString()).commit();
        } catch (Exception e) { }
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

            // При верном ответе локально продлеваем доступ на минуты вопроса
            int minutes = questionRewardMinutes(found);
            if (correct) {
                LocalUnlock.set(MainActivity.this, System.currentTimeMillis() + minutes * 60L * 1000L);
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
                startUnlockTicker();
            }

            // Очищаем успешно принятые
            JSONArray remaining = new JSONArray();
            JSONArray results = res.optJSONArray("results");
            java.util.Set<String> applied = new java.util.HashSet<String>();
            if (results != null) {
                for (int i = 0; i < results.length(); i++) {
                    JSONObject r = results.optJSONObject(i);
                    if ("applied".equals(r.optString("status"))) applied.add(r.optString("answer_token"));
                }
            }
            for (int i = 0; i < pending.length(); i++) {
                JSONObject p = pending.optJSONObject(i);
                if (!applied.contains(p.optString("answer_token"))) remaining.put(p);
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
        startUnlockTicker();
        startMinuteCheck();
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
        stopUnlockTicker();
        stopMinuteCheck();
        if (blocker != null) hideBlockerPanel();
    }

    @Override
    protected void onPause() {
        super.onPause();
        // Минутная проверка НЕ останавливается: когда приложение свёрнуто,
        // напоминание показывается системным уведомлением поверх других окон.
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (fingerprint.length() > 0) {
            startUnlockTicker();
            startMinuteCheck();
        }
        // Если за время фона доступ закончился — снова показываем оверлей.
        maybeShowBlockerOnResume();
    }
}
