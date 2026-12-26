package com.xenoamess.cyan_potion.laevateinn.auth;

import com.auth0.jwt.JWT;
import com.auth0.jwt.algorithms.Algorithm;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(15)
class ChatGptAuthTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String CLIENT = "oaiapp_fixture";
    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private static Algorithm signer;
    private static String modulus;

    @TempDir Path directory;
    private HttpServer server;
    private URI base;
    private ChatGptAuth auth;
    private volatile Map<String, String> params;
    private final List<Map<String, String>> grants = new CopyOnWriteArrayList<>();
    private volatile Map<String, String> revoked;
    private volatile String subject = "fixture-subject";
    private volatile String scope = "openid resource.invoke chatgpt.tokens.use.direct";
    private volatile int revokeStatus = 200;
    private volatile int lifetime = 3600;
    private volatile int tokenStatus = 200;
    private volatile Map<String, ?> tokenFailure;
    private String callback = "code=abc%2B123&client_id=" + CLIENT;

    @BeforeAll
    static void keys() throws Exception {
        var generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        var pair = generator.generateKeyPair();
        var rsa = (RSAPublicKey) pair.getPublic();
        signer = Algorithm.RSA256(rsa, (RSAPrivateKey) pair.getPrivate());
        modulus = Base64.getUrlEncoder().withoutPadding().encodeToString(rsa.getModulus().toByteArray());
    }

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/.well-known/jwks.json", e -> reply(e, 200, Map.of("keys", List.of(
                Map.of("kid", "fixture", "kty", "RSA", "n", modulus, "e", "AQAB")))));
        server.createContext("/.well-known/openid-configuration", e -> reply(e, 200, Map.of(
                "issuer", OpenAiOidc.ISSUER, "revocation_endpoint", OpenAiOidc.ISSUER + "/api/accounts/oauth/revoke")));
        server.createContext("/api/accounts/oauth/token", this::token);
        server.createContext("/api/accounts/oauth/revoke", e -> {
            revoked = parse(new String(e.getRequestBody().readAllBytes(), UTF_8));
            e.sendResponseHeaders(revokeStatus, -1);
            e.close();
        });
        server.start();
        base = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
        auth = new ChatGptAuth(directory, this::browse, base);
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private void browse(URI url) throws IOException, InterruptedException {
        assertEquals("https://auth.openai.com/api/accounts/authorize", url.toString().split("\\?")[0]);
        params = parse(url.getRawQuery());
        String redirect = params.get("redirect_uri");
        assertTrue(redirect.matches("http://127\\.0\\.0\\.1:[0-9]+/auth/callback"));
        assertEquals(400, get(redirect + "?state=wrong&error=access_denied"));
        String request = redirect + "?state=" + params.get("state") + "&" + callback;
        assertEquals(400, get(request + "&state=again"));
        assertEquals(200, get(request));
    }

    private static int get(String url) throws IOException, InterruptedException {
        return HTTP.send(HttpRequest.newBuilder(URI.create(url)).build(), HttpResponse.BodyHandlers.discarding())
                .statusCode();
    }

    private static Map<String, String> parse(String encoded) {
        var values = new HashMap<String, String>();
        for (String pair : encoded.split("&")) {
            String[] fields = pair.split("=", 2);
            values.put(fields[0], URLDecoder.decode(fields[1], UTF_8));
        }
        return values;
    }

    private void token(HttpExchange e) throws IOException {
        var form = parse(new String(e.getRequestBody().readAllBytes(), UTF_8));
        grants.add(form);
        if (tokenFailure != null) {
            reply(e, tokenStatus, tokenFailure);
        } else if (form.containsKey("refresh_token")) {
            reply(e, 200, Map.of("token_type", "Bearer", "expires_in", 3600,
                    "access_token", "new-access", "refresh_token", "new-refresh"));
        } else {
            String jwt = JWT.create().withKeyId("fixture").withSubject(subject).withAudience(CLIENT)
                    .withIssuer(OpenAiOidc.ISSUER).withIssuedAt(Instant.now()).withExpiresAt(Instant.now().plusSeconds(60))
                    .withClaim("nonce", params.get("nonce")).withClaim("email", "a@example.test").sign(signer);
            reply(e, 200, Map.of("token_type", "Bearer", "id_token", jwt, "expires_in", lifetime,
                    "access_token", "first-access", "refresh_token", "first-refresh", "scope", scope));
        }
    }

    private static void reply(HttpExchange e, int status, Object payload) throws IOException {
        try (e) {
            byte[] bytes = JSON.writeValueAsBytes(payload);
            e.sendResponseHeaders(status, bytes.length);
            e.getResponseBody().write(bytes);
        }
    }

    @Test
    void authenticatesAndRetainsOnlyTheVerifiedRegistrationAcrossRestarts() throws Exception {
        assertEquals(new ChatGptAuth.Account("a@example.test", true), auth.login());
        var first = params;
        assertEquals("dynamic_agent_client", first.get("client_id"));
        assertEquals("Mathematical Days with Dr. Lævateinn", first.get("agent_name_hint"));
        assertEquals("S256", first.get("code_challenge_method"));
        var form = grants.getFirst();
        assertEquals(CLIENT, form.get("client_id"));
        assertEquals("abc+123", form.get("code"));
        assertEquals(first.get("redirect_uri"), form.get("redirect_uri"));
        assertEquals(first.get("code_challenge"), LoopbackLogin.digest(form.get("code_verifier")));
        assertEquals("first-access", auth.accessToken());
        assertTrue(auth.logout());
        assertTrue(auth.account().isEmpty());
        assertThrows(IOException.class, auth::accessToken);
        var saved = Files.readString(directory.resolve("chatgpt-registration.json"));
        assertTrue(saved.contains(CLIENT));
        for (String secret : List.of("first-access", "first-refresh", "eyJhbGci", subject, "a@example.test")) {
            assertFalse(saved.contains(secret));
        }

        auth = new ChatGptAuth(directory, this::browse, base);
        callback = "code=again";
        assertTrue(auth.login().planEnabled());
        assertEquals(first.get("ext_agent_host_id"), params.get("ext_agent_host_id"));
        assertEquals(CLIENT, params.get("client_id"));
        assertFalse(params.containsKey("agent_name_hint"));
        for (String field : List.of("state", "nonce", "code_challenge")) {
            assertNotEquals(first.get(field), params.get(field));
        }
        subject = "someone-else";
        assertThrows(IOException.class, auth::login);
        assertTrue(auth.account().isPresent());
        callback = "code=abc&client_id=another_client";
        assertThrows(IOException.class, auth::login);
        assertEquals(3, grants.size());
    }

    @Test
    void callbackCannotGrantPlanUsageAndDeniedConsentDoesNotExchangeACode() throws Exception {
        callback = "error=access_denied&code=unused";
        assertThrows(IOException.class, auth::login);
        assertTrue(grants.isEmpty());
        callback = "code=abc&client_id=" + CLIENT + "&scope=chatgpt.tokens.use.direct";
        scope = "openid chatgpt.tokens.use.direct.other";
        assertFalse(auth.login().planEnabled());
        assertThrows(IOException.class, auth::accessToken);
        scope = "openid resource.invoke chatgpt.tokens.use.direct";
        assertTrue(auth.login().planEnabled());
        assertEquals("consent", params.get("prompt"));
    }

    @Test
    void serializesRefreshAndRevokesTheRotatedSession() throws Exception {
        lifetime = 30;
        auth.login();
        try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = threads.submit(auth::accessToken);
            var second = threads.submit(auth::accessToken);
            assertEquals("new-access", first.get());
            assertEquals("new-access", second.get());
        }
        assertEquals(2, grants.size());
        assertEquals(Map.of("client_id", CLIENT, "grant_type", "refresh_token", "refresh_token", "first-refresh",
                "resource", "https://api.openai.com/v1"), grants.getLast());
        revokeStatus = 400;
        assertFalse(auth.logout());
        assertTrue(auth.account().isEmpty());
        assertEquals(Map.of("token", "new-refresh", "client_id", CLIENT, "token_type_hint", "refresh_token"), revoked);
    }

    @Test
    void unusableRefreshTokensAreNeverSubmittedTwice() throws Exception {
        lifetime = 10;
        for (String code : List.of("invalid_grant", "invalid_refresh_token", "token_expired",
                "refresh_token_expired", "refresh_token_invalidated", "refresh_token_reused")) {
            tokenFailure = null;
            auth.login();
            if (grants.size() > 1) {
                assertEquals(CLIENT, params.get("client_id"));
            }
            tokenStatus = code.equals("invalid_grant") ? 400 : 401;
            tokenFailure = switch (code) {
                case "refresh_token_reused", "refresh_token_expired" -> Map.of("error", Map.of("code", code));
                case "refresh_token_invalidated" -> Map.of("code", code, "error", "Unauthorized");
                default -> Map.of("error", code);
            };
            int before = grants.size();
            assertThrows(OpenAiOidc.InvalidGrant.class, auth::accessToken, code);
            assertTrue(auth.account().isEmpty(), code);
            assertThrows(IOException.class, auth::accessToken);
            assertEquals(before + 1, grants.size(), code);
        }
    }

    @Test
    void temporaryFailureAndUnrelatedErrorsKeepTheSession() throws Exception {
        lifetime = 10;
        var identity = auth.login();
        tokenStatus = 503;
        tokenFailure = Map.of("error", "refresh_token_reused");
        assertThrows(IOException.class, auth::accessToken);
        tokenStatus = 401;
        tokenFailure = Map.of("detail", "token_expired");
        assertThrows(IOException.class, auth::accessToken);
        tokenFailure = Map.of("error", "invalid_client");
        assertTrue(assertThrows(IOException.class, auth::accessToken).getMessage().contains("配置"));
        assertEquals(identity, auth.account().orElseThrow());
        tokenFailure = null;
        assertEquals("new-access", auth.accessToken());
        assertEquals("first-refresh", grants.getLast().get("refresh_token"));
    }

    @Test
    void disconnectedRefreshKeepsCredentialsForRecovery() throws Exception {
        lifetime = 10;
        var identity = auth.login();
        server.removeContext("/api/accounts/oauth/token");
        server.createContext("/api/accounts/oauth/token", HttpExchange::close);
        assertThrows(IOException.class, auth::accessToken);
        assertEquals(identity, auth.account().orElseThrow());
        server.removeContext("/api/accounts/oauth/token");
        server.createContext("/api/accounts/oauth/token", this::token);
        assertEquals("new-access", auth.accessToken());
    }

    @Test
    void onlyInvalidGrantRestartsTheAuthorizationCodeFlow() {
        tokenStatus = 400;
        tokenFailure = Map.of("error", "refresh_token_reused");
        assertThrows(IOException.class, auth::login);
        assertEquals(1, grants.size());
        tokenFailure = Map.of("error", "invalid_grant");
        assertThrows(OpenAiOidc.InvalidGrant.class, auth::login);
        assertEquals(3, grants.size());
        assertEquals(CLIENT, params.get("client_id"));
        assertNotEquals(grants.get(1).get("code_verifier"), grants.get(2).get("code_verifier"));
    }

    @Test
    void logoutCancelsAPendingBrowserLogin() throws Exception {
        var launched = new CountDownLatch(1);
        var waiting = new ChatGptAuth(directory, uri -> launched.countDown(), base);
        try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            var login = threads.submit(waiting::login);
            launched.await();
            assertThrows(IOException.class, waiting::login);
            assertTrue(waiting.logout());
            assertInstanceOf(InterruptedException.class, assertThrows(ExecutionException.class, login::get).getCause());
        }
        assertTrue(waiting.account().isEmpty());
        assertTrue(grants.isEmpty());
    }

    @Test
    void requiresTheMatchingSignedIdentity() {
        var oidc = new OpenAiOidc(base);
        var claims = JWT.create().withKeyId("fixture").withIssuer(OpenAiOidc.ISSUER).withAudience(CLIENT)
                .withSubject(subject).withClaim("nonce", "actual").withIssuedAt(Instant.now().minusSeconds(120))
                .withExpiresAt(Instant.now().plusSeconds(100));
        String jwt = claims.sign(signer);
        assertThrows(IOException.class, () -> oidc.verify(jwt, CLIENT, "different"));
        assertThrows(IOException.class, () -> oidc.verify(jwt, "unrelated", "actual"));
        assertThrows(IOException.class, () -> oidc.verify(jwt + "A", CLIENT, "actual"));
        String expired = claims.withExpiresAt(Instant.now().minusSeconds(60)).sign(signer);
        assertThrows(IOException.class, () -> oidc.verify(expired, CLIENT, "actual"));
    }
}
