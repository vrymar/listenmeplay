package com.listenmeplay.piano;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.ResultReceiver;
import android.os.SystemClock;

import org.json.JSONException;

import java.io.IOException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;

public final class ChatGptSignInService extends Service {
    static final String CLIENT = "client", RESULT = "result", VALUE = "value";
    static final String STATUS = "chatgpt_sign_in_status", PENDING = "chatgpt_sign_in_pending";
    static final int OPEN_BROWSER = 1, CONNECTED = 2, CONSENT_NEEDED = 3, FAILED = 4;
    private static volatile boolean running;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private volatile ChatGptOAuth flow;
    private volatile boolean cancelled;
    private volatile boolean finished;
    private Thread worker;
    private ResultReceiver callback;

    static boolean running() { return running; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null) { stopSelf(); return START_NOT_STICKY; }
        @SuppressWarnings("deprecation") ResultReceiver receiver = intent.getParcelableExtra(RESULT);
        if (worker != null) {
            notify(receiver, FAILED, "Вхід уже відкрито в браузері.");
            return START_NOT_STICKY;
        }
        callback = receiver;
        running = true;
        status("Відкриваю вхід у ChatGPT…", true);
        NotificationManager notifications = getSystemService(NotificationManager.class);
        notifications.createNotificationChannel(new NotificationChannel("chatgpt_sign_in", "Вхід у ChatGPT", NotificationManager.IMPORTANCE_LOW));
        PendingIntent returnToApp = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE);
        Notification notification = new Notification.Builder(this, "chatgpt_sign_in")
                .setSmallIcon(android.R.drawable.ic_lock_lock).setContentTitle("Вхід у ChatGPT")
                .setContentText("Заверши підключення в браузері.").setContentIntent(returnToApp).setOngoing(true).build();
        if (Build.VERSION.SDK_INT >= 34) startForeground(9, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE);
        else startForeground(9, notification);
        handler.postDelayed(this::timeout, 165_000);
        String client = intent.getStringExtra(CLIENT);
        worker = new Thread(() -> authorize(client == null ? "" : client), "chatgpt-sign-in");
        worker.start();
        return START_NOT_STICKY;
    }

    private void authorize(String client) {
        String stage = "підготовка входу";
        ChatGptOAuth attempt = null;
        ChatGptOAuth replacement = null;
        long callbackDeadline = SystemClock.elapsedRealtime() + 130_000;
        try {
            attempt = new ChatGptOAuth(client);
            flow = attempt;
            if (cancelled) return;
            ChatGptAccounts accounts = ChatGptAccounts.get(this);
            ChatGptAccounts.Account previous = accounts.account(client);
            String id = previous == null ? "" : previous.tokens().id();
            String email = previous == null ? "" : previous.identity().email();
            String host = accounts.host();
            stage = "повернення з браузера";
            status("Очікую підтвердження в браузері…", true);
            notify(callback, OPEN_BROWSER, attempt.authorization(host, id, email,
                    previous != null && !previous.hasPlan()).toString());
            ChatGptOAuth.Callback result = attempt.await(Math.min(120_000, callbackDeadline - SystemClock.elapsedRealtime()));
            if (cancelled) return;
            stage = "обмін коду";
            status("Код отримано. Завершую вхід…", true);
            accounts.rememberRegistration(result.clientId());
            ChatGptApi.Tokens tokens;
            try {
                tokens = ChatGptApi.exchange(attempt, result);
            } catch (ChatGptApi.Failure rejected) {
                if (!rejected.invalidGrant() || callbackDeadline - SystemClock.elapsedRealtime() < 10_000) throw rejected;
                replacement = new ChatGptOAuth(result.clientId());
                synchronized (this) {
                    if (cancelled || finished) return;
                    if (!attempt.continueSignIn(replacement.authorization(host, "", email, false))) throw rejected;
                    flow = replacement;
                }
                close(attempt);
                attempt = replacement;
                replacement = null;
                stage = "отримання нового коду";
                status("ChatGPT запросив новий код. Якщо браузер запитає, вибери той самий обліковий запис.", true);
                result = attempt.await(callbackDeadline - SystemClock.elapsedRealtime());
                if (cancelled) return;
                stage = "повторний обмін коду";
                status("Новий код отримано. Повторюю обмін…", true);
                tokens = ChatGptApi.exchange(attempt, result);
            }
            stage = "перевірка облікового запису";
            status("Перевіряю обліковий запис ChatGPT…", true);
            ChatGptApi.Identity identity = ChatGptApi.validateIdentity(tokens.id(), result.clientId(), attempt.nonce);
            if (cancelled) return;
            stage = "збереження входу на телефоні";
            accounts.authorized(new ChatGptAccounts.Account(result.clientId(), identity, tokens));
            getSharedPreferences("practice", MODE_PRIVATE).edit().putBoolean("use_chatgpt_plan", true)
                    .putBoolean("gpt", tokens.planGranted()).apply();
            if (tokens.planGranted()) finish(CONNECTED, "План ChatGPT підключено. Можна повернутися до занять.");
            else finish(CONSENT_NEEDED, "Вхід виконано. У Listen Me Play натисни «Підключити план» і надай дозвіл на його використання.");
        } catch (SocketTimeoutException timedOut) {
            finish(FAILED, "Час очікування минув. Етап «" + stage + "». Спробуй ще раз.");
        } catch (UnknownHostException offline) {
            finish(FAILED, "Телефон не зміг з’єднатися з OpenAI. Етап «" + stage + "».");
        } catch (ChatGptApi.Failure failure) {
            String code = failure.code.matches("[a-zA-Z0-9_.-]{1,64}") ? " · " + failure.code : "";
            String request = failure.requestId != null && failure.requestId.matches("[a-zA-Z0-9_-]{1,100}")
                    ? " · " + failure.requestId : "";
            String detail = failure.grantDetail.isEmpty() ? "" : " " + failure.grantDetail;
            finish(FAILED, "ChatGPT відхилив запит. Етап «" + stage + "» · HTTP " + failure.status + code + request + "." + detail);
        } catch (IOException failure) {
            String why = failure.getMessage();
            finish(FAILED, "Вхід не завершено. Етап «" + stage + "»." + (why == null ? "" : " " + why));
        } catch (JSONException | RuntimeException failure) {
            finish(FAILED, "Вхід не завершено. Етап «" + stage + "».");
        } finally {
            close(attempt);
            close(replacement);
            flow = null;
            handler.post(this::stopSelf);
        }
    }

    private void status(String message, boolean pending) {
        getSharedPreferences("practice", MODE_PRIVATE).edit().putString(STATUS, message).putBoolean(PENDING, pending).apply();
    }

    private synchronized void finish(int result, String message) {
        if (finished || cancelled) return;
        finished = true;
        status(message, false);
        ChatGptOAuth pending = flow;
        if (pending != null) pending.complete(result != FAILED, message);
        notify(callback, result, message);
    }

    private void timeout() {
        finish(FAILED, "Час на вхід у ChatGPT минув. Почни вхід знову.");
        stopSelf();
    }

    @Override public void onTimeout(int startId) { timeout(); }

    @Override public void onDestroy() {
        cancelled = true;
        running = false;
        if (!finished) status("Вхід перервано. Спробуй підключити ChatGPT знову.", false);
        handler.removeCallbacksAndMessages(null);
        ChatGptOAuth ongoing = flow;
        close(ongoing);
        if (worker != null) worker.interrupt();
        stopForeground(STOP_FOREGROUND_REMOVE);
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    private static void close(ChatGptOAuth attempt) {
        if (attempt == null) return;
        try { attempt.close(); } catch (IOException ignored) { }
    }

    private static void notify(ResultReceiver receiver, int code, String value) {
        if (receiver == null) return;
        Bundle result = new Bundle();
        result.putString(VALUE, value);
        receiver.send(code, result);
    }
}
