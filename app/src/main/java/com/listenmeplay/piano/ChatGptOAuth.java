package com.listenmeplay.piano;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

final class ChatGptOAuth implements Closeable {
    static final String ISSUER = "https://auth.openai.com", RESOURCE = "https://api.openai.com/v1";
    static final String DYNAMIC_CLIENT = "dynamic_agent_client", PLAN_SCOPE = "chatgpt.tokens.use.direct";
    private static final String SCOPES = "openid profile email offline_access resource.invoke " + PLAN_SCOPE;
    private static final String CALLBACK = "/auth/callback";
    private static final SecureRandom RANDOM = new SecureRandom();

    record Callback(String code, String clientId) {}

    final String state = random(), nonce = random(), verifier = random();
    final String redirect;
    private final ServerSocket listener;
    private final String clientId;
    private final AtomicReference<Socket> accepted = new AtomicReference<>();

    ChatGptOAuth(String existingClient) throws IOException {
        clientId = existingClient.isEmpty() ? DYNAMIC_CLIENT : existingClient;
        listener = new ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"));
        redirect = "http://127.0.0.1:" + listener.getLocalPort() + CALLBACK;
    }

    URI authorization(String host, String idHint, String loginHint, boolean consent) {
        Map<String, String> parameters = new LinkedHashMap<>(Map.of(
                "client_id", clientId, "ext_agent_host_id", host, "response_type", "code",
                "redirect_uri", redirect, "scope", SCOPES, "resource", RESOURCE,
                "state", state, "nonce", nonce, "code_challenge_method", "S256",
                "code_challenge", challenge(verifier)));
        if (DYNAMIC_CLIENT.equals(clientId)) parameters.put("agent_name_hint", "Listen Me Play");
        else {
            if (!idHint.isEmpty()) parameters.put("id_token_hint", idHint);
            if (!loginHint.isEmpty()) parameters.put("login_hint", loginHint);
            if (consent) parameters.put("prompt", "consent");
        }
        return URI.create(ISSUER + "/api/accounts/authorize?" + form(parameters));
    }

    Map<String, String> tokenGrant(Callback callback) {
        return Map.of("grant_type", "authorization_code", "client_id", callback.clientId(),
                "code", callback.code(), "code_verifier", verifier, "redirect_uri", redirect, "resource", RESOURCE);
    }

    Callback await(long timeoutMs) throws IOException {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        while (!listener.isClosed()) {
            long remaining = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
            if (remaining <= 0) break;
            listener.setSoTimeout((int) remaining);
            Socket browser = listener.accept();
            boolean retained = false;
            try {
                browser.setSoTimeout((int) Math.min(remaining, 2_000));
                String line;
                try { line = requestLine(browser, deadline); }
                catch (IOException malformed) { continue; }
                Map<String, String> parameters;
                try { parameters = callbackParameters(line); }
                catch (IllegalArgumentException invalid) { reject(browser); continue; }
                if (!MessageDigest.isEqual(state.getBytes(StandardCharsets.UTF_8),
                        parameters.getOrDefault("state", "").getBytes(StandardCharsets.UTF_8))) {
                    reject(browser);
                    continue;
                }
                if (parameters.containsKey("error")) {
                    reject(browser);
                    throw new IOException("ChatGPT sign-in was canceled or access was denied.");
                }
                String issued = parameters.getOrDefault("client_id", clientId);
                String code = parameters.getOrDefault("code", "");
                if (code.isEmpty() || !issued.matches("oaiapp_[A-Za-z0-9_-]+") ||
                        (!DYNAMIC_CLIENT.equals(clientId) && !clientId.equals(issued))) {
                    reject(browser);
                    throw new IOException("ChatGPT returned an incomplete registration. Try signing in again.");
                }
                accepted.set(browser);
                if (listener.isClosed()) throw new IOException("Sign-in canceled.");
                retained = true;
                return new Callback(code, issued);
            } finally { if (!retained) browser.close(); }
        }
        throw new SocketTimeoutException("ChatGPT sign-in timed out. Start again.");
    }

    private static String requestLine(Socket browser, long deadline) throws IOException {
        BufferedInputStream input = new BufferedInputStream(browser.getInputStream());
        ByteArrayOutputStream line = new ByteArrayOutputStream();
        String firstLine = null;
        for (int i = 0; i < 16_384 && System.nanoTime() < deadline; i++) {
            int ch = input.read();
            if (ch < 0) break;
            if (ch != '\n') { line.write(ch); continue; }
            String text = line.toString(StandardCharsets.US_ASCII.name()).trim();
            if (firstLine == null) firstLine = text;
            else if (text.isEmpty()) return firstLine;
            line.reset();
        }
        throw new IOException("Callback request was incomplete.");
    }

    private static Map<String, String> callbackParameters(String line) throws IOException {
        String[] request = line.split(" ");
        if (request.length != 3 || !"GET".equals(request[0]) || !request[2].startsWith("HTTP/"))
            throw new IllegalArgumentException();
        URI target = URI.create(request[1]);
        if (target.isAbsolute() || !CALLBACK.equals(target.getRawPath()) || target.getRawQuery() == null)
            throw new IllegalArgumentException();
        Map<String, String> parameters = new LinkedHashMap<>();
        for (String pair : target.getRawQuery().split("&")) {
            String[] value = pair.split("=", 2);
            if (value.length != 2) throw new IllegalArgumentException();
            String name = URLDecoder.decode(value[0], StandardCharsets.UTF_8.name());
            if (parameters.put(name, URLDecoder.decode(value[1], StandardCharsets.UTF_8.name())) != null)
                throw new IllegalArgumentException();
        }
        return parameters;
    }

    void complete(boolean ok, String message) {
        Socket browser = accepted.getAndSet(null);
        if (browser == null) return;
        try (browser) { respond(browser, ok ? "200 OK" : "502 Bad Gateway", message); }
        catch (IOException browserClosed) { }
    }

    boolean continueSignIn(URI authorization) {
        if (!"https".equals(authorization.getScheme()) || !"auth.openai.com".equals(authorization.getHost())
                || authorization.getUserInfo() != null || authorization.getPort() != -1
                || authorization.getFragment() != null || !"/api/accounts/authorize".equals(authorization.getRawPath())) {
            throw new IllegalArgumentException("Unexpected authorization endpoint");
        }
        Socket browser = accepted.getAndSet(null);
        if (browser == null) return false;
        try (browser) {
            writePage(browser, "303 See Other", "Location: " + authorization.toASCIIString() + "\r\n",
                    "Requesting a new ChatGPT sign-in code…");
            return true;
        } catch (IOException browserClosed) { return false; }
    }

    private static void reject(Socket browser) {
        respond(browser, "400 Bad Request", "Sign-in could not be confirmed. Return to Listen Me Play.");
    }

    private static void respond(Socket browser, String status, String message) {
        try { writePage(browser, status, "", message); }
        catch (IOException browserClosed) { }
    }

    private static void writePage(Socket browser, String status, String additionalHeaders, String message) throws IOException {
        String safe = message.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
        byte[] body = ("<!doctype html><html lang=en><meta charset=utf-8>"
                + "<meta name=viewport content='width=device-width,initial-scale=1'>"
                + "<title>Listen Me Play</title><h1>Listen Me Play</h1><p>" + safe + "</p>"
                + "<p><a href='listenmeplay://chatgpt/return'>Open Listen Me Play</a></p></html>").getBytes(StandardCharsets.UTF_8);
        String headers = "HTTP/1.1 " + status + "\r\n"
                + "Content-Type: text/html; charset=utf-8\r\nContent-Length: " + body.length + "\r\n"
                + "Cache-Control: no-store\r\nReferrer-Policy: no-referrer\r\nContent-Security-Policy: default-src 'none'\r\n"
                + additionalHeaders + "Connection: close\r\n\r\n";
        browser.getOutputStream().write(headers.getBytes(StandardCharsets.US_ASCII));
        browser.getOutputStream().write(body);
    }

    static String form(Map<String, String> parameters) {
        return parameters.entrySet().stream().map(item -> encode(item.getKey()) + "=" + encode(item.getValue()))
                .collect(java.util.stream.Collectors.joining("&"));
    }

    private static String encode(String value) {
        try { return URLEncoder.encode(value, StandardCharsets.UTF_8.name()); }
        catch (java.io.UnsupportedEncodingException impossible) { throw new IllegalStateException(impossible); }
    }

    private static String random() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    static String challenge(String verifier) {
        try {
            return Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256")
                    .digest(verifier.getBytes(StandardCharsets.US_ASCII)));
        } catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }

    @Override public void close() throws IOException {
        try { listener.close(); }
        finally {
            Socket browser = accepted.getAndSet(null);
            if (browser != null) browser.close();
        }
    }
}
