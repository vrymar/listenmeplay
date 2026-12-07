package com.listenmeplay.piano;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.content.pm.PackageManager;
import android.media.AudioManager;
import android.media.ToneGenerator;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ResultReceiver;
import android.speech.tts.TextToSpeech;
import android.text.InputType;
import android.text.TextUtils;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends Activity implements MidiLink.Listener {
    private static final int BLUETOOTH_PERMISSION = 7, ENABLE_BLUETOOTH = 8;
    private static final Locale UKRAINIAN = Locale.forLanguageTag("uk-UA");
    private static final String[] MIDI_PERMISSIONS = {Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT};
    private static final String ADVICE_PROMPT = "Після паузи тут з’явиться порада.";
    private static final String WAITING_FOR_ADVICE = "Очікую на пораду ChatGPT…";

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService network = Executors.newSingleThreadExecutor();
    private final Phrase phrase = new Phrase();
    private final boolean[][] keysDown = new boolean[16][128];
    private PracticeScreen ui;
    private SharedPreferences preferences;
    private PracticeStore store;
    private ChatGptAccounts chatGpt;
    private MidiLink link;
    private Lesson lesson = Lesson.FREE, nextLesson;
    private TextToSpeech voice;
    private ToneGenerator click;
    private boolean voiceReady, foreground, destroyed, demo, connecting, requestRunning, signingIn;
    private int demoId, settingsRevision;
    private long lastMidi, visibleReport;
    private CoachRequest waiting;
    private String pendingAuthMessage;
    private final SharedPreferences.OnSharedPreferenceChangeListener signInStatusListener = (source, key) -> {
        if (ChatGptSignInService.STATUS.equals(key)) updatePlanStatus();
    };

    private record CoachRequest(long id, int revision, CoachClient.Settings settings, String account,
                                JSONObject data, boolean sample) {}

    private final Runnable monitor = new Runnable() {
        @Override public void run() {
            if (!foreground) return;
            updatePhrase(now());
            handler.postDelayed(this, 80);
        }
    };

    private final Runnable beat = new Runnable() {
        @Override public void run() {
            if (click == null || !foreground) return;
            click.startTone(ToneGenerator.TONE_PROP_BEEP, 55);
            handler.postDelayed(this, Math.round(60_000.0 / lesson.bpm()));
        }
    };

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        preferences = getSharedPreferences("practice", MODE_PRIVATE);
        store = new PracticeStore(preferences);
        chatGpt = ChatGptAccounts.get(this);
        nextLesson = store.next();
        link = new MidiLink(this, handler, this);
        ui = new PracticeScreen(this, this::connect, this::toggleDemo, this::chooseLesson,
                this::toggleMetronome, this::showSettings, this::showHistory, this::openNextLesson, this::openChatGptAction);
        setContentView(ui);
        ui.setOnApplyWindowInsetsListener((view, insets) -> {
            var bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return insets;
        });
        ui.exercise(lesson, false);
        resetFeedback();
        updatePlanStatus();
        preferences.registerOnSharedPreferenceChangeListener(signInStatusListener);
        voice = new TextToSpeech(this, result -> handler.post(() -> {
            if (result == TextToSpeech.SUCCESS && !destroyed) voiceReady = voice.setLanguage(UKRAINIAN) >= 0;
        }));
    }

    @Override protected void onResume() {
        super.onResume();
        if (!signingIn && !ChatGptSignInService.running() && preferences.getBoolean(ChatGptSignInService.PENDING, false)) {
            preferences.edit().putBoolean(ChatGptSignInService.PENDING, false)
                    .putString(ChatGptSignInService.STATUS, "Вхід перервано. Спробуй підключити ChatGPT знову.").apply();
        }
        updatePlanStatus();
        if (pendingAuthMessage != null) { toast(pendingAuthMessage); pendingAuthMessage = null; }
        showPlanWelcome();
    }

    @Override protected void onStart() {
        super.onStart();
        foreground = true;
        link.start();
        handler.post(monitor);
        sendWaiting();
        String address = preferences.getString("midi_address", "");
        if (!address.isEmpty() && allowed() && link.bluetoothOn()) {
            link.reconnect(preferences.getString("midi_name", "ES120"), address);
        }
    }

    @Override protected void onStop() {
        foreground = false;
        handler.removeCallbacks(monitor);
        stopDemo();
        stopMetronome();
        link.close();
        if (voice != null) voice.stop();
        disconnected();
        status("Піаніно не підключено", false);
        super.onStop();
    }

    @Override protected void onDestroy() {
        destroyed = true;
        preferences.unregisterOnSharedPreferenceChangeListener(signInStatusListener);
        handler.removeCallbacksAndMessages(null);
        network.shutdownNow();
        if (voice != null) voice.shutdown();
        super.onDestroy();
    }

    private boolean allowed() {
        for (String permission : MIDI_PERMISSIONS) {
            if (checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) return false;
        }
        return true;
    }

    private void connect() {
        if (link.connected() || connecting) {
            link.close();
            link.start();
            preferences.edit().remove("midi_address").remove("midi_name").apply();
            disconnected();
            status("Піаніно не підключено", false);
        } else if (!link.available()) {
            status("На цьому пристрої Bluetooth MIDI недоступний.", false);
        } else if (!allowed()) {
            requestPermissions(MIDI_PERMISSIONS, BLUETOOTH_PERMISSION);
        } else if (!link.bluetoothOn()) {
            startActivityForResult(new Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE), ENABLE_BLUETOOTH);
        } else {
            if (demo) { stopDemo(); resetInput(); resetFeedback(); }
            link.scan();
        }
    }

    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(code, permissions, results);
        if (code != BLUETOOTH_PERMISSION) return;
        if (allowed()) connect();
        else status("Для пошуку MIDI дозволь доступ до пристроїв поблизу в налаштуваннях Android.", false);
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == ENABLE_BLUETOOTH && result == RESULT_OK && allowed()) {
            handler.post(() -> { if (!connecting && !link.connected()) link.scan(); });
        }
    }

    @Override public void status(String detail, boolean busy) {
        connecting = busy;
        ui.setConnection(detail, link.connected(), busy);
    }

    @Override public void devices(List<MidiLink.Found> devices) {
        if (!foreground) return;
        String[] names = devices.stream().map(MidiLink.Found::name).toArray(String[]::new);
        new AlertDialog.Builder(this).setTitle("Піаніно Bluetooth MIDI").setItems(names, (dialog, which) -> {
            stopDemo();
            link.open(devices.get(which));
        }).setNegativeButton("Скасувати", (dialog, which) -> status("Піаніно не підключено", false))
                .setOnCancelListener(dialog -> status("Піаніно не підключено", false)).show();
    }

    @Override public void connected(MidiLink.Found device) {
        stopDemo();
        resetInput();
        preferences.edit().putString("midi_name", device.name()).putString("midi_address", device.address()).apply();
        status(device.name(), false);
        ui.demo.setVisibility(View.GONE);
    }

    @Override public void disconnected() {
        resetInput();
        ui.demo.setVisibility(View.VISIBLE);
    }

    @Override public void message(int status, int first, int second, long nanos) {
        if (foreground && link.connected()) input(status, first, second, nanos / 1_000_000);
    }

    private void input(int status, int first, int second, long time) {
        time = Math.max(lastMidi, time);
        lastMidi = time;
        int channel = status & 15;
        int type = status & 0xf0;
        boolean down = type == 0x90 && second > 0;
        if ((type == 0x80 || type == 0x90) && first >= 21 && first <= 108) {
            if (down) {
                if (!phrase.active()) {
                    ui.live.setText(demo ? "Демо · зіграні ноти" : "Зараз граєш · " + Lesson.name(first));
                } else if (!demo) {
                    ui.live.setText("Зараз граєш · " + Lesson.name(first));
                }
                if (!keysDown[channel][first]) ui.roll.note(first, true);
                keysDown[channel][first] = true;
                phrase.noteOn(channel, first, second, time);
                if (voiceReady && voice.isSpeaking()) voice.stop();
            } else {
                if (keysDown[channel][first]) ui.roll.note(first, false);
                keysDown[channel][first] = false;
                phrase.noteOff(channel, first, time);
            }
        } else if (type == 0xb0 && first == 64) {
            phrase.sustain(channel, second >= 64, time);
        } else if (type == 0xb0 && (first == 120 || first == 123)) {
            for (int pitch = 21; pitch <= 108; pitch++) {
                if (keysDown[channel][pitch]) ui.roll.note(pitch, false);
                keysDown[channel][pitch] = false;
            }
            phrase.releaseChannel(channel, time);
        } else if (type == 0xb0 && first == 121) {
            phrase.sustain(channel, false, time);
        }
        if (phrase.active()) updatePhrase(Math.max(time, now()));
    }

    private void updatePhrase(long now) {
        if (!phrase.active()) return;
        long idle = Phrase.IDLE_MS, limit = Phrase.CHECKPOINT_MS;
        List<Lesson.Beat> steps = lesson.beats();
        if (!steps.isEmpty()) {
            double longestBeatGap = 0;
            for (int i = 1; i < steps.size(); i++) {
                longestBeatGap = Math.max(longestBeatGap, steps.get(i).offset() - steps.get(i - 1).offset());
            }
            idle = Math.max(idle, Math.round(longestBeatGap * 60_000 / lesson.bpm()) + 150);
            limit = Math.max(limit, Math.round(steps.get(steps.size() - 1).offset() * 60_000 / lesson.bpm()) + 3_000);
        }
        if (phrase.idle(now, idle) || phrase.checkpoint(now, limit)) {
            finishPhrase(now);
        } else {
            List<Phrase.Note> notes = phrase.snapshot(now);
            Phrase.Note last = notes.get(notes.size() - 1);
            ui.roll.update(notes, last.onset() + last.duration());
            ui.noteMetric.setText(Integer.toString(notes.size()));
            ui.rhythmMetric.setText("—");
            ui.velocityMetric.setText(Integer.toString(last.velocity()));
            ui.setMeasurements("");
        }
    }

    private void finishPhrase(long now) {
        Phrase.Result result = phrase.finish(now);
        List<Phrase.Note> notes = result.notes();
        Phrase.Note last = notes.get(notes.size() - 1);
        ui.roll.update(notes, last.onset() + last.duration());
        ui.roll.describePhrase();
        Analysis.Summary summary = Analysis.summarize(result, lesson);
        ui.live.setText(demo ? "Демо · розбір фрази" : "Остання зіграна фраза");
        ui.noteMetric.setText(summary.accuracy() >= 0 ? summary.accuracy() + "%" : Integer.toString(summary.notes()));
        Analysis.Rhythm freeRhythm = summary.freeRhythm();
        int rhythm = freeRhythm == null ? summary.timing() : freeRhythm.evenness();
        ui.rhythmMetric.setText(rhythm >= 0 ? rhythm + "%" : "—");
        ui.velocityMetric.setText(summary.velocityMin() == summary.velocityMax() ? Integer.toString(summary.velocityMax())
                : summary.velocityMin() + "–" + summary.velocityMax());
        String timing = "";
        if (summary.bpm() > 0) timing = summary.bpm() + " / " + lesson.bpm() + " BPM   ·   ";
        else if (freeRhythm != null) timing = "Типовий інтервал: " + freeRhythm.intervalMs() + " мс   ·   ";
        ui.setMeasurements(timing + "Утримання: " + summary.medianHoldMs() + " мс   ·   Педаль: " + summary.pedalPercent() + "%");

        CoachClient.Settings settings = settings();
        String localTip = settings.enabled() ? null : summary.localTip(lesson);
        if (demo) {
            ui.setAdviceSource("Демонстрація");
            ui.setTip(localTip == null ? "Пораду ChatGPT можна перевірити в меню «План ChatGPT»." : localTip);
            stopDemo();
            return;
        }
        long id = System.currentTimeMillis();
        visibleReport = id;
        waiting = null;
        if (!settings.enabled()) {
            ui.setAdviceSource("Локальний аналіз");
            ui.setTip(localTip);
            store.add(id, lesson, summary, localTip);
            speak(localTip);
            return;
        }

        ChatGptAccounts.Account account = useChatGpt() ? chatGpt.active() : null;
        ui.setAdviceSource("ChatGPT");
        if (account != null && chatGpt.paused(account.client())) {
            ui.setTip(chatGpt.atUsageLimit(account.client()) ? "Досягнуто ліміту ChatGPT. Перевір використання плану."
                    : "Запити призупинено. Перевір підключення в меню «План ChatGPT».");
        } else if (useChatGpt() ? account != null && account.hasPlan() : settings.valid()) {
            try {
                waiting = new CoachRequest(id, settingsRevision, settings, account == null ? "" : account.client(),
                        CoachClient.report(lesson, result, summary, store.recent()), false);
                ui.setTip(WAITING_FOR_ADVICE);
            } catch (JSONException invalid) {
                ui.setTip("Не вдалося підготувати дані фрази для ChatGPT.");
            }
        } else {
            ui.setTip(useChatGpt() ? "Підключи план ChatGPT у налаштуваннях." : "Перевір адресу й код сервера в налаштуваннях.");
        }
        store.add(id, lesson, summary, null);
        sendWaiting();
    }

    private void sendWaiting() {
        if (requestRunning || waiting == null || !foreground || destroyed) return;
        CoachRequest request = waiting;
        waiting = null;
        requestRunning = true;
        network.execute(() -> {
            try {
                CoachClient.Reply reply = request.account().isEmpty()
                        ? CoachClient.request(request.settings(), request.data()) : chatGpt.coach(request.account(), request.data());
                handler.post(() -> completeRequest(request, reply, null));
            } catch (Exception failure) {
                String detail = failure instanceof java.net.SocketTimeoutException ? "Сервер не відповів вчасно."
                        : failure instanceof java.net.ConnectException ? "Сервер недоступний."
                        : failure instanceof JSONException ? "Не вдалося прочитати відповідь GPT." : failure.getMessage();
                handler.post(() -> completeRequest(request, null, detail));
            }
        });
    }

    private void completeRequest(CoachRequest request, CoachClient.Reply reply, String error) {
        requestRunning = false;
        if (destroyed) return;
        updatePlanStatus();
        if (request.revision() == settingsRevision) {
            if (reply != null && !request.sample()) store.updateTip(request.id(), reply.tip());
            if (request.id() == visibleReport) {
                if (reply != null) {
                    ui.setAdviceSource(request.sample() ? "Демо · план ChatGPT" : request.account().isEmpty() ? "Викладач GPT" : "Викладач · план ChatGPT");
                    ui.setTip(reply.tip());
                    if (!request.sample()) {
                        nextLesson = reply.lesson();
                        store.saveNext(nextLesson);
                        showNext();
                    }
                    speak(reply.tip());
                } else {
                    ui.setAdviceSource("ChatGPT");
                    ui.setTip(error == null || error.isEmpty() ? "Не вдалося отримати пораду ChatGPT." : error);
                }
            }
        }
        sendWaiting();
    }

    private void speak(String tip) {
        if (foreground && !phrase.active() && voiceReady && settings().voice()) {
            voice.speak(tip, TextToSpeech.QUEUE_FLUSH, null, "practice-tip");
        }
    }

    private void chooseLesson() {
        List<Lesson> options = nextLesson == null ? List.of(Lesson.FREE, Lesson.STEPS, Lesson.CHORDS)
                : List.of(Lesson.FREE, Lesson.STEPS, Lesson.CHORDS, nextLesson);
        String[] labels = options.stream().map(Lesson::title).toArray(String[]::new);
        new AlertDialog.Builder(this).setTitle("Режим заняття").setSingleChoiceItems(labels, options.indexOf(lesson),
                (dialog, which) -> { dialog.dismiss(); select(options.get(which)); })
                .setNegativeButton("Закрити", null).show();
    }

    private void showNext() {
        boolean available = nextLesson != null && nextLesson != lesson;
        ui.next.setVisibility(available ? View.VISIBLE : View.GONE);
        if (available) ui.next.setText("Далі · " + nextLesson.title());
    }

    private void openNextLesson() { if (nextLesson != null) select(nextLesson); }

    private void select(Lesson selected) {
        stopDemo();
        stopMetronome();
        resetInput();
        lesson = selected;
        if (voice != null) voice.stop();
        ui.exercise(lesson, false);
        resetFeedback();
    }

    private void resetFeedback() {
        visibleReport = 0;
        waiting = null;
        ui.noteMetric.setText("—");
        ui.rhythmMetric.setText("—");
        ui.velocityMetric.setText("—");
        ui.setMeasurements("");
        ui.setAdviceSource("");
        ui.setTip(ADVICE_PROMPT);
        ui.roll.update(List.of(), 0);
        showNext();
    }

    private void resetInput() {
        phrase.reset();
        for (boolean[] channel : keysDown) java.util.Arrays.fill(channel, false);
        ui.roll.clearKeys();
        ui.live.setText("Зіграні ноти");
        lastMidi = 0;
    }

    private void toggleDemo() {
        if (demo) {
            stopDemo();
            resetInput();
            resetFeedback();
            return;
        }
        if (connecting || link.connected()) return;
        resetInput();
        resetFeedback();
        demo = true;
        ui.demo.setText("Зупинити демо");
        int run = ++demoId;
        Lesson sample = lesson.beats().isEmpty() ? Lesson.STEPS : lesson;
        int tempo = lesson.beats().isEmpty() ? 105 : sample.bpm();
        for (int i = 0; i < sample.beats().size(); i++) {
            Lesson.Beat step = sample.beats().get(i);
            long delay = Math.round(step.offset() * 60_000 / tempo);
            int dynamics = 62 + (i % 4) * 8;
            handler.postDelayed(() -> {
                if (run != demoId) return;
                for (int pitch : step.pitches()) input(0x90, pitch, dynamics, now());
            }, delay);
            handler.postDelayed(() -> {
                if (run != demoId) return;
                for (int pitch : step.pitches()) input(0x80, pitch, 0, now());
            }, delay + 210);
        }
    }

    private void stopDemo() {
        if (!demo) return;
        demo = false;
        demoId++;
        ui.demo.setText("Демо");
    }

    private void toggleMetronome() {
        if (click != null) { stopMetronome(); return; }
        if (lesson.bpm() < 1) return;
        try {
            click = new ToneGenerator(AudioManager.STREAM_MUSIC, 44);
            ui.exercise(lesson, true);
            handler.post(beat);
        } catch (RuntimeException unavailable) { toast("Не вдалося запустити метроном."); }
    }

    private void stopMetronome() {
        handler.removeCallbacks(beat);
        if (click != null) {
            click.release();
            click = null;
            ui.exercise(lesson, false);
        }
    }

    private CoachClient.Settings settings() {
        return new CoachClient.Settings(preferences.getString("relay_url", "http://127.0.0.1:8787"),
                preferences.getString("relay_token", ""), preferences.getBoolean("gpt", false),
                preferences.getBoolean("voice", false));
    }

    private boolean useChatGpt() {
        return preferences.getBoolean("use_chatgpt_plan", preferences.getString("relay_token", "").isEmpty());
    }

    private void updatePlanStatus() {
        ChatGptAccounts.Account account = chatGpt.active();
        boolean plan = useChatGpt() && settings().enabled() && account != null && account.hasPlan();
        boolean paused = plan && chatGpt.paused(account.client());
        boolean atLimit = paused && chatGpt.atUsageLimit(account.client());
        String status = preferences.getString(ChatGptSignInService.STATUS, "");
        boolean signInPending = preferences.getBoolean(ChatGptSignInService.PENDING, false);
        String headline = atLimit ? "Досягнуто ліміту ChatGPT" : paused ? "Запити ChatGPT призупинено" : "Використовується план ChatGPT";
        ui.planStatus.setVisibility(plan || !status.isEmpty() ? View.VISIBLE : View.GONE);
        ui.planStatus.setText(plan && !signInPending ? headline : status);
        ui.planStatus.setTextColor(plan && !paused && !signInPending ? ui.success : ui.muted);
        ui.chatGpt.setVisibility(plan && !paused ? View.GONE : View.VISIBLE);
        ui.chatGpt.setText(atLimit ? "Переглянути використання ChatGPT"
                : signInPending ? "Стан входу в ChatGPT"
                : account == null && !status.isEmpty() ? "Перевірити вхід у ChatGPT"
                : account == null || !account.signedIn() ? "Continue with ChatGPT" : "Налаштування ChatGPT");
    }

    private void openChatGptAction() {
        ChatGptAccounts.Account account = chatGpt.active();
        if (account != null && useChatGpt() && settings().enabled() && chatGpt.atUsageLimit(account.client())) openUsage();
        else showChatGpt();
    }

    private void invalidateCoachQueue() {
        settingsRevision++;
        waiting = null;
        if (WAITING_FOR_ADVICE.contentEquals(ui.tip.getText())) {
            ui.setAdviceSource("");
            ui.setTip(ADVICE_PROMPT);
        }
    }

    private void showPlanWelcome() {
        ChatGptAccounts.Account account = chatGpt.active();
        if (!foreground || account == null || !account.hasPlan() || !useChatGpt() || !settings().enabled() ||
                preferences.getBoolean("chatgpt_plan_welcome", false)) return;
        preferences.edit().putBoolean("chatgpt_plan_welcome", true).apply();
        new AlertDialog.Builder(this).setTitle("План ChatGPT підключено")
                .setMessage("Підказки після гри використовуватимуть ліміт твого плану ChatGPT. Перевірити використання можна в налаштуваннях ChatGPT.")
                .setPositiveButton("Зрозуміло", null).setNeutralButton("Переглянути використання", (dialog, which) -> openUsage()).show();
    }

    private void startChatGptSignIn(String client) {
        if (signingIn || ChatGptSignInService.running()) { toast("Вхід уже відкрито в браузері."); return; }
        signingIn = true;
        ResultReceiver receiver = new ResultReceiver(handler) {
            @Override protected void onReceiveResult(int code, Bundle data) {
                if (destroyed) {
                    if (code == ChatGptSignInService.OPEN_BROWSER) stopService(new Intent(MainActivity.this, ChatGptSignInService.class));
                    return;
                }
                String value = data.getString(ChatGptSignInService.VALUE, "");
                if (code == ChatGptSignInService.OPEN_BROWSER) {
                    if (!openLink(value)) {
                        stopService(new Intent(MainActivity.this, ChatGptSignInService.class));
                        signingIn = false;
                    }
                    return;
                }
                signingIn = false;
                if (code == ChatGptSignInService.CONNECTED || code == ChatGptSignInService.CONSENT_NEEDED) {
                    invalidateCoachQueue();
                    updatePlanStatus();
                    if (code == ChatGptSignInService.CONNECTED) { showPlanWelcome(); return; }
                }
                String message = value.trim().isEmpty() ? "Не вдалося підключити ChatGPT." : value;
                if (foreground) toast(message);
                else pendingAuthMessage = message;
            }
        };
        try {
            startForegroundService(new Intent(this, ChatGptSignInService.class).putExtra(ChatGptSignInService.CLIENT, client)
                    .putExtra(ChatGptSignInService.RESULT, receiver));
        } catch (RuntimeException unavailable) {
            signingIn = false;
            toast("Не вдалося почати вхід у ChatGPT. Спробуй ще раз.");
        }
    }

    private boolean openLink(String url) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE));
            return true;
        } catch (android.content.ActivityNotFoundException unavailable) {
            toast("Для цього потрібен браузер Android.");
            return false;
        }
    }

    private void openUsage() { openLink("https://chatgpt.com/settings/usage"); }

    private void showChatGpt() {
        ChatGptAccounts.Account active = chatGpt.active();
        LinearLayout content = ui.column();
        content.setPadding(ui.dp(20), ui.dp(12), ui.dp(20), ui.dp(4));
        content.addView(ui.label("Підказки можуть використовувати ліміт твого плану ChatGPT. З телефона надсилаються показники фрази й короткий фрагмент нот.",
                15, ui.muted, "sans-serif"));
        ScrollView scroll = new ScrollView(this);
        scroll.addView(content);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("План ChatGPT").setView(scroll)
                .setNegativeButton("Закрити", null).create();
        String signInStatus = preferences.getString(ChatGptSignInService.STATUS, "");
        if (!signInStatus.isEmpty()) ui.append(content, ui.label(signInStatus, 14, ui.accent, "sans-serif-medium"), 12);
        if (signingIn || ChatGptSignInService.running()) {
            accountButton(content, "Скасувати вхід", () -> {
                stopService(new Intent(this, ChatGptSignInService.class));
                signingIn = false;
                dialog.dismiss();
            });
        }
        for (ChatGptAccounts.Account account : chatGpt.all()) {
            String label = account == active ? account.label() + " · Активний" : account.label();
            ui.append(content, ui.label(label, 15, ui.ink, "sans-serif-medium"), 16);
            if (account != active || !account.hasPlan()) {
                String action = account.hasPlan() ? "Використовувати цей обліковий запис" : "Підключити план";
                accountButton(content, action, () -> {
                    dialog.dismiss();
                    if (account.hasPlan()) activateChatGptAccount(account);
                    else startChatGptSignIn(account.client());
                });
            }
        }
        if (active != null && active.hasPlan()) {
            ChatGptApi.Model model = chatGpt.model(active.client());
            if (model != null) ui.append(content, ui.label(model.name(), 14, ui.muted, "sans-serif"), 4);
            accountButton(content, "Переглянути використання ChatGPT", this::openUsage);
            if (chatGpt.atUsageLimit(active.client())) {
                accountButton(content, "Відновити запити", () -> {
                    chatGpt.resume(active.client());
                    dialog.dismiss();
                    updatePlanStatus();
                });
            }
            if (!chatGpt.paused(active.client())) {
                accountButton(content, "Перевірити підказку на демо", () -> { dialog.dismiss(); testChatGpt(active); });
            }
            accountButton(content, "Увійти знову", () -> { dialog.dismiss(); startChatGptSignIn(active.client()); });
        }
        if (active != null && active.signedIn()) {
            accountButton(content, "Вийти з ChatGPT", () -> { dialog.dismiss(); signOutChatGpt(active); });
        }
        String pendingClient = chatGpt.pendingClient();
        if (!pendingClient.isEmpty()) {
            accountButton(content, "Повторити вхід", () -> { dialog.dismiss(); startChatGptSignIn(pendingClient); });
        }
        ui.append(content, ui.action(pendingClient.isEmpty() ? "Continue with ChatGPT" : "Підключити інший обліковий запис",
                active == null && pendingClient.isEmpty(), () -> { dialog.dismiss(); startChatGptSignIn(""); }), 8);
        dialog.show();
    }

    private void accountButton(LinearLayout content, String text, Runnable action) {
        ui.append(content, ui.action(text, false, action), 8);
    }

    private void activateChatGptAccount(ChatGptAccounts.Account account) {
        try {
            chatGpt.select(account);
            preferences.edit().putBoolean("gpt", true).putBoolean("use_chatgpt_plan", true).apply();
            invalidateCoachQueue();
            updatePlanStatus();
            showPlanWelcome();
        } catch (java.io.IOException | JSONException failure) { toast("Не вдалося вибрати обліковий запис ChatGPT."); }
    }

    private void signOutChatGpt(ChatGptAccounts.Account account) {
        invalidateCoachQueue();
        if (useChatGpt()) preferences.edit().putBoolean("gpt", false).apply();
        preferences.edit().remove(ChatGptSignInService.STATUS).apply();
        updatePlanStatus();
        network.execute(() -> {
            String status;
            try {
                status = chatGpt.signOut(account.client()) ? "Вихід із ChatGPT виконано."
                        : "Вихід виконано на телефоні. Сеанс також можна від’єднати в налаштуваннях ChatGPT.";
            } catch (java.io.IOException | JSONException failure) { status = "Не вдалося очистити дані входу ChatGPT."; }
            String message = status;
            handler.post(() -> { if (!destroyed) { updatePlanStatus(); toast(message); } });
        });
    }

    private void testChatGpt(ChatGptAccounts.Account account) {
        long id = System.currentTimeMillis();
        Phrase.Result sample = new Phrase.Result(List.of(new Phrase.Note(60, 69, 0, 500),
                new Phrase.Note(62, 74, 800, 500), new Phrase.Note(64, 78, 1_850, 500),
                new Phrase.Note(60, 63, 2_700, 650)), 0, 0);
        Analysis.Summary summary = Analysis.summarize(sample, Lesson.FREE);
        try {
            waiting = new CoachRequest(id, settingsRevision, settings(), account.client(),
                    CoachClient.report(Lesson.FREE, sample, summary, new JSONArray()), true);
            visibleReport = id;
            ui.setAdviceSource("Демо · план ChatGPT");
            ui.setTip(WAITING_FOR_ADVICE);
            ui.post(() -> ui.smoothScrollTo(0, ui.getChildAt(0).getHeight()));
            sendWaiting();
        } catch (JSONException invalid) { toast("Не вдалося підготувати демо."); }
    }

    private void showSettings() {
        CoachClient.Settings saved = settings();
        boolean savedPlan = useChatGpt();
        LinearLayout content = ui.column();
        content.setPadding(ui.dp(24), ui.dp(8), ui.dp(24), ui.dp(16));
        content.addView(settingHeading("Поради"));
        Switch gpt = settingSwitch("Підказки ChatGPT після фрази", saved.enabled());
        content.addView(gpt);
        Switch plan = settingSwitch("Використовувати план ChatGPT", savedPlan);
        content.addView(plan);
        LinearLayout relayFields = ui.column();
        relayFields.addView(ui.label("Підказки через власний сервер із ключем OpenAI API.", 14, ui.muted, "sans-serif"));
        EditText url = settingField(relayFields, "Адреса сервера", saved.url(), InputType.TYPE_TEXT_VARIATION_URI);
        EditText token = settingField(relayFields, "Код підключення сервера", saved.token(), InputType.TYPE_TEXT_VARIATION_PASSWORD);
        ui.append(content, relayFields, 8);
        Button configure = ui.action("", false, () -> {});
        ui.append(content, configure, 8);
        TextView feedback = ui.label("", 14, ui.muted, "sans-serif");
        feedback.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        feedback.setVisibility(View.GONE);
        ui.append(content, feedback, 8);
        ui.append(content, settingHeading("Озвучення"), 24);
        Switch audio = settingSwitch("Озвучувати підказки українською", saved.voice());
        content.addView(audio);
        if (!voiceReady) ui.append(content, ui.label("Для озвучення потрібен український голос у налаштуваннях синтезу мовлення Android.",
                14, ui.muted, "sans-serif"), 4);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(content);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("Налаштування").setView(scroll)
                .setPositiveButton("Зберегти", null)
                .setNegativeButton("Скасувати", null).create();
        Runnable refreshFields = () -> {
            relayFields.setVisibility(plan.isChecked() ? View.GONE : View.VISIBLE);
            configure.setText(plan.isChecked() ? "План ChatGPT" : "Перевірити сервер");
            feedback.setVisibility(View.GONE);
        };
        plan.setOnCheckedChangeListener((button, checked) -> refreshFields.run());
        refreshFields.run();
        configure.setOnClickListener(view -> {
            if (plan.isChecked()) { dialog.dismiss(); showChatGpt(); return; }
            CoachClient.Settings test = new CoachClient.Settings(url.getText().toString(), token.getText().toString(), true, false);
            if (!validate(test, url)) return;
            configure.setEnabled(false);
            feedback.setTextColor(ui.muted);
            feedback.setText("Перевіряю з’єднання…");
            feedback.setVisibility(View.VISIBLE);
            network.execute(() -> {
                boolean connected;
                try { CoachClient.check(test); connected = true; }
                catch (Exception unavailable) { connected = false; }
                boolean available = connected;
                handler.post(() -> {
                    if (destroyed || !dialog.isShowing()) return;
                    configure.setEnabled(true);
                    if (plan.isChecked()) return;
                    feedback.setTextColor(available ? ui.success : getColor(R.color.studio_error));
                    feedback.setText(available ? "Сервер доступний." : "Перевір, чи запущено сервер, адресу та код підключення.");
                    feedback.setVisibility(View.VISIBLE);
                });
            });
        });
        dialog.setOnShowListener(ignored -> {
            Button save = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
            Button cancel = dialog.getButton(AlertDialog.BUTTON_NEGATIVE);
            save.setAllCaps(false);
            cancel.setAllCaps(false);
            save.setMinHeight(ui.dp(48));
            cancel.setMinHeight(ui.dp(48));
            save.setOnClickListener(view -> {
                CoachClient.Settings changed = new CoachClient.Settings(url.getText().toString(), token.getText().toString(),
                        gpt.isChecked(), audio.isChecked());
                if (changed.enabled() && plan.isChecked()) {
                    ChatGptAccounts.Account account = chatGpt.active();
                    if (account == null || !account.hasPlan()) {
                        feedback.setTextColor(getColor(R.color.studio_error));
                        feedback.setText("Спочатку підключи план ChatGPT.");
                        feedback.setVisibility(View.VISIBLE);
                        return;
                    }
                } else if (changed.enabled() && !validate(changed, url)) return;
                if (!saved.equals(changed) || savedPlan != plan.isChecked()) {
                    invalidateCoachQueue();
                    if (!changed.voice() && voice != null) voice.stop();
                }
                preferences.edit().putString("relay_url", changed.url()).putString("relay_token", changed.token())
                        .putBoolean("gpt", changed.enabled()).putBoolean("voice", changed.voice())
                        .putBoolean("use_chatgpt_plan", plan.isChecked()).apply();
                dialog.dismiss();
                updatePlanStatus();
            });
        });
        dialog.show();
    }

    private TextView settingHeading(String title) {
        TextView heading = ui.label(title, 17, ui.ink, "sans-serif-medium");
        heading.setAccessibilityHeading(true);
        return heading;
    }

    private Switch settingSwitch(String label, boolean value) {
        Switch control = new Switch(this);
        control.setText(label);
        control.setTextSize(15);
        control.setChecked(value);
        control.setMinHeight(ui.dp(48));
        control.setSwitchPadding(ui.dp(12));
        return control;
    }

    private EditText settingField(LinearLayout group, String title, String value, int variation) {
        TextView label = ui.label(title, 14, ui.ink, "sans-serif-medium");
        EditText field = new EditText(this);
        field.setId(View.generateViewId());
        label.setLabelFor(field.getId());
        field.setSingleLine(true);
        field.setMinHeight(ui.dp(48));
        field.setInputType(InputType.TYPE_CLASS_TEXT | variation);
        field.setText(value);
        ui.append(group, label, 12);
        ui.append(group, field, 0);
        return field;
    }

    private boolean validate(CoachClient.Settings settings, EditText url) {
        if (settings.valid()) return true;
        url.setError("Вкажи HTTPS-адресу або локальну 127.0.0.1 і код сервера від 24 символів.");
        return false;
    }

    private void showHistory() {
        JSONArray entries = store.history();
        List<JSONObject> phrases = new ArrayList<>(entries.length());
        for (int i = 0; i < entries.length(); i++) {
            JSONObject entry = entries.optJSONObject(i);
            if (entry != null) phrases.add(entry);
        }
        AlertDialog.Builder dialog = new AlertDialog.Builder(this).setTitle("Історія занять").setPositiveButton("Закрити", null);
        if (phrases.isEmpty()) {
            dialog.setMessage("Тут з’являться результати після першої фрази на піаніно.").show();
            return;
        }

        ListView list = new ListView(this);
        list.setPadding(ui.dp(16), ui.dp(4), ui.dp(16), ui.dp(8));
        list.setClipToPadding(false);
        list.setDivider(new android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT));
        list.setDividerHeight(ui.dp(8));
        list.setDrawSelectorOnTop(true);
        int highlight = (ui.accent & 0x00ffffff) | 0x40000000;
        list.setSelector(new android.graphics.drawable.RippleDrawable(ColorStateList.valueOf(highlight), null,
                ui.panel(android.graphics.Color.WHITE, 14, 0)));
        DateFormat format = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT, UKRAINIAN);
        list.setAdapter(new ArrayAdapter<JSONObject>(this, 0, phrases) {
            @Override public boolean areAllItemsEnabled() { return false; }

            @Override public boolean isEnabled(int position) { return !phrases.get(position).optString("tip").isEmpty(); }

            @Override public View getView(int position, View recycled, ViewGroup parent) {
                HistoryRow row = recycled instanceof HistoryRow item ? item : new HistoryRow();
                JSONObject entry = phrases.get(position);
                row.exercise.setText(entry.optString("exercise"));
                row.date.setText(format.format(new Date(entry.optLong("time"))));
                row.metrics.setText(historyMetrics(entry));
                String tip = entry.optString("tip");
                row.preview.setText(tip);
                row.preview.setVisibility(tip.isEmpty() ? View.GONE : View.VISIBLE);
                return row;
            }
        });
        list.setOnItemClickListener((parent, row, position, id) -> {
            JSONObject entry = phrases.get(position);
            String tip = entry.optString("tip");
            if (!tip.isEmpty()) new AlertDialog.Builder(this).setTitle(entry.optString("exercise"))
                    .setMessage(historyMetrics(entry) + "\n\n" + tip).setPositiveButton("Закрити", null).show();
        });
        dialog.setView(list).show();
    }

    private static String historyMetrics(JSONObject entry) {
        StringBuilder metrics = new StringBuilder("Нот зіграно: ").append(entry.optInt("notes"));
        if (entry.has("accuracy")) metrics.append(" · точність ").append(entry.optInt("accuracy")).append('%');
        if (entry.has("timing")) metrics.append(" · ритм ").append(entry.optInt("timing")).append('%');
        if (entry.has("evenness")) metrics.append(" · рівність ритму ").append(entry.optInt("evenness")).append('%');
        return metrics.toString();
    }

    private final class HistoryRow extends LinearLayout {
        final TextView exercise = ui.label("", 17, ui.ink, "sans-serif-medium");
        final TextView date = ui.label("", 13, ui.muted, "sans-serif");
        final TextView metrics = ui.label("", 14, ui.accent, "sans-serif");
        final TextView preview = ui.label("", 15, ui.muted, "sans-serif");

        HistoryRow() {
            super(MainActivity.this);
            setOrientation(VERTICAL);
            setPadding(ui.dp(12), ui.dp(12), ui.dp(12), ui.dp(12));
            setBackground(ui.panel(ui.raised, 14, 0));
            exercise.setAccessibilityHeading(true);
            addView(exercise);
            ui.append(this, date, 4);
            ui.append(this, metrics, 8);
            preview.setMaxLines(2);
            preview.setEllipsize(TextUtils.TruncateAt.END);
            ui.append(this, preview, 8);
        }
    }

    private void toast(String message) { Toast.makeText(this, message, Toast.LENGTH_LONG).show(); }

    private static long now() { return System.nanoTime() / 1_000_000; }
}
