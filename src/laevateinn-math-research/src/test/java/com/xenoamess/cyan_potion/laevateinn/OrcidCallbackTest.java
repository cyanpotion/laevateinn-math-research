package com.xenoamess.cyan_potion.laevateinn;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.Socket;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static org.junit.jupiter.api.Assertions.*;

/** Synthetic browser responses on the fixed loopback port. No ORCID service or account is involved. */
@Timeout(20)
@Execution(ExecutionMode.SAME_THREAD)
final class OrcidCallbackTest {
    private static final String ORIGIN = "https://return.example.test";
    private static final String PATH = "/orcid/complete";
    private static final String HOST = "Host: 127.0.0.1:49328\r\n";
    private static final String SOURCE = "Origin: " + ORIGIN + "\r\n";
    private static final String FORM = "Content-Type: application/x-www-form-urlencoded;charset=UTF-8\r\n";
    private static final String STATE = "fixture-state";
    private static final String VALID = "id_token=fixture%2Etoken&state=" + STATE;
    private static final String DENIED = "state=" + STATE + "&error=access_denied";
    private static final String ID = "0000-0000-0000-0001";

    // Send exact headers, including an explicitly mismatched Host, only to our own listener.
    private static String request(String method, String path, String headers, String body) throws IOException {
        try (var socket = new Socket(Proxy.NO_PROXY)) {
            socket.connect(new InetSocketAddress("127.0.0.1", 49328), 3000);
            socket.setSoTimeout(5000);
            var request = method + " " + path + " HTTP/1.1\r\n" + headers
                    + "Connection: close\r\nContent-Length: " + body.length() + "\r\n\r\n" + body;
            socket.getOutputStream().write(request.getBytes(US_ASCII));
            var reply = new String(socket.getInputStream().readAllBytes(), US_ASCII).toLowerCase(Locale.ROOT);
            for (String hidden : List.of(STATE, "fixture.token", "fixture%2etoken", ID, "private-detail")) {
                assertFalse(reply.contains(hidden));
            }
            return reply;
        }
    }

    private static String post(String body) throws IOException {
        return request("POST", PATH, HOST + SOURCE + FORM, body);
    }

    @Test void oneVerifiedIdentifierAndNoTokenReachesTheWaitingCaller() throws Exception {
        var checks = new AtomicInteger();
        try (var callback = OrcidCallback.listen(ORIGIN, STATE, token -> {
            checks.incrementAndGet();
            if (!token.equals("fixture.token")) throw new IOException("private-detail");
            return ID;
        })) {
            String preflight = "Access-Control-Request-Method: POST\r\nAccess-Control-Request-Headers: content-type\r\n";
            String allowed = request("OPTIONS", PATH, HOST + SOURCE + preflight
                    + "Access-Control-Request-Private-Network: true\r\n", "");
            assertTrue(allowed.startsWith("http/1.1 204 "));
            assertTrue(allowed.contains("access-control-allow-origin: " + ORIGIN));
            assertTrue(allowed.contains("access-control-allow-headers: content-type"));
            assertTrue(allowed.contains("access-control-allow-methods: post"));
            assertTrue(allowed.contains("access-control-allow-private-network: true"));
            assertFalse(allowed.contains("allow-credentials"));
            assertFalse(request("OPTIONS", PATH, HOST + SOURCE + preflight, "").contains("allow-private-network"));
            assertTrue(request("OPTIONS", PATH, HOST + SOURCE + preflight.replace("POST", "GET"), "")
                    .startsWith("http/1.1 403 "));
            assertEquals(0, checks.get());

            assertTrue(post("state=" + STATE + "&id_token=invalid").startsWith("http/1.1 400 "));
            String accepted = post(VALID);
            assertTrue(accepted.startsWith("http/1.1 200 "));
            assertTrue(accepted.contains("access-control-allow-origin: " + ORIGIN));
            assertTrue(accepted.contains("cache-control: no-store"));
            assertTrue(accepted.endsWith("\r\n\r\n"));
            assertTrue(post(VALID).startsWith("http/1.1 409 "));
            assertTrue(post(DENIED).startsWith("http/1.1 409 "));
            assertEquals(ID, callback.await());
            assertEquals(2, checks.get());
        }
    }

    @Test void wrongEndpointOrFormCannotConsumeTheFollowingDenial() throws Exception {
        var checks = new AtomicInteger();
        try (var callback = OrcidCallback.listen(ORIGIN, STATE, _ -> {
            checks.incrementAndGet();
            return ID;
        })) {
            for (var headers : List.of(HOST, HOST + SOURCE + SOURCE, HOST + "Origin: null\r\n",
                    HOST + SOURCE.replace("https:", "http:"), HOST + SOURCE.replace(".test", ".test.invalid"),
                    HOST.replace("127.0.0.1", "localhost") + SOURCE, HOST.replace("49328", "1") + SOURCE)) {
                String refused = request("POST", PATH, headers + FORM, VALID);
                assertTrue(refused.startsWith("http/1.1 4"));
                assertFalse(refused.contains("access-control-allow-origin"));
            }
            for (var path : List.of(PATH + "/", PATH + "?q=1", "/orcid/%63omplete", "/orcid/../orcid/complete",
                    "http://127.0.0.1:49328" + PATH)) {
                assertTrue(request("POST", path, HOST + SOURCE + FORM, VALID).startsWith("http/1.1 4"));
            }
            assertTrue(request("GET", PATH, HOST + SOURCE + FORM, "").startsWith("http/1.1 4"));
            for (var type : List.of("", FORM + FORM, "Content-Type: text/plain\r\n", FORM.replace("UTF-8", "UTF-16"))) {
                assertTrue(request("POST", PATH, HOST + SOURCE + type, VALID).startsWith("http/1.1 4"));
            }
            for (var form : List.of("", "id_token=only", "state=other&id_token=x", DENIED + "&id_token=x",
                    VALID + "&", VALID + "&more=x", VALID + "&st%61te=" + STATE, VALID + "&id_token=again",
                    "state=" + STATE + "&state=" + STATE, "state=" + STATE + "&error=anything",
                    "state=" + STATE + "&id_token=", "state=" + STATE + "&id_token=%ZZ",
                    "state=" + STATE + "&id_token=%C0%AF", "state=" + STATE + "&id_token=x%00",
                    "state=" + STATE + "&id_token=" + "x".repeat(32 * 1024))) {
                assertTrue(post(form).startsWith("http/1.1 4"));
            }
            assertTrue(post(DENIED).startsWith("http/1.1 200 "));
            assertEquals("", callback.await());
            assertEquals(0, checks.get());
        }
    }

    @Test void closingTheListenerCancelsWaitingAndAnInFlightCheckAndFreesThePort() throws Exception {
        var started = new CountDownLatch(1);
        var interrupted = new CountDownLatch(1);
        try (var threads = Executors.newVirtualThreadPerTaskExecutor();
             var callback = OrcidCallback.listen(ORIGIN, STATE, _ -> {
                 started.countDown();
                 try {
                     new CountDownLatch(1).await();
                     return ID;
                 } finally {
                     interrupted.countDown();
                 }
             })) {
            var waiting = threads.submit(callback::await);
            threads.submit(() -> post(VALID));
            assertTrue(started.await(5, TimeUnit.SECONDS));
            assertTrue(post(DENIED).startsWith("http/1.1 409 "));
            callback.close();
            assertEquals("", waiting.get(5, TimeUnit.SECONDS));
            assertTrue(interrupted.await(5, TimeUnit.SECONDS));
        }
        try (var next = OrcidCallback.listen(ORIGIN, STATE, _ -> ID)) {
            assertTrue(post(VALID).startsWith("http/1.1 200 "));
            assertEquals(ID, next.await());
        }
    }

    @Test void aPartialBodyCannotBlockTheBrowserOrLoseItsAcknowledgement() throws Exception {
        try (var threads = Executors.newVirtualThreadPerTaskExecutor();
             var callback = OrcidCallback.listen(ORIGIN, STATE, _ -> ID);
             var pending = new Socket(Proxy.NO_PROXY)) {
            pending.connect(new InetSocketAddress("127.0.0.1", 49328), 3000);
            pending.getOutputStream().write(("POST " + PATH + " HTTP/1.1\r\n" + HOST + SOURCE + FORM
                    + "Content-Length: 100\r\n\r\nstate=").getBytes(US_ASCII));
            var waiting = threads.submit(callback::await);
            assertTrue(post(VALID).startsWith("http/1.1 200 "));
            assertEquals(ID, waiting.get(5, TimeUnit.SECONDS));
        }
    }

    @Test void configurationMustNameAnExactHttpsOriginAndNonemptyState() {
        for (String origin : List.of("http://example.test", "null", "*", "https://example.test/",
                "https://example.test/path", "https://user@example.test", "https://example.test?state=x",
                "https://example.test#bad", "https://example.test:65536")) {
            assertThrows(IOException.class, () -> OrcidCallback.listen(origin, STATE, _ -> ID));
        }
        assertThrows(IOException.class, () -> OrcidCallback.listen(ORIGIN, "", _ -> ID));
    }
}
