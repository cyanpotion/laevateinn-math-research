package com.xenoamess.cyan_potion.laevateinn.network;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.net.ssl.SSLHandshakeException;
import java.io.IOException;
import java.net.ConnectException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class NetworkCheckTest {
    private static final String CONFIG = """
            {"issuer":"https://auth.openai.com","token_endpoint":"https://auth.openai.com/api/accounts/oauth/token",
             "jwks_uri":"https://auth.openai.com/.well-known/jwks.json"}
            """;
    private static final String KEYS = """
            {"keys":[{"kty":"RSA","kid":"private-detail"}]}
            """;
    private static final String PRIVATE = "private-detail";
    private static final Duration TIMEOUT = Duration.ofSeconds(3);
    private final List<HttpRequest> requests = new ArrayList<>();
    private final AtomicInteger incoming = new AtomicInteger();
    private HttpServer server;
    private HttpClient client;
    private URI loopback;
    private volatile String config = CONFIG, keys = KEYS;
    private volatile int configStatus = 200, keysStatus = 200;

    @BeforeEach void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        loopback = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
        server.createContext("/", this::reply);
        server.start();
        client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER)
                .proxy(HttpClient.Builder.NO_PROXY).build();
    }

    @AfterEach void stop() {
        client.shutdownNow();
        server.stop(0);
    }

    private void reply(HttpExchange exchange) throws IOException {
        try (exchange) {
            incoming.incrementAndGet();
            boolean metadata = exchange.getRequestURI().getPath().endsWith("openid-configuration");
            int status = metadata ? configStatus : keysStatus;
            if (status == 307) exchange.getResponseHeaders().set("Location", loopback + "/" + PRIVATE);
            exchange.getResponseHeaders().set("Set-Cookie", "sample=" + PRIVATE);
            byte[] body = (metadata ? config : keys).getBytes(UTF_8);
            exchange.sendResponseHeaders(status, body.length);
            exchange.getResponseBody().write(body);
        }
    }

    private String check() throws InterruptedException {
        return NetworkCheck.check((request, handler) -> {
            requests.add(request);
            // Do not pass a remote address to the transport, even when testing hostile metadata.
            var test = HttpRequest.newBuilder(request, (name, value) -> true)
                    .uri(loopback.resolve(request.uri().getPath())).build();
            return client.sendAsync(test, handler);
        }, TIMEOUT);
    }

    @Test void onlyTwoAnonymousGetRequestsAndNoAccountOrInferenceClaim() throws Exception {
        String result = check();
        assertTrue(result.contains("授权配置 HTTP 200，公钥列表 HTTP 200"), result);
        assertTrue(result.contains("授权服务和公钥可达，尚未验证账号"));
        assertFalse(result.contains(PRIVATE));
        assertEquals(2, incoming.get());
        assertEquals(List.of("https://auth.openai.com/.well-known/openid-configuration",
                "https://auth.openai.com/.well-known/jwks.json"), requests.stream().map(r -> r.uri().toString()).toList());
        for (var request : requests) {
            assertEquals("GET", request.method());
            assertTrue(request.bodyPublisher().isEmpty());
            assertEquals(Map.of("Accept", List.of("application/json")), request.headers().map());
            assertEquals(TIMEOUT, request.timeout().orElseThrow());
        }
    }

    @Test void endpointsAndIssuerMustMatchExactlyAndAnEmptyListCannotPass() throws Exception {
        for (String invalid : List.of(CONFIG.replace("issuer", "other"), CONFIG.replace("/oauth/token", "/oauth/other"),
                CONFIG.replace("jwks.json", "jwks.json?probe=" + PRIVATE),
                CONFIG.replace("\"issuer\":", "\"issuer\":\"wrong\",\"issuer\":"),
                CONFIG + "{}", "<html>" + PRIVATE)) {
            config = invalid;
            String result = check();
            assertTrue(result.contains("授权配置 HTTP 200，公开信息不符"), result);
            assertFalse(result.contains(PRIVATE));
            assertFalse(result.contains("公钥可达"));
        }
        config = CONFIG;
        for (String invalid : List.of("{}", "{\"keys\":[]}", "{\"keys\":{}}", "{\"keys\":[null,{}]}")) {
            keys = invalid;
            assertTrue(check().contains("公钥列表 HTTP 200，公开信息不符"));
        }
        assertEquals(20, incoming.get());
    }

    @Test void keyListNeedsAtLeastOneEntryWithLoginSigningMetadata() throws Exception {
        for (String item : List.of(
                "{\"kty\":\"RSA\",\"kid\":\"private-detail\",\"use\":\"enc\"}",
                "{\"kty\":\"RSA\",\"kid\":\"private-detail\",\"alg\":\"RS512\"}",
                "{\"kty\":\"EC\",\"kid\":\"private-detail\"}",
                "{\"kty\":\"\",\"kid\":\"private-detail\"}",
                "{\"kty\":\"RSA\",\"kid\":\"  \"}", "{\"kty\":\"RSA\"}")) {
            keys = "{\"keys\":[" + item + "]}";
            String result = check();
            assertTrue(result.contains("公钥列表 HTTP 200，公开信息不符"), result);
            assertFalse(result.contains("公钥可达"));
            assertFalse(result.contains(PRIVATE));
        }
        keys = """
                {"keys":[{"kty":"RSA","kid":"other","use":"enc"},
                         {"kty":"RSA","kid":"private-detail","use":"sig","alg":"RS256"}]}
                """;
        String result = check();
        assertTrue(result.contains("授权服务和公钥可达，尚未验证账号"), result);
        assertFalse(result.contains(PRIVATE));
    }

    @Test void statusesAreVisibleWithoutRedirectTargetsOrResponseBodies() throws Exception {
        configStatus = 307;
        keysStatus = 403;
        config = keys = PRIVATE;
        String result = check();
        assertTrue(result.contains("HTTP 307，未跟随重定向"));
        assertTrue(result.contains("HTTP 403"));
        assertTrue(result.contains("未通过"));
        assertFalse(result.contains(PRIVATE));
        assertFalse(result.contains("127.0.0.1"));
        assertEquals(2, incoming.get());
    }

    @Test void responseLimitRejectsOtherwiseValidJson() throws Exception {
        config = CONFIG + " ".repeat(256 << 10);
        String result = check();
        assertTrue(result.contains("授权配置 HTTP 200，响应过大或读取失败"), result);
        assertTrue(result.contains("公钥列表 HTTP 200"));
        assertFalse(result.contains("公钥可达"));
    }

    @Test void timeoutsTlsAndConnectionErrorsDoNotEchoExceptions() throws Exception {
        for (var entry : Map.of(new HttpConnectTimeoutException(PRIVATE), "请求超时",
                new SSLHandshakeException(PRIVATE), "TLS 安全连接失败", new ConnectException(PRIVATE), "无法连接").entrySet()) {
            String result = NetworkCheck.check((request, handler) ->
                    CompletableFuture.failedFuture(new IOException(PRIVATE, entry.getKey())), TIMEOUT);
            assertTrue(result.contains(entry.getValue()), result);
            assertFalse(result.contains(PRIVATE));
        }
        String result = NetworkCheck.check((request, handler) -> {
            throw new IllegalArgumentException(PRIVATE);
        }, TIMEOUT);
        assertTrue(result.contains("无法连接"));
        assertFalse(result.contains(PRIVATE));
    }

    @Test void aStalledBodyHasABoundedWaitAndPendingOperationsAreCancelled() throws Exception {
        var pending = new ArrayList<CompletableFuture<HttpResponse<byte[]>>>();
        String result = NetworkCheck.check((request, handler) -> {
            var next = new CompletableFuture<HttpResponse<byte[]>>();
            pending.add(next);
            return next;
        }, Duration.ofMillis(30));
        assertTrue(result.contains("请求超时"), result);
        assertEquals(2, pending.size());
        assertTrue(pending.stream().allMatch(CompletableFuture::isCancelled));
    }

    @Test void interruptionCancelsAnInFlightCheckWithoutStartingTheSecondRequest() throws Exception {
        var future = new CompletableFuture<HttpResponse<byte[]>>();
        var called = new CountDownLatch(1);
        var count = new AtomicInteger();
        var error = new AtomicReference<Throwable>();
        var worker = Thread.ofVirtual().start(() -> {
            try {
                NetworkCheck.check((request, handler) -> {
                    count.incrementAndGet();
                    called.countDown();
                    return future;
                }, TIMEOUT);
            } catch (Exception failure) {
                error.set(failure);
            }
        });
        assertTrue(called.await(2, TimeUnit.SECONDS));
        worker.interrupt();
        assertTrue(worker.join(Duration.ofSeconds(2)));
        assertInstanceOf(InterruptedException.class, error.get());
        assertTrue(future.isCancelled());
        assertEquals(1, count.get());
    }
}
