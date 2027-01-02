package com.xenoamess.cyan_potion.laevateinn.reading;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.reading.ItchAccountService.Failure;
import com.xenoamess.cyan_potion.laevateinn.reading.ItchAccountService.Reason;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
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
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import static java.nio.charset.StandardCharsets.ISO_8859_1;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/** Synthetic loopback endpoints and isolated player profiles. No external connection or interactive browser. */
@Timeout(15)
class ItchAccountServiceTest {
    private static final String CLIENT = "sample-client";
    private static final String TOKEN = "sample-bearer+123/abc=";
    private static final String SCOPE = "profile:me profile:owned game:view:uploads";
    private static final String GRANT = """
            {"access_token":"%s","token_type":"bearer","scope":"%s"}
            """.formatted(TOKEN, SCOPE);
    private record Request(String method, String uri, String auth, String contentType, Map<String, String> form) {}

    @TempDir Path profile;
    private final List<Request> requests = new CopyOnWriteArrayList<>();
    private final List<URI> links = new CopyOnWriteArrayList<>();
    private final List<HttpResponse<String>> callbacks = new CopyOnWriteArrayList<>();
    private final List<ItchAccountService> accounts = new ArrayList<>();
    private HttpServer server;
    private HttpClient browser;
    private URI api;
    private volatile String tokenResponse = GRANT;
    private volatile String profileResponse = """
            {"user":{"username":"reader","id":12345,"display_name":"First Reader"}}
            """;
    private volatile int profileStatus = 200;
    private volatile int revokeStatus = 200;
    private final CompletableFuture<Void> checking = new CompletableFuture<>();
    private volatile CompletableFuture<Void> profileGate = CompletableFuture.completedFuture(null);

    @BeforeEach void start() throws Exception {
        browser = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY).build();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        api = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
        server.createContext("/", this::answer);
        server.start();
    }

    @AfterEach void stop() {
        accounts.forEach(ItchAccountService::close);
        profileGate.complete(null);
        server.stop(0);
        browser.close();
    }

    private void answer(HttpExchange exchange) throws IOException {
        try (exchange) {
            var headers = exchange.getRequestHeaders();
            requests.add(new Request(exchange.getRequestMethod(), exchange.getRequestURI().toString(),
                    headers.getFirst("Authorization"), headers.getFirst("Content-Type"),
                    parse(new String(exchange.getRequestBody().readAllBytes(), UTF_8))));
            String path = exchange.getRequestURI().getPath();
            if (path.equals("/profile")) {
                checking.complete(null);
                profileGate.join();
            }
            int status = switch (path) {
                case "/profile" -> profileStatus;
                case "/oauth/revoke" -> revokeStatus;
                case "/oauth/token" -> 200;
                default -> 404;
            };
            byte[] body = switch (path) {
                case "/profile" -> profileResponse.getBytes(UTF_8);
                case "/oauth/token" -> tokenResponse.getBytes(UTF_8);
                default -> (status == 200 ? "{}" : TOKEN).getBytes(UTF_8);
            };
            if (status == 307) exchange.getResponseHeaders().set("Location", api + "/unexpected");
            exchange.sendResponseHeaders(status, body.length);
            exchange.getResponseBody().write(body);
        }
    }

    private static Map<String, String> parse(String query) {
        if (query.isEmpty()) return Map.of();
        var fields = new HashMap<String, String>();
        for (String pair : query.split("&")) {
            String[] parts = pair.split("=", 2);
            fields.put(URLDecoder.decode(parts[0], UTF_8), URLDecoder.decode(parts[1], UTF_8));
        }
        return fields;
    }

    private ItchAccountService account(String client, ItchLogin.Browser open, Duration timeout) {
        var account = new ItchAccountService(profile, HttpClient.Builder.NO_PROXY, client, api, link -> {
            links.add(link);
            open.open(link);
        }, timeout);
        accounts.add(account);
        return account;
    }

    private ItchAccountService account() {
        return account(CLIENT, link -> redirect(link, "?code=abc%2B123%3D&state=$state"), Duration.ofSeconds(5));
    }

    private void redirect(URI link, String suffix) throws IOException, InterruptedException {
        var fields = parse(link.getRawQuery());
        var uri = URI.create(fields.get("redirect_uri") + suffix.replace("$state", fields.get("state")));
        assertEquals("127.0.0.1", uri.getHost());
        callbacks.add(browser.send(HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(3)).build(),
                HttpResponse.BodyHandlers.ofString()));
    }

    @Test void codeFlowUsesFreshPkceProfileAndFormRevocation() throws Exception {
        var auth = account();
        assertTrue(auth.configured());
        assertFalse(auth.connected());
        auth.connect();
        assertEquals(12345, auth.accountId());
        assertEquals("reader", auth.username());
        assertEquals(TOKEN, auth.accessToken());
        assertFalse(auth.remembered());
        assertFalse(Files.exists(profile.resolve("itch-login")));
        assertFalse(auth.toString().contains(TOKEN));
        URI link = links.getFirst();
        assertEquals("https://itch.io/user/oauth", link.toString().split("\\?")[0]);
        var fields = parse(link.getRawQuery());
        assertEquals(7, fields.size());
        assertEquals(CLIENT, fields.get("client_id"));
        assertEquals("code", fields.get("response_type"));
        assertEquals("S256", fields.get("code_challenge_method"));
        assertEquals(SCOPE, fields.get("scope"));
        assertTrue(fields.get("redirect_uri").matches("http://127\\.0\\.0\\.1:[1-9][0-9]+/callback"));
        assertTrue(fields.get("state").matches("[A-Za-z0-9_-]{43}"));
        Request exchange = requests.getFirst();
        String verifier = exchange.form().get("code_verifier");
        assertTrue(verifier.matches("[A-Za-z0-9_-]{43,128}"));
        assertFalse(link.toString().contains(verifier));
        assertEquals(fields.get("code_challenge"), Base64.getUrlEncoder().withoutPadding().encodeToString(
                MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(UTF_8))));
        assertEquals(new Request("POST", "/oauth/token", null, "application/x-www-form-urlencoded",
                Map.of("client_id", CLIENT, "grant_type", "authorization_code", "code_verifier", verifier,
                        "redirect_uri", fields.get("redirect_uri"), "code", "abc+123=")), exchange);
        assertEquals(new Request("GET", "/profile", "Bearer " + TOKEN, null, Map.of()), requests.get(1));
        auth.disconnect();
        assertEquals(new Request("POST", "/oauth/revoke", null, "application/x-www-form-urlencoded",
                Map.of("token", TOKEN, "client_id", CLIENT)), requests.get(2));
        assertFalse(auth.connected());
        assertEquals(0, auth.accountId());
        assertEquals("", auth.username());
        assertThrows(IllegalStateException.class, auth::accessToken);
        auth.connect();
        var retry = parse(links.getLast().getRawQuery());
        assertNotEquals(fields.get("state"), retry.get("state"));
        assertNotEquals(fields.get("code_challenge"), retry.get("code_challenge"));
    }

    @Test void wrongStateDuplicatesAndMixedResultsNeverConsumeTheListener() throws Exception {
        var auth = account(CLIENT, link -> {
            for (String suffix : List.of("?state=wrong&code=no", "?code=no", "?state=$state",
                    "?state=$state&code=a&code=b", "?state=$state&state=$state&code=no",
                    "?state=$state&code=a&error=access_denied", "?state=$state&code=%00",
                    "?state=$state&code=%FF", "/unexpected?state=$state&code=no")) {
                redirect(link, suffix);
            }
            redirect(link, "?state=$state&code=ok");
        }, Duration.ofSeconds(5));
        auth.connect();
        assertEquals("ok", requests.getFirst().form().get("code"));
        assertEquals(9, callbacks.stream().filter(r -> r.statusCode() == 400).count());
        assertTrue(auth.connected());
    }

    @Test void denialShowsOnlyStaticBilingualInstructionsAndNeverExchanges() throws Exception {
        var received = new CompletableFuture<HttpResponse<String>>();
        var auth = account(CLIENT, link -> {
            redirect(link, "?state=$state&error=access_denied&error_description=private");
            received.complete(callbacks.getFirst());
        }, Duration.ofSeconds(5));
        assertEquals(Reason.DENIED, assertThrows(Failure.class, auth::connect).reason());
        var response = received.get(3, TimeUnit.SECONDS);
        assertEquals(200, response.statusCode());
        assertEquals("no-store", response.headers().firstValue("Cache-Control").orElseThrow());
        assertEquals("no-referrer", response.headers().firstValue("Referrer-Policy").orElseThrow());
        assertTrue(response.headers().firstValue("Content-Security-Policy").orElseThrow().contains("default-src 'none'"));
        assertTrue(response.body().contains("Return to the game"));
        assertTrue(response.body().contains("请返回游戏"));
        assertFalse(response.body().contains("access_denied"));
        assertFalse(response.body().contains(parse(links.getFirst().getRawQuery()).get("state")));
        assertTrue(requests.isEmpty());
    }

    @Test void missingConfigurationAndBrowserDiagnosticsStayPrivate() {
        var disabled = account("", link -> fail(), Duration.ofSeconds(5));
        assertEquals(Reason.UNCONFIGURED, assertThrows(Failure.class, disabled::connect).reason());
        assertTrue(links.isEmpty());
        var failed = account(CLIENT, link -> { throw new IOException(link + TOKEN); }, Duration.ofSeconds(5));
        var failure = assertThrows(Failure.class, failed::connect);
        assertEquals(Reason.BROWSER, failure.reason());
        assertNull(failure.getCause());
        assertFalse(failure.toString().contains(TOKEN));
        assertTrue(requests.isEmpty());
    }

    @Test void stuckBrowserTimesOutAndReleasesThePort() {
        var auth = account(CLIENT, link -> Thread.sleep(Duration.ofMinutes(1)), Duration.ofMillis(400));
        assertEquals(Reason.TIMEOUT, assertThrows(Failure.class, auth::connect).reason());
        assertFalse(auth.connecting());
        assertThrows(IOException.class, () -> redirect(links.getFirst(), "?state=$state&code=late"));
        assertTrue(requests.isEmpty());
    }

    @Test void cancellationRejectsLateCallbackAndAllowsFreshLogin() throws Exception {
        var launched = new CompletableFuture<URI>();
        var auth = account(CLIENT, link -> {
            if (!launched.complete(link)) redirect(link, "?state=$state&code=retry");
        }, Duration.ofSeconds(5));
        var login = new FutureTask<Void>(() -> { auth.connect(); return null; });
        Thread.startVirtualThread(login);
        URI old = launched.get(3, TimeUnit.SECONDS);
        assertTrue(auth.connecting());
        assertThrows(Failure.class, auth::connect);
        auth.cancel();
        var cancelled = assertThrows(ExecutionException.class, () -> login.get(2, TimeUnit.SECONDS));
        assertInstanceOf(InterruptedException.class, cancelled.getCause());
        assertFalse(auth.connected());
        assertFalse(auth.connecting());
        assertThrows(IOException.class, () -> redirect(old, "?state=$state&code=late"));
        auth.connect();
        assertEquals("retry", requests.getFirst().form().get("code"));
    }

    @Test void malformedOrPartialGrantsCannotReachTheProfileEndpoint() {
        for (String grant : List.of(GRANT.replace(SCOPE, "profile:me"), GRANT.replace("bearer\"", "other\""),
                GRANT + "{}", GRANT.replace(TOKEN, "private\\nheader"), "{\"error\":\"" + TOKEN + "\"}")) {
            tokenResponse = grant;
            var auth = account();
            var failure = assertThrows(Failure.class, auth::connect);
            assertEquals(Reason.AUTHORIZATION, failure.reason());
            assertFalse(failure.toString().contains(TOKEN));
            assertNull(failure.getCause());
            assertFalse(auth.connected());
        }
        assertTrue(requests.stream().allMatch(r -> r.uri().equals("/oauth/token")));
    }

    @Test void closeDuringProfileLookupNeverInstallsOrSavesALateLogin() throws Exception {
        profileGate = new CompletableFuture<>();
        var auth = account();
        var login = new FutureTask<Void>(() -> { auth.connect(true); return null; });
        Thread.startVirtualThread(login);
        checking.get(4, TimeUnit.SECONDS);
        auth.close();
        profileGate.complete(null);
        var cancelled = assertThrows(ExecutionException.class, () -> login.get(3, TimeUnit.SECONDS));
        assertInstanceOf(InterruptedException.class, cancelled.getCause());
        assertFalse(auth.remembered());
        assertFalse(auth.connected());
        assertThrows(InterruptedException.class, auth::connect);
        assertFalse(Files.exists(profile.resolve("itch-login")));
    }

    @Test void profileMustBeValidAndBearerNeverFollowsARedirect() {
        profileResponse = "{\"user\":{\"id\":0,\"username\":\"" + TOKEN + "\"}}";
        var auth = account();
        assertEquals(Reason.PROFILE, assertThrows(Failure.class, auth::connect).reason());
        assertFalse(auth.connected());
        profileStatus = 307;
        assertEquals(Reason.PROFILE, assertThrows(Failure.class, auth::connect).reason());
        assertEquals(4, requests.size());
        assertFalse(requests.stream().anyMatch(r -> r.uri().equals("/unexpected")));
    }

    @Test void failedRevocationAlwaysClearsTheLocalSession() throws Exception {
        var auth = account();
        auth.connect();
        revokeStatus = 503;
        var failure = assertThrows(Failure.class, auth::disconnect);
        assertEquals(Reason.REVOKE, failure.reason());
        assertNull(failure.getCause());
        assertFalse(failure.toString().contains(TOKEN));
        assertFalse(auth.connected());
        assertThrows(IllegalStateException.class, auth::accessToken);
    }

    @Test @EnabledOnOs(OS.WINDOWS)
    void optInUsesProtectedStorageAndRechecksProfileWithoutOpeningBrowser() throws Exception {
        var auth = account();
        auth.connect(true);
        assertTrue(auth.remembered());
        Path record = profile.resolve("itch-login/session/renewal.bin");
        assertFalse(new String(Files.readAllBytes(record), ISO_8859_1).contains(TOKEN));
        var rival = account();
        assertEquals(Reason.STORAGE, assertThrows(Failure.class, rival::connect).reason());
        auth.close();
        assertFalse(auth.connected());
        var restored = account();
        assertTrue(restored.remembered());
        assertFalse(restored.connected());
        assertEquals(2, requests.size());
        profileStatus = 503;
        assertEquals(Reason.PROFILE, assertThrows(Failure.class, restored::connect).reason());
        assertTrue(restored.remembered());
        profileStatus = 200;
        restored.connect();
        assertEquals(1, links.size());
        assertEquals("reader", restored.username());
        assertEquals("/profile", requests.getLast().uri());
        restored.disconnect();
        assertFalse(restored.remembered());
        assertEquals(0, Files.size(record));
        assertEquals("/oauth/revoke", requests.getLast().uri());
    }

    @Test @EnabledOnOs(OS.WINDOWS)
    void expiredGrantRequiresANewBrowserLoginAndFreshConsentToRemember() throws Exception {
        var auth = account();
        auth.connect(true);
        auth.close();
        profileStatus = 401;
        var next = account(CLIENT, link -> {
            profileStatus = 200;
            redirect(link, "?state=$state&code=fresh");
        }, Duration.ofSeconds(5));
        next.connect();
        assertEquals(2, links.size());
        assertEquals("fresh", requests.get(3).form().get("code"));
        assertTrue(next.connected());
        assertFalse(next.remembered());
        assertEquals(0, Files.size(profile.resolve("itch-login/session/renewal.bin")));
    }

    @Test @EnabledOnOs(OS.WINDOWS)
    void forgetWithoutRestoringErasesRecordEvenIfRevokeIsOffline() throws Exception {
        var auth = account();
        auth.connect(true);
        auth.close();
        revokeStatus = 503;
        var offline = account();
        assertEquals(Reason.REVOKE, assertThrows(Failure.class, offline::disconnect).reason());
        assertFalse(offline.remembered());
        assertFalse(account().remembered());
        assertEquals(3, requests.size());
        assertEquals(TOKEN, requests.getLast().form().get("token"));
    }
}
