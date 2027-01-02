package com.xenoamess.cyan_potion.laevateinn.auth;

import com.auth0.jwt.JWT;
import com.auth0.jwt.algorithms.Algorithm;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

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
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static java.nio.charset.StandardCharsets.ISO_8859_1;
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
    private final AtomicInteger requests = new AtomicInteger();
    private volatile Map<String, String> params;
    private final List<Map<String, String>> grants = new CopyOnWriteArrayList<>();
    private volatile Map<String, String> revoked;
    private volatile String issuedIdToken;
    private volatile String subject = "fixture-subject";
    private volatile Map<String, ?> profile = Map.of("email", "a@example.test");
    private volatile String scope = "openid resource.invoke chatgpt.tokens.use.direct";
    private volatile int revokeStatus = 200;
    private volatile int lifetime = 3600;
    private volatile boolean issueRefreshToken = true;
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
        endpoint("/.well-known/jwks.json", e -> reply(e, 200, Map.of("keys", List.of(
                Map.of("kid", "fixture", "kty", "RSA", "n", modulus, "e", "AQAB")))));
        endpoint("/.well-known/openid-configuration", e -> reply(e, 200, Map.of(
                "issuer", OpenAiOidc.ISSUER, "revocation_endpoint", OpenAiOidc.ISSUER + "/api/accounts/oauth/revoke")));
        endpoint("/api/accounts/oauth/token", this::token);
        endpoint("/api/accounts/oauth/revoke", e -> {
            revoked = parse(new String(e.getRequestBody().readAllBytes(), UTF_8));
            e.sendResponseHeaders(revokeStatus, -1);
            e.close();
        });
        server.start();
        base = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
        auth = new ChatGptAuth(directory, this::browse, base);
    }

    private void endpoint(String path, HttpHandler handler) {
        server.createContext(path, exchange -> {
            requests.incrementAndGet();
            handler.handle(exchange);
        });
    }

    @AfterEach
    void stop() {
        if (auth != null) auth.disconnect();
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
                    .withClaim("nonce", params.get("nonce")).withPayload(profile).sign(signer);
            issuedIdToken = jwt;
            var tokens = new HashMap<String, Object>(Map.of("token_type", "Bearer", "id_token", jwt,
                    "expires_in", lifetime, "access_token", "first-access", "scope", scope));
            if (issueRefreshToken) tokens.put("refresh_token", "first-refresh");
            reply(e, 200, tokens);
        }
    }

    private static void reply(HttpExchange e, int status, Object payload) throws IOException {
        try (e) {
            byte[] bytes = JSON.writeValueAsBytes(payload);
            e.sendResponseHeaders(status, bytes.length);
            e.getResponseBody().write(bytes);
        }
    }

    private ChatGptAuth remembering() {
        return new ChatGptAuth(directory, this::browse, base, HttpClient.Builder.NO_PROXY, true);
    }

    private void reopen(boolean expected) throws IOException {
        int before = requests.get();
        auth = new ChatGptAuth(directory, uri -> fail("Restore must not open the browser"),
                base, HttpClient.Builder.NO_PROXY, true);
        assertEquals(expected, auth.restore());
        assertEquals(expected, auth.remembered());
        assertEquals(expected, auth.account().isPresent());
        assertEquals(before, requests.get(), "Restoring the local identity must be offline");
    }

    private void assertNoPlaintextCredentials() throws IOException {
        try (var tree = Files.walk(directory)) {
            for (var file : tree.filter(Files::isRegularFile).toList()) {
                if (Files.size(file) == 0) continue; // Windows denies reads of the empty session lock.
                // Preserve bytes in binary files and catch both ASCII and UTF-16 strings.
                String content = new String(Files.readAllBytes(file), ISO_8859_1).replace("\0", "");
                for (String secret : List.of("first-access", "first-refresh", "new-access", "new-refresh",
                        "rotated-access", "rotated-refresh", issuedIdToken, subject, "a@example.test", "Fixture Player")) {
                    assertFalse(content.contains(secret), "A local file contains a plaintext login field");
                }
            }
        }
    }

    @Test @Timeout(45) @EnabledOnOs(OS.WINDOWS)
    void anotherProcessCanRestoreTheSavedLoginOnlyAfterTheOwnerDisconnects() throws Exception {
        auth = remembering();
        auth.login();
        auth.disconnect();
        reopen(true);
        int before = requests.get();
        assertEquals("false", restoreInAnotherProcess());
        assertTrue(auth.remembered());
        auth.disconnect();
        assertEquals("true", restoreInAnotherProcess());
        assertEquals(before, requests.get());
        reopen(true);
        assertTrue(auth.logout());
    }

    private String restoreInAnotherProcess() throws Exception {
        var home = Files.createTempDirectory(directory, "window-");
        var classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        var command = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Duser.home=" + home, "-Djava.io.tmpdir=" + home, "-Djava.awt.headless=true",
                "--enable-native-access=ALL-UNNAMED", "-cp", classpath, RestoreWindow.class.getName(),
                directory.toString(), base.toString());
        for (String name : List.of("TEMP", "TMP", "TMPDIR")) command.environment().put(name, home.toString());
        var child = command.directory(home.toFile()).redirectError(ProcessBuilder.Redirect.INHERIT).start();
        try {
            assertTrue(child.waitFor(15, TimeUnit.SECONDS));
            assertEquals(0, child.exitValue());
            return child.inputReader(UTF_8).readLine();
        } finally {
            if (child.isAlive()) child.destroyForcibly().waitFor();
        }
    }

    public static final class RestoreWindow {
        public static void main(String[] args) {
            var window = new ChatGptAuth(Path.of(args[0]), uri -> { throw new AssertionError(); },
                    URI.create(args[1]), HttpClient.Builder.NO_PROXY, true);
            try {
                System.out.println(window.restore());
            } finally {
                window.disconnect();
            }
        }
    }

    @ParameterizedTest @ValueSource(ints = {200, 400}) @EnabledOnOs(OS.WINDOWS)
    void reopensOfflineRefreshesOnFirstUseAndForgetsOnExplicitLogout(int status) throws Exception {
        profile = Map.of("name", "Fixture Player", "email", "a@example.test");
        auth = remembering();
        var identity = auth.login();
        assertTrue(auth.remembered());
        assertEquals("first-access", auth.accessToken());
        assertNoPlaintextCredentials();
        int before = requests.get();
        auth.disconnect();
        assertTrue(auth.account().isEmpty());
        assertEquals(before, requests.get());
        assertNull(revoked);
        assertNoPlaintextCredentials();

        reopen(true);
        var restored = auth.account().orElseThrow();
        assertEquals(identity, restored);
        assertEquals("Fixture Player", restored.displayName());
        assertEquals("a@example.test", restored.label());
        assertNotSame(identity, restored);
        assertEquals("new-access", auth.accessToken());
        assertEquals("new-access", auth.accessToken());
        assertSame(restored, auth.account().orElseThrow());
        assertEquals(2, grants.size());
        assertEquals("first-refresh", grants.getLast().get("refresh_token"));
        assertNoPlaintextCredentials();
        revokeStatus = status;
        assertEquals(status == 200, auth.logout());
        assertEquals("new-refresh", revoked.get("token"));
        assertFalse(auth.remembered());
        auth.disconnect();
        reopen(false);
        assertThrows(IOException.class, auth::accessToken);
        assertNoPlaintextCredentials();
    }

    @Test @EnabledOnOs(OS.WINDOWS)
    void subjectOnlyDisplayNameStaysProtectedAndOutOfRefreshAndRevocation() throws Exception {
        profile = Map.of();
        auth = remembering();
        assertEquals(subject, auth.login().displayName());
        auth.disconnect();
        reopen(true);
        assertEquals(subject, auth.account().orElseThrow().displayName());
        assertEquals("new-access", auth.accessToken());
        assertNoPlaintextCredentials();
        assertTrue(auth.logout());
        assertFalse(grants.toString().contains(subject));
        assertFalse(revoked.toString().contains(subject));
    }

    @Test @EnabledOnOs(OS.WINDOWS)
    void rotationBeforeCloseReplacesTheRefreshTokenForTheNextWindow() throws Exception {
        lifetime = 1;
        auth = remembering();
        auth.login();
        tokenFailure = Map.of("token_type", "Bearer", "expires_in", 3600,
                "access_token", "rotated-access", "refresh_token", "rotated-refresh");
        Thread.sleep(Duration.ofMillis(1100));
        assertEquals("rotated-access", auth.accessToken());
        assertEquals("first-refresh", grants.getLast().get("refresh_token"));
        auth.disconnect();
        assertNull(revoked);
        assertNoPlaintextCredentials();
        tokenFailure = null;
        reopen(true);
        assertEquals("new-access", auth.accessToken());
        assertEquals(3, grants.size());
        assertEquals("rotated-refresh", grants.getLast().get("refresh_token"));
        assertTrue(auth.logout());
    }

    @Test @EnabledOnOs(OS.WINDOWS)
    void disconnectedRefreshSurvivesRestartButTerminalRejectionRemovesTheSavedGrant() throws Exception {
        auth = remembering();
        auth.login();
        auth.disconnect();
        reopen(true);
        server.removeContext("/api/accounts/oauth/token");
        endpoint("/api/accounts/oauth/token", HttpExchange::close);
        assertThrows(IOException.class, auth::accessToken);
        assertTrue(auth.remembered());
        auth.disconnect();
        assertNoPlaintextCredentials();

        server.removeContext("/api/accounts/oauth/token");
        endpoint("/api/accounts/oauth/token", this::token);
        tokenStatus = 400;
        tokenFailure = Map.of("error", "invalid_grant");
        reopen(true);
        assertThrows(OpenAiOidc.InvalidGrant.class, auth::accessToken);
        assertEquals("first-refresh", grants.getLast().get("refresh_token"));
        assertTrue(auth.account().isEmpty());
        assertFalse(auth.remembered());
        auth.disconnect();
        reopen(false);
        assertThrows(IOException.class, auth::accessToken);
        assertEquals(2, grants.size());
    }

    @Test @EnabledOnOs(OS.WINDOWS)
    void defaultLoginAndAnAccessOnlyReplacementDoNotLeaveRecoverableSessions() throws Exception {
        auth.login();
        assertFalse(auth.remembered());
        auth.disconnect();
        reopen(false);
        auth.disconnect();

        auth = remembering();
        auth.login();
        assertTrue(auth.remembered());
        issueRefreshToken = false;
        assertTrue(auth.login().planEnabled());
        assertFalse(auth.remembered());
        assertEquals("first-access", auth.accessToken());
        auth.disconnect();
        assertNull(revoked);
        reopen(false);
        assertNoPlaintextCredentials();
    }

    @Test
    void choiceIsRequiredBeforeCreatingARegistrationOrStartingLogin() {
        var interactive = new ChatGptAuth(directory);
        var failure = assertThrows(ChatGptAuth.LoginFailure.class, interactive::login);
        assertTrue(failure.getMessage().contains("登录方式"));
        assertFalse(Files.exists(directory.resolve("chatgpt-registration.json")));
    }

    @Test
    void copiedLinkCanCompleteInAnotherLocalBrowserAfterTheHandlerReturns() throws Exception {
        var link = new CompletableFuture<URI>();
        try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            var login = threads.submit(() -> auth.loginWith(link::complete));
            try {
                var url = link.get(5, TimeUnit.SECONDS);
                assertFalse(login.isDone());
                assertTrue(grants.isEmpty());
                assertFalse(url.getRawQuery().contains("code_verifier"));
                browse(url);
                assertTrue(login.get(5, TimeUnit.SECONDS).planEnabled());
            } finally {
                login.cancel(true);
            }
        }
        assertEquals("S256", params.get("code_challenge_method"));
        assertEquals(params.get("code_challenge"), LoopbackLogin.digest(grants.getFirst().get("code_verifier")));
        var saved = Files.readString(directory.resolve("chatgpt-registration.json"));
        for (var field : List.of("state", "nonce", "code_challenge", "redirect_uri")) {
            assertFalse(saved.contains(params.get(field)));
        }
        assertListenerClosed();
    }

    @Test
    void freshLinkOnGrantRetryUsesTheSameChoiceOnlyForThatLogin() throws Exception {
        tokenStatus = 400;
        tokenFailure = Map.of("error", "invalid_grant");
        var links = new CopyOnWriteArrayList<Map<String, String>>();
        assertTrue(auth.loginWith(uri -> {
            links.add(parse(uri.getRawQuery()));
            if (links.size() == 2) tokenFailure = null;
            browse(uri);
        }).planEnabled());
        assertEquals(2, links.size());
        for (String field : List.of("state", "nonce", "code_challenge")) {
            assertNotEquals(links.getFirst().get(field), links.getLast().get(field));
        }
        assertTrue(auth.login().planEnabled());
        assertEquals(2, links.size());
    }

    @Test
    void verifiedNameIsLocalSingleLineTextAndCannotReplaceTheDeviceEmailOrRegistration() throws Exception {
        profile = Map.of("name", " 研究\u202e员\u0000\t 甲\u2028乙\u2029 ", "email", "a@example.test");
        var first = auth.login();
        assertEquals("研究员 甲 乙", first.displayName());
        assertEquals("a@example.test", first.label());
        var registration = Files.readString(directory.resolve("chatgpt-registration.json"));
        for (var text : List.of(registration, first.toString(), JSON.writeValueAsString(first))) {
            assertFalse(text.contains("研究"));
            assertFalse(text.contains(first.label()));
        }

        subject = "same-name-different-account";
        var error = assertThrows(ChatGptAuth.LoginFailure.class, auth::login);
        assertFalse(error.getMessage().contains("研究"));
        assertSame(first, auth.account().orElseThrow());
    }

    @Test
    void missingOrUnsafeProfileFieldsFallBackToEmailThenStableLocalIdentifier() throws Exception {
        profile = Map.of("name", List.of("unusable"), "nickname", "unrelated", "email", "a@example.test");
        assertEquals("a@example.test", auth.login().displayName());
        profile = Map.of("name", "\t\u2066\u2028 ", "email", "a@example.test");
        assertEquals("a@example.test", auth.login().displayName());
        profile = Map.of("nickname", "unrelated", "preferred_username", "unrelated");
        var fallback = auth.login();
        assertEquals(subject, fallback.displayName());
        assertEquals("ChatGPT " + LoopbackLogin.digest(params.get("ext_agent_host_id") + ":" + subject).substring(0, 8),
                fallback.label());
        assertFalse(Files.readString(directory.resolve("chatgpt-registration.json")).contains(subject));
        assertFalse(fallback.toString().contains(subject));
        assertFalse(JSON.writeValueAsString(fallback).contains(subject));
        profile = Map.of("email", "a\u200b@example.test");
        assertEquals(fallback, auth.login());
        profile = Map.of("name", "Fixture Player");
        var named = auth.login();
        assertEquals("Fixture Player", named.displayName());
        assertEquals(fallback.label(), named.label());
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
        var mismatch = assertThrows(ChatGptAuth.LoginFailure.class, auth::login);
        assertTrue(mismatch.getMessage().contains("原账号"));
        assertFalse(mismatch.getMessage().contains(subject));
        assertEquals(saved, Files.readString(directory.resolve("chatgpt-registration.json")));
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
    void actionableLoginFailuresDependOnlyOnErrorCodesAndNeverRestartTheBrowser() throws Exception {
        callback = "error=subscription_sharing_user_not_eligible&error_description=private-contact";
        var restriction = assertThrows(ChatGptAuth.LoginFailure.class, auth::login);
        assertTrue(restriction.getMessage().contains("资格"));
        assertFalse(restriction.getMessage().contains("private"));
        assertTrue(grants.isEmpty());
        callback = "code=fresh&client_id=" + CLIENT;
        tokenStatus = 403;
        tokenFailure = Map.of("error", Map.of("code", "subscription_sharing_user_not_eligible",
                "message", "private-receipt"));
        var failure = assertThrows(ChatGptAuth.LoginFailure.class, auth::login);
        assertEquals("交换授权码失败（HTTP 403）。" + restriction.getMessage(), failure.getMessage());
        assertNull(failure.getCause());
        assertEquals(1, grants.size());
        tokenStatus = 400;
        tokenFailure = Map.of("error", "invalid_scope", "detail", "subscription_sharing_user_not_eligible");
        failure = assertThrows(ChatGptAuth.LoginFailure.class, auth::login);
        assertTrue(failure.getMessage().contains("授权范围"));
        assertFalse(failure.getMessage().contains("资格"));
        assertEquals(2, grants.size());
        tokenStatus = 503;
        tokenFailure = Map.of("error", "invalid_grant", "detail", "private-note");
        failure = assertThrows(ChatGptAuth.LoginFailure.class, auth::login);
        assertTrue(failure.getMessage().contains("稍后"));
        assertFalse(failure.getMessage().contains("private"));
        assertEquals(3, grants.size());
        assertTrue(auth.account().isEmpty());
        tokenFailure = null;
        assertTrue(auth.login().planEnabled());
    }

    @Test
    void withdrawnPlanScopePromptsConsentInsteadOfReusingTheCachedAccessToken() throws Exception {
        lifetime = 10;
        var original = auth.login();
        tokenStatus = 200;
        tokenFailure = Map.of("token_type", "Bearer", "expires_in", 3600,
                "scope", "openid profile", "access_token", "identity-only", "refresh_token", "rotated");
        var failure = assertThrows(ChatGptAuth.LoginFailure.class, auth::accessToken);
        assertTrue(failure.getMessage().contains("授权方案"));
        assertFalse(failure.getMessage().contains("identity-only"));
        assertNotSame(original, auth.account().orElseThrow());
        assertFalse(auth.account().orElseThrow().planEnabled());
        assertFalse(auth.tokenValidity("identity-only").getAsBoolean());
        assertThrows(IOException.class, auth::accessToken);
        assertEquals(2, grants.size());
        tokenFailure = null;
        lifetime = 3600;
        var renewed = auth.login();
        assertTrue(renewed.planEnabled());
        assertNotSame(original, renewed);
        assertEquals("consent", params.get("prompt"));
        assertEquals(CLIENT, params.get("client_id"));
    }

    @Test
    void approvalSurvivesEquivalentScopeRefreshButNeverANewGrantOrNarrowerScope() throws Exception {
        lifetime = 20;
        var initial = auth.login();
        tokenFailure = Map.of("token_type", "Bearer", "expires_in", 30,
                "scope", "chatgpt.tokens.use.direct  openid resource.invoke", "access_token", "rotated");
        assertEquals("rotated", auth.accessToken());
        assertSame(initial, auth.account().orElseThrow());

        // Dropping another scope must invalidate the old approval even with direct usage still enabled.
        tokenFailure = Map.of("token_type", "Bearer", "expires_in", 3600,
                "scope", "openid chatgpt.tokens.use.direct", "access_token", "narrower");
        assertEquals("narrower", auth.accessToken());
        var narrower = auth.account().orElseThrow();
        assertEquals(initial, narrower);
        assertNotSame(initial, narrower);

        tokenFailure = null;
        var fresh = auth.login();
        var again = auth.login();
        assertEquals(initial, fresh);
        assertNotSame(initial, fresh);
        assertEquals(fresh, again);
        assertNotSame(fresh, again);
    }

    @Test
    void tokenValidityIsBoundToTheLoginThatIssuedTheToken() throws Exception {
        var beforeLogin = auth.tokenValidity("first-access");
        auth.login();
        var issued = auth.accessToken();
        int before = requests.get();
        var valid = auth.tokenValidity(issued);
        assertTrue(valid.getAsBoolean());
        assertFalse(beforeLogin.getAsBoolean());
        assertFalse(auth.tokenValidity(null).getAsBoolean());
        assertFalse(auth.tokenValidity("wrong-access").getAsBoolean());
        assertEquals(before, requests.get());

        assertTrue(auth.logout());
        assertFalse(valid.getAsBoolean());
        auth.login();
        var reissued = auth.accessToken();
        assertEquals(issued, reissued, "The fixture deliberately repeats the same token text");
        assertFalse(valid.getAsBoolean());
        var fresh = auth.tokenValidity(reissued);
        assertTrue(fresh.getAsBoolean());
        auth.disconnect();
        assertFalse(fresh.getAsBoolean());
    }

    @Test
    void longPaperStageRenewsBeforeLaunchAndOrdinaryCallsKeepTheirExistingWindow() throws Exception {
        var now = new AtomicReference<>(Instant.now());
        auth = new ChatGptAuth(directory, this::browse, base, HttpClient.Builder.NO_PROXY, false, now::get);
        var account = auth.login();
        var research = ChatGptAuth.TokenUse.RESEARCH;
        var first = auth.accessTokenFor(research);
        var idle = auth.tokenValidity(first, research);
        var regular = auth.tokenValidity(first);
        assertTrue(idle.getAsBoolean());
        assertEquals(1, grants.size());

        now.updateAndGet(t -> t.plusSeconds(15 * 60));
        assertTrue(idle.getAsBoolean(), "a full 45 minutes remains");
        now.updateAndGet(t -> t.plusSeconds(1));
        assertFalse(idle.getAsBoolean());
        assertTrue(regular.getAsBoolean());
        assertEquals(first, auth.accessToken());
        assertEquals(1, grants.size(), "idle checks and ordinary requests do not renew early");

        // Two papers arrive after the idle check. Only the first one needs a renewal.
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var a = executor.submit(() -> auth.accessTokenFor(research));
            var b = executor.submit(() -> auth.accessTokenFor(research));
            assertEquals("new-access", a.get(10, TimeUnit.SECONDS));
            assertEquals(a.get(), b.get(10, TimeUnit.SECONDS));
        }
        assertSame(account, auth.account().orElseThrow());
        assertEquals(2, grants.size());
        assertFalse(regular.getAsBoolean(), "rotation retires the old idle process");
        var fresh = auth.tokenValidity(auth.accessTokenFor(research), research);
        assertTrue(fresh.getAsBoolean());
        now.updateAndGet(t -> t.plusSeconds(60 * 60 - 15 * 60));
        assertFalse(fresh.getAsBoolean());
        assertTrue(auth.tokenValidity("new-access").getAsBoolean(), "past the first grant's expiry");
        assertEquals(2, grants.size());
    }

    @Test
    void shortResearchGrantDoesNotRenewOnEveryDispatch() throws Exception {
        lifetime = 20 * 60;
        var now = new AtomicReference<>(Instant.now());
        auth = new ChatGptAuth(directory, this::browse, base, HttpClient.Builder.NO_PROXY, false, now::get);
        auth.login();
        var research = ChatGptAuth.TokenUse.RESEARCH;
        var first = auth.accessTokenFor(research);
        now.updateAndGet(t -> t.plusSeconds(15 * 60));
        assertEquals(first, auth.accessTokenFor(research));
        assertEquals(1, grants.size());
        now.updateAndGet(t -> t.plusSeconds(1));
        assertNotEquals(first, auth.accessTokenFor(research));
        assertEquals(2, grants.size());
    }

    @Test
    void accessOnlyResearchGrantStillExpiresAtItsActualDeadline() throws Exception {
        issueRefreshToken = false;
        var now = new AtomicReference<>(Instant.now());
        auth = new ChatGptAuth(directory, this::browse, base, HttpClient.Builder.NO_PROXY, false, now::get);
        auth.login();
        var research = ChatGptAuth.TokenUse.RESEARCH;
        var idle = auth.tokenValidity(auth.accessTokenFor(research), research);
        now.updateAndGet(t -> t.plusSeconds(3599));
        assertTrue(idle.getAsBoolean());
        now.updateAndGet(t -> t.plusSeconds(1));
        assertFalse(idle.getAsBoolean());
        assertThrows(IOException.class, () -> auth.accessTokenFor(research));
        assertEquals(1, grants.size());
    }

    @Test
    void tokenValidityRejectsRenewableTokensInsideTheLastMinuteWithoutRefreshing() throws Exception {
        lifetime = 30;
        var account = auth.login();
        tokenFailure = Map.of("token_type", "Bearer", "expires_in", 59,
                "access_token", "new-access", "refresh_token", "short-refresh");
        var issued = auth.accessToken();
        assertEquals(2, grants.size());
        int before = requests.get();
        var expiring = auth.tokenValidity(issued);
        assertFalse(expiring.getAsBoolean());
        assertFalse(expiring.getAsBoolean());
        assertEquals(before, requests.get());

        tokenFailure = null;
        var renewed = auth.accessToken();
        assertEquals(3, grants.size());
        assertEquals("short-refresh", grants.getLast().get("refresh_token"));
        assertSame(account, auth.account().orElseThrow());
        assertEquals(issued, renewed, "The fixture rotates the grant but repeats the access token text");
        assertFalse(expiring.getAsBoolean());
        assertTrue(auth.tokenValidity(renewed).getAsBoolean());
    }

    @Test
    void deletionHonorsTheRegistrationLockAndFinishesLocallyEvenIfRemoteRevocationFails() throws Exception {
        var original = auth.login();
        var valid = auth.tokenValidity(auth.accessToken());
        try (var occupied = new SessionVault(directory)) {
            assertThrows(IOException.class, () -> auth.delete(() -> fail("Cannot remove a busy account")));
            assertTrue(auth.restoreBusy());
            assertSame(original, auth.account().orElseThrow());
            assertTrue(valid.getAsBoolean());
            assertNull(revoked);
        }
        revokeStatus = 400;
        Path registration = directory.resolve("chatgpt-registration.json");
        Path other = Files.writeString(directory.resolve("keep.txt"), "unrelated");
        auth.delete(() -> {
            assertThrows(SessionVault.Busy.class, () -> new SessionVault(directory));
            assertTrue(auth.account().isEmpty());
            assertFalse(valid.getAsBoolean());
            Files.delete(registration);
        });
        assertFalse(auth.restoreBusy());
        assertFalse(Files.exists(registration));
        assertEquals("unrelated", Files.readString(other));
        assertEquals("first-refresh", revoked.get("token"));
    }

    @Test
    void staleDeletionIsRejectedUnderTheLockBeforeTouchingTheGrant() throws Exception {
        var original = auth.login();
        var deletion = new ChatGptAuth.LocalDeletion() {
            @Override public void check() throws IOException {
                assertThrows(SessionVault.Busy.class, () -> new SessionVault(directory));
                throw new IOException("Stale roster");
            }
            @Override public void remove() {
                fail("A newer registration must be preserved");
            }
        };
        assertThrows(IOException.class, () -> auth.delete(deletion));
        assertSame(original, auth.account().orElseThrow());
        assertNull(revoked);
    }

    @Test
    void deletionRefusesAReplacedBindingWithoutRevokingTheCurrentGrant() throws Exception {
        var original = auth.login();
        var file = directory.resolve("chatgpt-registration.json");
        var replaced = Files.readString(file).replace(CLIENT, "other-client");
        Files.writeString(file, replaced);
        assertThrows(ChatGptAuth.LoginFailure.class, () -> auth.delete(() -> fail("Binding changed")));
        assertEquals(replaced, Files.readString(file));
        assertSame(original, auth.account().orElseThrow());
        assertNull(revoked);
    }

    @Test
    void cancelledRegistrationCanBeRemovedAndAFailedRosterWriteCanBeRetried() throws Exception {
        callback = "error=access_denied";
        assertThrows(ChatGptAuth.LoginFailure.class, auth::login);
        Path registration = directory.resolve("chatgpt-registration.json");
        assertThrows(IOException.class, () -> auth.delete(() -> { throw new IOException(); }));
        assertTrue(Files.exists(registration));
        auth.delete(() -> Files.delete(registration));
        assertFalse(Files.exists(registration));
        assertNull(revoked);
    }

    @ParameterizedTest @ValueSource(booleans = {true, false}) @EnabledOnOs(OS.WINDOWS)
    void deletingClearsProtectedRenewalsWithOrWithoutRestoringTheSession(boolean active) throws Exception {
        auth = remembering();
        auth.login();
        assertTrue(auth.remembered());
        if (!active) {
            auth.disconnect();
            auth = new ChatGptAuth(directory, this::browse, base);
        }
        int before = requests.get();
        auth.delete(() -> {
            assertThrows(SessionVault.Busy.class, () -> new SessionVault(directory));
            assertFalse(auth.remembered());
            assertEquals(0, Files.size(directory.resolve("session/renewal.bin")));
        });
        if (active) assertEquals("first-refresh", revoked.get("token"));
        else assertEquals(before, requests.get());
        auth.disconnect();
        reopen(false);
    }

    @Test
    void accessOnlyLogoutClearsLocalSessionWithoutClaimingRemoteRevocation() throws Exception {
        issueRefreshToken = false;
        lifetime = 30;
        assertTrue(auth.login().planEnabled());
        var issued = auth.accessToken();
        assertEquals("first-access", issued);
        int before = requests.get();
        var valid = auth.tokenValidity(issued);
        assertTrue(valid.getAsBoolean());
        assertEquals(before, requests.get());
        assertEquals(1, grants.size());

        assertFalse(auth.logout());
        assertFalse(valid.getAsBoolean());
        assertNull(revoked);
        assertTrue(auth.account().isEmpty());
        assertThrows(IOException.class, auth::accessToken);
        assertEquals(1, grants.size());
    }

    @Test
    void serializesRefreshAndRevokesTheRotatedSession() throws Exception {
        lifetime = 30;
        var original = auth.login();
        try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = threads.submit(auth::accessToken);
            var second = threads.submit(auth::accessToken);
            assertEquals("new-access", first.get());
            assertEquals("new-access", second.get());
        }
        assertSame(original, auth.account().orElseThrow());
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
    void tellsCallbackExchangeAndPublicKeyRejectionApartWithoutPrintingSecrets() throws Exception {
        callback = "error=untrusted-private-error";
        var callbackError = assertThrows(ChatGptAuth.LoginFailure.class, auth::login);
        assertTrue(callbackError.getMessage().contains("浏览器"));
        assertFalse(callbackError.getMessage().contains("private"));
        assertTrue(grants.isEmpty());
        callback = "code=private-code&client_id=" + CLIENT;
        tokenStatus = 403;
        tokenFailure = Map.of("error", Map.of("code", "private-provider-code", "message", "private-code"));
        var grantError = assertThrows(ChatGptAuth.LoginFailure.class, auth::login);
        assertTrue(grantError.getMessage().contains("交换授权码失败（HTTP 403）"));
        assertFalse(grantError.getMessage().contains("private"));
        assertNull(grantError.getCause());
        assertEquals(1, grants.size());
        tokenFailure = null;
        server.removeContext("/.well-known/jwks.json");
        server.createContext("/.well-known/jwks.json", e -> reply(e, 403, Map.of("detail", "private-details")));
        var keysError = assertThrows(ChatGptAuth.LoginFailure.class, auth::login);
        assertTrue(keysError.getMessage().contains("获取登录公钥失败（HTTP 403）"));
        assertFalse(keysError.getMessage().contains("private"));
        assertTrue(auth.account().isEmpty());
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
    void abortedBrowserCannotRestoreLoginEvenWhenItClearsTheInterrupt() throws Exception {
        var received = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var cancelled = new ChatGptAuth(directory, uri -> {
            browse(uri);
            received.countDown();
            awaitNativeLauncher(release);
        }, base);
        try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            var login = threads.submit(cancelled::login);
            try {
                assertTrue(received.await(5, TimeUnit.SECONDS));
                assertTrue(cancelled.logout());
                assertListenerClosed();
            } finally {
                release.countDown();
            }
            assertInstanceOf(InterruptedException.class, assertThrows(ExecutionException.class, login::get).getCause());
        }
        assertTrue(cancelled.account().isEmpty());
        assertTrue(grants.isEmpty());
        assertTrue(auth.login().planEnabled());
    }

    private static void awaitNativeLauncher(CountDownLatch release) {
        while (release.getCount() != 0) {
            try {
                release.await();
            } catch (InterruptedException ignored) {
                // Native launchers can consume interrupts while waiting on their own completion event.
            }
        }
    }

    @Test
    void interruptAloneClosesListenerAndLetsRetryRejectTheEarlierState() throws Exception {
        var launched = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var caller = new AtomicReference<Thread>();
        var recovering = new ChatGptAuth(directory, uri -> {
            if (launched.getCount() != 0) {
                params = parse(uri.getRawQuery());
                launched.countDown();
                awaitNativeLauncher(release);
                return;
            }
            var redirect = parse(uri.getRawQuery()).get("redirect_uri");
            assertEquals(400, get(redirect + "?state=" + params.get("state") + "&error=access_denied"));
            browse(uri);
        }, base);
        try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            var login = threads.submit(() -> {
                caller.set(Thread.currentThread());
                return recovering.login();
            });
            try {
                assertTrue(launched.await(5, TimeUnit.SECONDS));
                caller.get().interrupt();
                var error = assertThrows(ExecutionException.class, () -> login.get(3, TimeUnit.SECONDS));
                assertInstanceOf(InterruptedException.class, error.getCause());
                assertListenerClosed();
                assertTrue(grants.isEmpty());
                assertTrue(recovering.login().planEnabled());
                assertEquals(1, grants.size());
            } finally {
                release.countDown();
                if (!login.isDone()) recovering.logout();
            }
        }
    }

    @Test
    void unvisitedCopiedLinkTimesOutAndStopsAcceptingCallbacks() throws Exception {
        var flow = new LoopbackLogin(Duration.ofSeconds(1));
        var error = assertThrows(ChatGptAuth.LoginFailure.class, () -> flow.authorize(
                uri -> params = parse(uri.getRawQuery()), "local-fixture", null, false));
        assertTrue(error.getMessage().contains("超时"));
        assertFalse(error.getMessage().contains(params.get("state")));
        assertListenerClosed();
    }

    @Test
    void timeoutIncludesStalledBrowserAndReleasesTheListenerBeforeTheBrowserReturns() throws Exception {
        var release = new CountDownLatch(1);
        try {
            var flow = new LoopbackLogin(Duration.ofSeconds(1));
            var error = assertThrows(ChatGptAuth.LoginFailure.class, () -> flow.authorize(uri -> {
                params = parse(uri.getRawQuery());
                awaitNativeLauncher(release);
            }, "local-fixture", null, false));
            assertTrue(error.getMessage().contains("超时"));
            assertFalse(error.getMessage().contains(params.get("state")));
            assertNull(error.getCause());
            assertListenerClosed();
            assertTrue(auth.login().planEnabled());
        } finally {
            release.countDown();
        }
    }

    @Test
    void brokenLocalRegistrationDoesNotEchoPathsOrFieldsAndCanBeRepaired() throws Exception {
        var file = directory.resolve("chatgpt-registration.json");
        String broken = "{\"private-field\":\"private-test-value\"}";
        Files.writeString(file, broken);
        var failure = assertThrows(ChatGptAuth.LoginFailure.class, auth::login);
        assertFalse(failure.getMessage().contains("private"));
        assertFalse(failure.getMessage().contains(directory.toString()));
        assertNull(failure.getCause());
        assertEquals(broken, Files.readString(file));
        assertNull(params);
        Files.delete(file);
        assertTrue(auth.login().planEnabled());
    }

    @Test
    void blankRegistrationFieldsNeverReachTheBrowserAndCanBeRepaired() throws Exception {
        var file = directory.resolve("chatgpt-registration.json");
        for (String field : List.of("client", "subjectHash")) {
            var broken = new HashMap<>(Map.of("host", "urn:uuid:12345678-0000-4000-8000-000000000001",
                    "client", CLIENT, "subjectHash", "fixture-hash"));
            broken.put(field, "  ");
            String saved = JSON.writeValueAsString(broken);
            Files.writeString(file, saved);
            var failure = assertThrows(ChatGptAuth.LoginFailure.class, auth::login);
            assertNull(params);
            assertTrue(grants.isEmpty());
            assertTrue(failure.getMessage().contains("注册记录"));
            assertNull(failure.getCause());
            assertEquals(saved, Files.readString(file));
        }
        Files.delete(file);
        assertTrue(auth.login().planEnabled());
    }

    private void assertListenerClosed() throws IOException {
        var redirect = URI.create(params.get("redirect_uri"));
        try (var socket = new java.net.Socket(java.net.Proxy.NO_PROXY)) {
            assertThrows(IOException.class, () -> socket.connect(new InetSocketAddress("127.0.0.1", redirect.getPort()), 1000));
        }
    }

    @Test
    void busyLoopbackPortReturnsAnActionableHintWithoutChangingOtherLogins() throws Exception {
        var occupied = LoopbackLogin.listen(0);
        occupied.start();
        try {
            var failure = assertThrows(ChatGptAuth.LoginFailure.class, () -> LoopbackLogin.listen(occupied.getAddress().getPort()));
            assertTrue(failure.getMessage().contains("重试"));
            assertNull(failure.getCause());
            assertTrue(auth.login().planEnabled());
            assertNotEquals(occupied.getAddress().getPort(), URI.create(params.get("redirect_uri")).getPort());
        } finally {
            occupied.stop(0);
        }
    }

    @Test
    void browserAndProviderErrorsAreRedactedAndLeaveTheNextLoginAvailable() throws Exception {
        var attempts = new java.util.concurrent.atomic.AtomicInteger();
        var recovering = new ChatGptAuth(directory, uri -> {
            if (attempts.getAndIncrement() == 0) {
                params = parse(uri.getRawQuery());
                throw new IOException("private-local-launch-details " + uri);
            }
            browse(uri);
        }, base);
        for (String result : List.of("", "error=access_denied", "error=private-provider-details", "code=unregistered")) {
            callback = result;
            var failure = assertThrows(ChatGptAuth.LoginFailure.class, recovering::login);
            assertFalse(failure.getMessage().contains("private"));
            assertFalse(failure.getMessage().contains(params.get("state")));
            assertNull(failure.getCause());
            assertListenerClosed();
            assertTrue(recovering.account().isEmpty());
            assertTrue(grants.isEmpty());
        }
        callback = "code=new&client_id=" + CLIENT;
        assertTrue(recovering.login().planEnabled());
    }

    @Test
    void alreadyCancelledLoginDoesNotOpenABrowserOrPersistRegistration() throws Exception {
        try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            var login = threads.submit(() -> {
                Thread.currentThread().interrupt();
                return auth.login();
            });
            assertInstanceOf(InterruptedException.class, assertThrows(ExecutionException.class, login::get).getCause());
        }
        assertNull(params);
        assertFalse(Files.exists(directory.resolve("chatgpt-registration.json")));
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
