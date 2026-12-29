package com.xenoamess.cyan_potion.laevateinn.inference;

import com.xenoamess.cyan_potion.laevateinn.budget.BudgetLog;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity.Phase;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity.Receipt;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Progress;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.StreamCause;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.StreamStop;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import javax.net.ssl.SSLException;
import javax.net.ssl.SSLHandshakeException;
import javax.net.ssl.SSLProtocolException;
import java.io.DataInputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.cert.CertificateException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntSupplier;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(20)
final class ResponseTlsStopTest {
    @Test void onlyTheExactLocalHandshakeEofChainIsRecoverable() {
        String eof = "Remote host terminated the handshake";
        var inner = new SSLHandshakeException(eof);
        assertTrue(ResponseTransport.handshakeEof(new SSLHandshakeException(eof, inner)));
        assertFalse(ResponseTransport.handshakeEof(inner));
        assertFalse(ResponseTransport.handshakeEof(new SSLException(eof, inner)));
        assertFalse(ResponseTransport.handshakeEof(new SSLHandshakeException(eof + " private", inner)));
        assertFalse(ResponseTransport.handshakeEof(new SSLHandshakeException(eof, new SSLProtocolException(eof))));
        assertFalse(ResponseTransport.handshakeEof(new SSLHandshakeException(eof,
                new SSLHandshakeException("Received fatal alert: handshake_failure"))));
        assertFalse(ResponseTransport.handshakeEof(new SSLHandshakeException(eof,
                new SSLHandshakeException(eof, new CertificateException("private")))));
    }

    @Test void closedHandshakeReconnectsOnlyWhileTheSameGrantRemainsValid(@TempDir Path profile) throws Exception {
        var ids = List.of(UUID.randomUUID(), UUID.randomUUID());
        var phases = new ArrayList<Phase>();
        var progress = new ArrayList<Progress>();
        var stops = new ArrayList<StreamStop>();
        var receipts = new ArrayList<Receipt>();
        var revoked = new IOException("synthetic revocation");
        var observer = new ResponsesClient.StreamObserver() {
            @Override public UUID clientRequestId() { return ids.getFirst(); }
            @Override public void activity(Phase phase) { phases.add(phase); }
            @Override public void receipt(Receipt receipt) { receipts.add(receipt); }
            @Override public void stopped(StreamStop stop) { stops.add(stop); }
            @Override public void accept(String text) { fail("unexpected response text"); }
            @Override public UUID beforeReconnect(UUID current, boolean accepted) throws IOException {
                assertFalse(accepted);
                if (current.equals(ids.getFirst())) return ids.getLast();
                assertEquals(ids.getLast(), current);
                throw revoked;
            }
        };
        int attempts = withTlsPeer(false, (base, _) -> {
            try (var client = new ResponsesClient(base, HttpClient.Builder.NO_PROXY)) {
                assertSame(revoked, assertThrows(IOException.class, () -> client.respondRound(
                        "fixture", "chosen", "high", "rules", "question", false, observer, progress::add)));
            }
        });
        assertEquals(2, attempts);
        assertEquals(List.of(Phase.CONNECTING, Phase.RETRYING, Phase.CONNECTING, Phase.RETRYING), phases);
        assertEquals(List.of(Progress.SENDING, Progress.SENDING), progress);
        assertEquals(ids.stream().map(id -> new Receipt(id, "", "", -1)).toList(), receipts);
        assertEquals(ids.stream().map(id -> new StreamStop(id, StreamCause.TLS_INTERRUPTED, true)).toList(), stops);
        for (var stop : stops) {
            BudgetLog.checkpointResponseStop(profile, stop);
            assertEquals(stop, BudgetLog.responseStop(profile, stop.request()).orElseThrow());
            assertTrue(BudgetLog.response(profile, stop.request()).isEmpty());
        }
    }

    @Test void modelRefreshChecksAuthorizationBeforeRetryingAClosedHandshake() throws Exception {
        var revoked = new IOException("synthetic revocation");
        var checks = new ArrayList<Integer>();
        int attempts = withTlsPeer(false, (base, handshakes) -> {
            try (var client = new ResponsesClient(base, HttpClient.Builder.NO_PROXY)) {
                assertSame(revoked, assertThrows(IOException.class, () -> client.models("fixture", null, () -> {
                    checks.add(handshakes.getAsInt());
                    if (checks.size() == 2) throw revoked;
                })));
            }
        });
        // HttpClient can retry an idempotent GET internally. Each authorized exchange
        // must reach the peer, with no further handshakes after revocation.
        assertEquals(2, checks.size());
        assertTrue(checks.getFirst() > 0);
        assertTrue(checks.getLast() > checks.getFirst());
        assertEquals(checks.getLast(), attempts);
    }

    @Test void modelRefreshDoesNotRetryAnExplicitTlsAlert() throws Exception {
        withTlsPeer(true, (base, _) -> {
            try (var client = new ResponsesClient(base, HttpClient.Builder.NO_PROXY)) {
                assertThrows(SSLException.class, () -> client.models("fixture", null, () -> fail("unexpected retry")));
            }
        });
    }

    @Test void exhaustedHandshakeRetriesLeaveAdmissionUnknown() throws Exception {
        var stops = new ArrayList<StreamStop>();
        var observer = new ResponsesClient.StreamObserver() {
            @Override public void activity(Phase phase) { }
            @Override public void stopped(StreamStop stop) { stops.add(stop); }
            @Override public void accept(String text) { fail("unexpected response text"); }
            @Override public UUID beforeReconnect(UUID current, boolean accepted) {
                assertFalse(accepted);
                return UUID.randomUUID();
            }
        };
        int attempts = withTlsPeer(false, (base, _) -> {
            try (var transport = new ResponseTransport(base, HttpClient.Builder.NO_PROXY,
                    Duration.ofSeconds(5), Duration.ZERO)) {
                var stream = new ResponseTransport.Stream(observer, progress -> assertEquals(Progress.SENDING, progress));
                var failure = assertThrows(ResponsesClient.Failure.class, () -> transport.respond(
                        "fixture", ResponseTransport.JSON.createObjectNode(), stream, null));
                assertEquals(ResponsesClient.Kind.INTERRUPTED, failure.kind());
                assertEquals("headers_interrupted", failure.code());
                assertEquals("headers_tls_eof", failure.shape());
                assertEquals(0, failure.status());
                assertTrue(failure.requestId().isEmpty());
                assertNull(failure.getCause());
            }
        });
        assertEquals(ResponseContinuation.MAX_RECONNECTS + 1, attempts);
        assertEquals(ResponseContinuation.MAX_RECONNECTS + 1, stops.size());
        for (int i = 0; i < stops.size(); i++) {
            assertEquals(StreamCause.TLS_INTERRUPTED, stops.get(i).cause());
            assertEquals(i < ResponseContinuation.MAX_RECONNECTS, stops.get(i).reconnectAllowed());
        }
    }

    @Test void explicitTlsAlertStopsOnceWithoutAdmissionOrServerText(@TempDir Path profile) throws Exception {
        var id = UUID.randomUUID();
        var phases = new ArrayList<Phase>();
        var receipts = new ArrayList<Receipt>();
        var progress = new ArrayList<Progress>();
        var stops = new ArrayList<StreamStop>();
        var observer = new ResponsesClient.StreamObserver() {
            @Override public UUID clientRequestId() { return id; }
            @Override public void activity(Phase phase) { phases.add(phase); }
            @Override public void receipt(Receipt receipt) { receipts.add(receipt); }
            @Override public void stopped(StreamStop stop) { stops.add(stop); }
            @Override public void accept(String text) { fail("unexpected response text"); }
            @Override public UUID beforeReconnect(UUID current, boolean accepted) { return fail("unexpected retry"); }
        };
        int attempts = withTlsPeer(true, (base, _) -> {
            try (var client = new ResponsesClient(base, HttpClient.Builder.NO_PROXY)) {
                assertThrows(SSLException.class, () -> client.respondRound("fixture", "chosen", "high",
                        "rules", "question", false, observer, progress::add));
            }
        });
        assertEquals(1, attempts);
        assertEquals(List.of(Phase.CONNECTING), phases);
        assertEquals(List.of(Progress.SENDING), progress);
        assertEquals(List.of(new Receipt(id, "", "", -1)), receipts);
        assertEquals(List.of(new StreamStop(id, StreamCause.TLS_FAILED, false)), stops);

        BudgetLog.checkpointResponseStop(profile, stops.getFirst());
        assertEquals(stops.getFirst(), BudgetLog.responseStop(profile, id).orElseThrow());
        assertTrue(BudgetLog.response(profile, id).isEmpty());
        String row = Files.readString(profile.resolve("research-session-receipts").resolve(id.toString()));
        assertTrue(row.matches("v1\t" + id + "\tNO_CURSOR:TLS_FAILED:STOP\t[0-9a-f]{64}"));
    }

    @FunctionalInterface
    private interface Request {
        void run(URI base, IntSupplier handshakes) throws Exception;
    }

    private static int withTlsPeer(boolean alert, Request request) throws Exception {
        var handshakes = new AtomicInteger();
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<Integer> attempts;
            try (var server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
                attempts = workers.submit(() -> closeHandshakes(server, alert, handshakes));
                request.run(URI.create("https://127.0.0.1:" + server.getLocalPort() + "/v1/"), handshakes::get);
            }
            return attempts.get();
        }
    }

    // Read the ClientHello record before closing so the peer sees EOF during TLS, not a TCP reset.
    private static int closeHandshakes(ServerSocket server, boolean alert, AtomicInteger attempts) throws IOException {
        while (true) {
            Socket client;
            try {
                client = server.accept();
            } catch (SocketException closed) {
                if (server.isClosed()) return attempts.get();
                throw closed;
            }
            try (client) {
                attempts.incrementAndGet();
                client.setSoTimeout(5_000);
                var input = new DataInputStream(client.getInputStream());
                assertEquals(22, input.readUnsignedByte()); // handshake
                input.skipNBytes(2); // record version
                int length = input.readUnsignedShort();
                assertEquals(1, input.readUnsignedByte()); // ClientHello
                input.skipNBytes(length - 1L);
                // A fatal protocol_version alert is not a transport EOF.
                if (alert) client.getOutputStream().write(new byte[]{21, 3, 3, 0, 2, 2, 70});
                client.shutdownOutput();
            }
        }
    }
}
