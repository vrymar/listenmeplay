package com.listenmeplay.piano;

import com.sun.net.httpserver.HttpServer;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.StringReader;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.interfaces.RSAPublicKey;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

public final class ChatGptPlanTest {
    public static void main(String[] args) throws Exception {
        pkce();
        browserCallback();
        browserSeesFailedExchange();
        exchangesFreshCodeAfterInvalidGrant();
        returningClientRejectsDifferentRegistration();
        validatesSignedIdentity();
        retainsOnlyGrantedScopeAndRotatesRefreshToken();
        retainsIdentityWithoutPlanPermission();
        buildsPlanRequest();
        acceptsOnlyCompletedCoaching();
        includesObservedFreePlayRhythm();
        loadsModelCatalogLargerThanAuthResponseLimit();
        acceptsAdviceWithLargeStreamMetadata();
        System.out.println("Passed 13 ChatGPT plan checks.");
    }

    private static void pkce() {
        equal("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM", ChatGptOAuth.challenge(
                "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"));
    }

    private static void browserCallback() throws Exception {
        var executor = Executors.newSingleThreadExecutor();
        try (ChatGptOAuth flow = new ChatGptOAuth("")) {
            URI authorization = flow.authorization("urn:uuid:host-fixture", "", "", false);
            check(authorization.toString().startsWith(ChatGptOAuth.ISSUER + "/api/accounts/authorize?"));
            check(authorization.getQuery().contains("client_id=dynamic_agent_client"));
            check(authorization.getQuery().contains(ChatGptOAuth.PLAN_SCOPE));
            check(authorization.getQuery().contains("redirect_uri=" + flow.redirect));
            var result = executor.submit(() -> flow.await(5_000));
            equal(400, browser(flow.redirect + "?state=wrong&code=bad&client_id=oaiapp_fixture"));
            equal(400, browser(flow.redirect + "?state=" + flow.state + "&state=repeated&code=bad"));
            var navigation = openBrowser(flow.redirect + "?state=" + flow.state + "&code=fixture&client_id=oaiapp_fixture");
            equal(new ChatGptOAuth.Callback("fixture", "oaiapp_fixture"), result.get(5, TimeUnit.SECONDS));
            check(!navigation.isDone());
            flow.complete(true, "ChatGPT plan connected.");
            HttpResponse<String> verified = navigation.get(5, TimeUnit.SECONDS);
            equal(200, verified.statusCode());
            check(verified.body().contains("ChatGPT plan connected."));
            check(verified.body().contains("listenmeplay://chatgpt/return"));
        } finally { executor.shutdownNow(); }
    }

    private static void browserSeesFailedExchange() throws Exception {
        var executor = Executors.newSingleThreadExecutor();
        try (ChatGptOAuth flow = new ChatGptOAuth("")) {
            var validated = executor.submit(() -> flow.await(5_000));
            var navigation = openBrowser(flow.redirect + "?state=" + flow.state + "&code=fixture&client_id=oaiapp_fixture");
            validated.get(5, TimeUnit.SECONDS);
            flow.complete(false, "Code exchange <incomplete>.");
            HttpResponse<String> response = navigation.get(5, TimeUnit.SECONDS);
            equal(502, response.statusCode());
            check(response.body().contains("Code exchange &lt;incomplete&gt;."));
            check(!response.body().contains("ChatGPT plan connected"));
        } finally { executor.shutdownNow(); }
    }

    private static void exchangesFreshCodeAfterInvalidGrant() throws Exception {
        var executor = Executors.newSingleThreadExecutor();
        var requests = new ArrayList<Map<String, String>>();
        HttpServer provider = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 1);
        provider.createContext("/token", exchange -> {
            try (exchange) {
                Map<String, String> payload = decodeForm(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                synchronized (requests) { requests.add(payload); }
                boolean accepted = "fresh+code".equals(payload.get("code"));
                String body = accepted ? "{\"scope\":\"openid profile email\",\"id_token\":\"fixture-identity\"}"
                        : "{\"error\":\"invalid_grant\",\"error_description\":\"Authorization code already used.\"}";
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(accepted ? 200 : 400, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        provider.start();
        String endpoint = "http://127.0.0.1:" + provider.getAddress().getPort() + "/token";
        try (ChatGptOAuth first = new ChatGptOAuth("")) {
            var received = executor.submit(() -> first.await(5_000));
            var originalBrowser = openBrowser(first.redirect + "?state=" + first.state + "&code=used&client_id=oaiapp_saved");
            ChatGptOAuth.Callback initial = received.get(5, TimeUnit.SECONDS);
            try {
                ChatGptApi.exchange(first, initial, endpoint);
                throw new AssertionError("Expected the first authorization code to be rejected");
            } catch (ChatGptApi.Failure failure) {
                check(failure.invalidGrant());
                check(failure.grantDetail.contains("already used"));
            }
            try (ChatGptOAuth retry = new ChatGptOAuth(initial.clientId())) {
                URI authorization = retry.authorization("urn:uuid:host-fixture", "", "", false);
                check(first.continueSignIn(authorization));
                HttpResponse<String> redirect = originalBrowser.get(5, TimeUnit.SECONDS);
                equal(303, redirect.statusCode());
                equal(authorization.toString(), redirect.headers().firstValue("Location").orElseThrow());
                check(authorization.getQuery().contains("client_id=oaiapp_saved"));
                check(!authorization.getQuery().contains("agent_name_hint"));
                check(!first.state.equals(retry.state) && !first.verifier.equals(retry.verifier) && !first.nonce.equals(retry.nonce));

                var receivedFresh = executor.submit(() -> retry.await(5_000));
                equal(400, browser(retry.redirect + "?state=" + first.state + "&code=used"));
                var freshBrowser = openBrowser(retry.redirect + "?state=" + retry.state + "&code=fresh%2Bcode");
                ChatGptOAuth.Callback fresh = receivedFresh.get(5, TimeUnit.SECONDS);
                equal("oaiapp_saved", fresh.clientId());
                equal("fixture-identity", ChatGptApi.exchange(retry, fresh, endpoint).id());
                retry.complete(true, "Signed in.");
                equal(200, freshBrowser.get(5, TimeUnit.SECONDS).statusCode());
                synchronized (requests) {
                    equal(List.of(first.tokenGrant(initial), retry.tokenGrant(fresh)), requests);
                }
            }
        } finally {
            executor.shutdownNow();
            provider.stop(0);
        }
    }

    private static Map<String, String> decodeForm(String body) {
        return java.util.Arrays.stream(body.split("&")).map(field -> field.split("=", 2))
                .collect(Collectors.toMap(pair -> URLDecoder.decode(pair[0], StandardCharsets.UTF_8),
                        pair -> URLDecoder.decode(pair[1], StandardCharsets.UTF_8)));
    }

    private static void returningClientRejectsDifferentRegistration() throws Exception {
        var executor = Executors.newSingleThreadExecutor();
        try (ChatGptOAuth flow = new ChatGptOAuth("oaiapp_existing")) {
            var result = executor.submit(() -> {
                try { flow.await(5_000); return false; }
                catch (IOException expected) { return true; }
            });
            equal(400, browser(flow.redirect + "?state=" + flow.state + "&code=fake&client_id=oaiapp_other"));
            equal(true, result.get(5, TimeUnit.SECONDS));
        } finally { executor.shutdownNow(); }
    }

    private static int browser(String url) throws Exception {
        return HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(3)).build(),
                HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    private static java.util.concurrent.CompletableFuture<HttpResponse<String>> openBrowser(String url) {
        return HttpClient.newHttpClient().sendAsync(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(8)).build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private static void validatesSignedIdentity() throws Exception {
        long now = 1_800_000_000L;
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        KeyPair pair = generator.generateKeyPair();
        RSAPublicKey key = (RSAPublicKey) pair.getPublic();
        JSONObject jwks = new JSONObject().put("keys", new JSONArray().put(new JSONObject().put("kid", "fixture")
                .put("kty", "RSA").put("n", b64(key.getModulus().toByteArray())).put("e", b64(key.getPublicExponent().toByteArray()))));
        String claims = new JSONObject().put("sub", "test-account").put("email", "player@example.invalid")
                .put("iss", ChatGptOAuth.ISSUER).put("aud", "oaiapp_fixture").put("exp", now + 300).put("iat", now)
                .put("nonce", "expected-nonce").toString();
        String input = b64("{\"alg\":\"RS256\",\"kid\":\"fixture\"}".getBytes(StandardCharsets.UTF_8))
                + "." + b64(claims.getBytes(StandardCharsets.UTF_8));
        Signature signature = Signature.getInstance("SHA256withRSA");
        signature.initSign(pair.getPrivate());
        signature.update(input.getBytes(StandardCharsets.US_ASCII));
        byte[] bytes = signature.sign();
        String signed = input + "." + b64(bytes);
        equal("test-account", ChatGptApi.verifyIdentity(signed, "oaiapp_fixture", "expected-nonce", jwks, now).subject());
        fails(() -> ChatGptApi.verifyIdentity(signed, "oaiapp_different", "expected-nonce", jwks, now));
        fails(() -> ChatGptApi.verifyIdentity(signed, "oaiapp_fixture", "different-nonce", jwks, now));
        fails(() -> ChatGptApi.verifyIdentity(signed, "oaiapp_fixture", "expected-nonce", jwks, now + 500));
        bytes[0] ^= 1;
        fails(() -> ChatGptApi.verifyIdentity(input + "." + b64(bytes), "oaiapp_fixture", "expected-nonce", jwks, now));
    }

    private static void buildsPlanRequest() throws Exception {
        JSONObject data = ChatGptApi.coachingRequest("fixture-model", new JSONObject().put("noteCount", 4));
        equal("fixture-model", data.getString("model"));
        equal(false, data.getBoolean("store"));
        equal(true, data.getBoolean("stream"));
        equal(false, data.has("max_output_tokens"));
        equal(4, new JSONObject(data.getJSONArray("input").getJSONObject(0).getString("content")).getInt("noteCount"));
        check(data.getJSONObject("text").getJSONObject("format").getBoolean("strict"));
    }

    private static void retainsOnlyGrantedScopeAndRotatesRefreshToken() throws Exception {
        JSONObject grant = new JSONObject().put("token_type", "Bearer").put("expires_in", 3_600)
                .put("access_token", "access-1").put("refresh_token", "refresh-1").put("id_token", "verified-id")
                .put("scope", "openid offline_access " + ChatGptOAuth.PLAN_SCOPE);
        ChatGptApi.Tokens first = ChatGptApi.tokens(grant, null);
        check(first.planGranted());
        JSONObject response = new JSONObject().put("token_type", "Bearer").put("expires_in", 3_600)
                .put("access_token", "access-2").put("refresh_token", "refresh-2");
        ChatGptApi.Tokens renewed = ChatGptApi.tokens(response, first);
        check(renewed.planGranted());
        equal("refresh-2", renewed.refresh());
        equal("verified-id", renewed.id());
        response.put("scope", "openid offline_access");
        equal(false, ChatGptApi.tokens(response, first).planGranted());
    }

    private static void retainsIdentityWithoutPlanPermission() throws Exception {
        JSONObject grant = new JSONObject().put("id_token", "verified-id").put("scope", "openid profile email");
        ChatGptApi.Tokens identityOnly = ChatGptApi.tokens(grant, null);
        equal("verified-id", identityOnly.id());
        equal("", identityOnly.access());
        equal(false, identityOnly.planGranted());
        grant.remove("scope");
        fails(() -> ChatGptApi.tokens(grant, null));
    }

    private static void acceptsOnlyCompletedCoaching() throws Exception {
        JSONObject lesson = new JSONObject().put("tip", "Play evenly spaced beats.").put("exercise", CoachClient.lessonJson(Lesson.STEPS));
        JSONObject message = new JSONObject().put("type", "output_text").put("text", lesson.toString());
        JSONObject full = new JSONObject().put("type", "response.completed").put("response", new JSONObject()
                .put("output", new JSONArray().put(new JSONObject().put("content", new JSONArray().put(message)))));
        String delta = "data: {\"type\":\"response.output_text.delta\",\"delta\":\"partial\"}\n\n";
        equal("Play evenly spaced beats.", ChatGptApi.readCoachingStream(reader(delta + "data: " + full + "\n\n"), "fixture").tip());
        fails(() -> ChatGptApi.readCoachingStream(reader(delta), "fixture"));
        try {
            ChatGptApi.readCoachingStream(reader(delta + "data: {\"type\":\"response.failed\",\"response\":{\"error\":"
                    + "{\"code\":\"subscription_sharing_usage_limit_exceeded\"}}}\n\n"), "fixture");
            throw new AssertionError("Expected the plan limit to pause requests");
        } catch (ChatGptApi.Failure limit) { check(limit.usageLimit()); }
    }

    private static void includesObservedFreePlayRhythm() throws Exception {
        Phrase.Result played = new Phrase.Result(List.of(new Phrase.Note(60, 70, 0, 100),
                new Phrase.Note(62, 69, 500, 100), new Phrase.Note(64, 71, 1000, 100)), 0, 0);
        Analysis.Summary summary = Analysis.summarize(played, Lesson.FREE);
        JSONObject report = CoachClient.report(Lesson.FREE, played, summary, new JSONArray());
        equal(500, report.getInt("medianInterOnsetMs"));
        equal(100, report.getInt("intervalEvennessPercent"));
        check(!report.has("timingPercent"));
    }

    private static void loadsModelCatalogLargerThanAuthResponseLimit() throws Exception {
        JSONObject model = new JSONObject().put("slug", "fixture-model").put("display_name", "Fixture model")
                .put("visibility", "list").put("unused_provider_metadata", "x".repeat(300_000));
        JSONObject hidden = new JSONObject().put("slug", "hidden-model").put("visibility", "hidden");
        byte[] body = new JSONObject().put("models", new JSONArray().put(model).put(hidden)).toString().getBytes(StandardCharsets.UTF_8);
        HttpServer provider = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 1);
        provider.createContext("/models", exchange -> {
            try (exchange) {
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        provider.start();
        try {
            String endpoint = "http://127.0.0.1:" + provider.getAddress().getPort() + "/models";
            equal(List.of(new ChatGptApi.Model("fixture-model", "Fixture model")), ChatGptApi.models("fixture-token", endpoint));
        } finally { provider.stop(0); }
    }

    private static void acceptsAdviceWithLargeStreamMetadata() throws Exception {
        String longTip = "Play evenly spaced beats. ".repeat(45).trim();
        JSONObject lesson = new JSONObject().put("tip", longTip).put("exercise", CoachClient.lessonJson(Lesson.STEPS));
        JSONObject text = new JSONObject().put("type", "response.output_text.done").put("text", lesson.toString());
        JSONObject terminal = new JSONObject().put("type", "response.completed").put("response",
                new JSONObject().put("unused_provider_metadata", "x".repeat(2_100_000)));
        String done = "event: response.output_text.done\ndata: " + text + "\n\n";
        String completed = "event: response.completed\ndata: " + terminal + "\n\n";
        equal(longTip, ChatGptApi.readCoachingStream(reader(done + completed), "fixture").tip());
        fails(() -> ChatGptApi.readCoachingStream(reader(done), "fixture"));
    }

    private static BufferedReader reader(String text) { return new BufferedReader(new StringReader(text)); }
    private static String b64(byte[] bytes) { return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes); }
    private static void check(boolean condition) { equal(true, condition); }
    private static void equal(Object expected, Object actual) {
        if (!expected.equals(actual)) throw new AssertionError("Expected " + expected + ", got " + actual);
    }

    private interface Failing { void run() throws Exception; }
    private static void fails(Failing action) throws Exception {
        try { action.run(); }
        catch (IOException expected) { return; }
        throw new AssertionError("Expected IOException");
    }
}
