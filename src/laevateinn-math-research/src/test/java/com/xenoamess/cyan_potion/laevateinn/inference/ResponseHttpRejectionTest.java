package com.xenoamess.cyan_potion.laevateinn.inference;

import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.budget.BudgetLog;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity.Phase;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Failure;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Progress;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.StreamCause;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.StreamStop;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(15)
final class ResponseHttpRejectionTest {
    private static final String PRIVATE = "private-body-marker";

    @TempDir Path profile;

    @ParameterizedTest
    @CsvSource({"400,HTTP_400", "401,HTTP_401", "402,HTTP_402", "403,HTTP_403", "404,HTTP_404",
            "405,HTTP_405", "413,HTTP_413", "415,HTTP_415", "422,HTTP_422", "429,LIMIT_REPORTED",
            "409,HTTP_UNEXPECTED", "418,HTTP_UNEXPECTED"})
    void onlyTheHttpStatusIdentifiesTheRejection(int status, StreamCause expected) throws Exception {
        String claimed = status == 401 ? "400" : "401";
        String body = """
                {"status":%1$s,"error":{"code":"HTTP_%1$s","param":"%2$s","message":"%2$s HTTP %1$s"}}
                """.formatted(claimed, PRIVATE);
        verifyStop(status, body, expected);
        assertEquals(expected != StreamCause.HTTP_UNEXPECTED, expected.rejectedRequest());
    }

    @Test void incompleteErrorJsonStillUsesTheHttpStatus() throws Exception {
        verifyStop(422, "{\"error\":{\"message\":\"" + PRIVATE + " HTTP 400", StreamCause.HTTP_422);
    }

    @Test void emptyErrorDoesNotNeedAServiceCode() throws Exception {
        verifyStop(400, "", StreamCause.HTTP_400);
    }

    @Test void errorEventCannotForgeAnHttpStatus() throws Exception {
        verifyStop(200, """
                data: {"type":"error","status":401,"error":{"code":"HTTP_401","message":"%s HTTP 401"}}

                """.formatted(PRIVATE), StreamCause.ERROR_EVENT);
    }

    @Test void rejectedStreamKeepsItsOwnCause() throws Exception {
        verifyStop(200, """
                data: {"type":"response.failed","sequence_number":0,"response":{"id":"resp_fixture",\
                "status":"failed","error":{"code":"invalid_request","message":"%s HTTP 400"}}}

                """.formatted(PRIVATE), StreamCause.REQUEST_REJECTED);
    }

    private void verifyStop(int status, String body, StreamCause expected) throws Exception {
        var request = UUID.randomUUID();
        var requests = new ConcurrentLinkedQueue<String>();
        var stops = new ArrayList<StreamStop>();
        var phases = new ArrayList<Phase>();
        var progress = new ArrayList<Progress>();
        var observer = new ResponsesClient.StreamObserver() {
            @Override public UUID clientRequestId() { return request; }
            @Override public void activity(Phase phase) { phases.add(phase); }
            @Override public void stopped(StreamStop stop) { stops.add(stop); }
            @Override public void accept(String text) { fail("Unexpected response text"); }
            @Override public UUID beforeReconnect(UUID current, boolean accepted) {
                return fail("Unexpected reconnect");
            }
        };

        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/responses", exchange -> {
            try (exchange) {
                String id = exchange.getRequestHeaders().getFirst("X-Client-Request-Id");
                requests.add(exchange.getRequestMethod() + " " + id);
                exchange.getRequestBody().readAllBytes();
                String type = status == 200 ? "text/event-stream" : "application/json";
                exchange.getResponseHeaders().set("Content-Type", type);
                byte[] bytes = body.getBytes(UTF_8);
                exchange.sendResponseHeaders(status, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        server.start();
        var base = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/v1/");
        try (var client = new ResponsesClient(base, HttpClient.Builder.NO_PROXY)) {
            var failure = assertThrows(Failure.class, () -> client.respondRound(
                    "fixture", "chosen", "high", "rules", "question", false, observer, progress::add));
            assertEquals(status, failure.status());
            assertFalse(failure.toString().contains(PRIVATE));
        } finally {
            server.stop(0);
        }

        assertEquals(List.of("POST " + request), List.copyOf(requests));
        assertEquals(List.of(Progress.SENDING), progress);
        assertEquals(List.of(Phase.CONNECTING, Phase.CONNECTED), phases);
        assertEquals(List.of(new StreamStop(request, expected, false)), stops);
        BudgetLog.checkpointResponseStop(profile, stops.getFirst());
        assertEquals(stops.getFirst(), BudgetLog.responseStop(profile, request).orElseThrow());
        assertTrue(BudgetLog.response(profile, request).isEmpty());
        try (var paths = Files.walk(profile)) {
            var files = paths.filter(Files::isRegularFile).toList();
            assertFalse(files.isEmpty());
            for (var file : files) assertFalse(new String(Files.readAllBytes(file), UTF_8).contains(PRIVATE));
        }
    }
}
