package com.listenmeplay.piano;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

final class ChatGptAccounts {
    private static final String KEY_ALIAS = "listenmeplay.chatgpt.v1";
    private static ChatGptAccounts instance;

    record Account(String client, ChatGptApi.Identity identity, ChatGptApi.Tokens tokens) {
        boolean signedIn() { return !tokens.id().isEmpty(); }
        boolean hasPlan() { return signedIn() && !tokens.access().isEmpty() && tokens.planGranted(); }
        String label() {
            if (!identity.email().isEmpty()) return identity.email();
            if (!identity.name().isEmpty()) return identity.name();
            return "ChatGPT · " + client.substring(Math.max(0, client.length() - 6));
        }
    }

    private final SharedPreferences vault;
    private final Map<String, Account> accounts = new LinkedHashMap<>();
    private final Map<String, ChatGptApi.Model> modelCache = new HashMap<>();
    private final Map<String, ChatGptApi.Failure> paused = new HashMap<>();
    private final Map<String, Long> backoff = new HashMap<>();
    private final Object refreshLock = new Object();
    private String active = "";

    static synchronized ChatGptAccounts get(Context context) {
        if (instance == null) instance = new ChatGptAccounts(context.getApplicationContext());
        return instance;
    }

    private ChatGptAccounts(Context context) {
        vault = context.getSharedPreferences("chatgpt_oauth", Context.MODE_PRIVATE);
        load();
    }

    synchronized String host() throws IOException {
        String existing = vault.getString("host", "");
        if (!existing.isEmpty()) return existing;
        String created = "urn:uuid:" + UUID.randomUUID();
        if (!vault.edit().putString("host", created).commit()) throw new IOException("Не вдалося зберегти налаштування входу.");
        return created;
    }

    synchronized List<Account> all() { return List.copyOf(accounts.values()); }
    synchronized Account active() { return accounts.get(active); }
    synchronized Account account(String client) { return accounts.get(client); }
    synchronized String pendingClient() { return vault.getString("pending_client", ""); }

    synchronized void rememberRegistration(String client) throws IOException {
        if (!accounts.containsKey(client) && !vault.edit().putString("pending_client", client).commit()) {
            throw new IOException("Не вдалося зберегти реєстрацію ChatGPT.");
        }
    }
    synchronized ChatGptApi.Model model(String client) { return modelCache.get(client); }
    synchronized boolean paused(String client) { return paused.containsKey(client); }
    synchronized boolean atUsageLimit(String client) {
        ChatGptApi.Failure failure = paused.get(client);
        return failure != null && failure.usageLimit();
    }
    synchronized void resume(String client) { paused.remove(client); backoff.remove(client); }

    synchronized void authorized(Account account) throws IOException, JSONException {
        Account previous = accounts.get(account.client());
        if (previous != null && !previous.identity().subject().equals(account.identity().subject())) {
            throw new IOException("OpenAI повернув інший обліковий запис. Додай його окремо.");
        }
        Map<String, Account> updated = new LinkedHashMap<>(accounts);
        updated.put(account.client(), account);
        save(updated, account.client());
        if (account.client().equals(pendingClient())) vault.edit().remove("pending_client").apply();
        modelCache.remove(account.client());
        resume(account.client());
    }

    synchronized void select(Account account) throws IOException, JSONException {
        if (!accounts.containsKey(account.client())) throw new IOException("Обліковий запис недоступний.");
        save(accounts, account.client());
    }

    boolean signOut(String client) throws IOException, JSONException {
        Account previous;
        synchronized (refreshLock) {
            previous = account(client);
            if (previous == null || !previous.signedIn()) return true;
            replace(previous, new ChatGptApi.Tokens("", "", "", 0, ""));
        }
        if (previous.tokens().refresh().isEmpty()) return true;
        try { ChatGptApi.revoke(client, previous.tokens().refresh()); return true; }
        catch (IOException | JSONException unavailable) { return false; }
    }

    CoachClient.Reply coach(String client, JSONObject report) throws IOException, JSONException {
        synchronized (this) {
            if (paused.containsKey(client)) throw paused.get(client);
            if (backoff.getOrDefault(client, 0L) > System.currentTimeMillis())
                throw new ChatGptApi.Failure(503, "subscription_sharing_usage_unavailable", null);
        }
        ChatGptApi.Tokens tokens = access(client);
        try {
            ChatGptApi.Model model = model(client);
            if (model == null) {
                List<ChatGptApi.Model> available = ChatGptApi.models(tokens.access());
                if (available.isEmpty()) throw new IOException("Для цього облікового запису немає доступної моделі ChatGPT.");
                model = available.stream().filter(item -> "gpt-6.2-sol".equals(item.id())).findFirst().orElse(available.get(0));
                synchronized (this) { modelCache.put(client, model); }
            }
            Account current = account(client);
            if (current == null || !current.hasPlan()) throw new IOException("Підключи план ChatGPT у налаштуваннях.");
            return ChatGptApi.coach(current.tokens().access(), model.id(), report);
        } catch (ChatGptApi.Failure failure) {
            synchronized (this) {
                if (failure.usageLimit() || failure.status == 401 || failure.status == 403 ||
                        "subscription_sharing_user_not_eligible".equals(failure.code)) paused.put(client, failure);
                if (failure.status == 503 || "subscription_sharing_usage_unavailable".equals(failure.code))
                    backoff.put(client, System.currentTimeMillis() + 30_000);
                if (failure.status == 404) modelCache.remove(client);
            }
            throw failure;
        }
    }

    private ChatGptApi.Tokens access(String client) throws IOException, JSONException {
        synchronized (refreshLock) {
            Account selected = account(client);
            if (selected == null || !selected.hasPlan()) throw new IOException("Дозволь використання плану ChatGPT у налаштуваннях.");
            ChatGptApi.Tokens tokens = selected.tokens();
            if (tokens.expiresAt() > System.currentTimeMillis() + 60_000) return tokens;
            if (tokens.refresh().isEmpty()) throw new IOException("Час дії входу минув. Підключи ChatGPT знову.");
            try {
                ChatGptApi.Tokens renewed = ChatGptApi.refresh(client, tokens);
                replace(selected, renewed);
                if (!renewed.planGranted()) throw new IOException("Дозвіл на використання плану ChatGPT відкликано.");
                return renewed;
            } catch (ChatGptApi.Failure failure) {
                if ("invalid_grant".equals(failure.code)) replace(selected, new ChatGptApi.Tokens("", "", "", 0, ""));
                throw failure;
            }
        }
    }

    private synchronized void replace(Account original, ChatGptApi.Tokens tokens) throws IOException, JSONException {
        if (accounts.get(original.client()) != original) throw new IOException("Обліковий запис ChatGPT змінився. Повтори спробу.");
        Map<String, Account> updated = new LinkedHashMap<>(accounts);
        updated.put(original.client(), new Account(original.client(), original.identity(), tokens));
        save(updated, active);
    }

    private void load() {
        String encrypted = vault.getString("profiles", "");
        if (encrypted.isEmpty()) return;
        try {
            String[] parts = encrypted.split("\\.", 2);
            Base64.Decoder decoder = Base64.getDecoder();
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, secret(), new GCMParameterSpec(128, decoder.decode(parts[0])));
            JSONObject data = new JSONObject(new String(cipher.doFinal(decoder.decode(parts[1])), StandardCharsets.UTF_8));
            JSONArray entries = data.getJSONArray("accounts");
            for (int i = 0; i < entries.length(); i++) {
                JSONObject entry = entries.getJSONObject(i);
                String client = entry.getString("client");
                ChatGptApi.Identity identity = new ChatGptApi.Identity(entry.getString("subject"), entry.getString("email"), entry.getString("name"));
                ChatGptApi.Tokens tokens = new ChatGptApi.Tokens(entry.getString("access"), entry.getString("refresh"),
                        entry.getString("id"), entry.getLong("expiry"), entry.getString("scope"));
                accounts.put(client, new Account(client, identity, tokens));
            }
            active = data.getString("active");
        } catch (GeneralSecurityException | IOException | JSONException | RuntimeException unreadable) {
            accounts.clear();
            active = "";
        }
    }

    private void save(Map<String, Account> updated, String selected) throws IOException, JSONException {
        JSONArray entries = new JSONArray();
        for (Account account : updated.values()) {
            ChatGptApi.Tokens tokens = account.tokens();
            entries.put(new JSONObject().put("client", account.client()).put("subject", account.identity().subject())
                    .put("email", account.identity().email()).put("name", account.identity().name())
                    .put("access", tokens.access()).put("refresh", tokens.refresh()).put("id", tokens.id())
                    .put("expiry", tokens.expiresAt()).put("scope", tokens.scope()));
        }
        String data = new JSONObject().put("active", selected).put("accounts", entries).toString();
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, secret());
            Base64.Encoder encoder = Base64.getEncoder();
            String encrypted = encoder.encodeToString(cipher.getIV()) + "." +
                    encoder.encodeToString(cipher.doFinal(data.getBytes(StandardCharsets.UTF_8)));
            if (!vault.edit().putString("profiles", encrypted).commit()) throw new IOException("Не вдалося зберегти вхід у ChatGPT.");
        } catch (GeneralSecurityException failure) { throw new IOException("Не вдалося захистити дані входу на телефоні."); }
        if (accounts != updated) {
            accounts.clear();
            accounts.putAll(updated);
        }
        active = selected;
    }

    private static SecretKey secret() throws GeneralSecurityException, IOException {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        if (store.getKey(KEY_ALIAS, null) instanceof SecretKey existing) return existing;
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build());
        return generator.generateKey();
    }
}
