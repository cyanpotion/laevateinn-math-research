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
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(20)
final class ResponseTlsStopTest {
    @Test void aClosedHandshakeStopsOnceWithoutAdmissionOrServerText(@TempDir Path profile) throws Exception {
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
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<Integer> attempts;
            try (var server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
                attempts = workers.submit(() -> closeHandshakes(server));
                URI base = URI.create("https://127.0.0.1:" + server.getLocalPort() + "/v1/");
                try (var client = new ResponsesClient(base, HttpClient.Builder.NO_PROXY)) {
                    assertThrows(SSLException.class, () -> client.respondRound("fixture", "chosen", "high",
                            "rules", "question", false, observer, progress::add));
                }
            }
            assertEquals(1, attempts.get());
        }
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

    // Read the ClientHello record before closing so the peer sees EOF during TLS, not a TCP reset.
    private static int closeHandshakes(ServerSocket server) throws IOException {
        int attempts = 0;
        while (true) {
            Socket client;
            try {
                client = server.accept();
            } catch (SocketException closed) {
                if (server.isClosed()) return attempts;
                throw closed;
            }
            try (client) {
                attempts++;
                client.setSoTimeout(5_000);
                var input = new DataInputStream(client.getInputStream());
                assertEquals(22, input.readUnsignedByte()); // handshake
                input.skipNBytes(2); // record version
                int length = input.readUnsignedShort();
                assertEquals(1, input.readUnsignedByte()); // ClientHello
                input.skipNBytes(length - 1L);
                client.shutdownOutput();
            }
        }
    }
}
