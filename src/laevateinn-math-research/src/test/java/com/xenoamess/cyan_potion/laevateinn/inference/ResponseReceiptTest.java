package com.xenoamess.cyan_potion.laevateinn.inference;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity.Receipt;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Failure;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(10)
class ResponseReceiptTest {
    private static final String START = """
            data: {"type":"response.created","sequence_number":0,"response":{"id":"resp_draw"}}

            """;
    private static final String DELTA = """
            data: {"type":"response.output_text.delta","sequence_number":1,"delta":"preview"}

            """;
    private final List<String> requests = new CopyOnWriteArrayList<>();
    private final List<Receipt> receipts = new ArrayList<>();
    private final CountDownLatch preview = new CountDownLatch(1);
    private UUID supplied;
    private HttpServer server;
    private volatile String header;
    private volatile JsonNode body;

    private final ResponseActivity listener = new ResponseActivity() {
        @Override public UUID clientRequestId() { return supplied; }
        @Override public void receipt(Receipt value) {
            receipts.add(value);
            if (value.sequenceNumber() == 1) preview.countDown();
        }
        @Override public void activity(Phase phase) { }
        @Override public void accept(String text) { }
    };

    private ResponsesClient open(HttpHandler handler) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try (exchange) {
                requests.add(exchange.getRequestMethod() + " " + exchange.getRequestURI());
                header = exchange.getRequestHeaders().getFirst("X-Client-Request-Id");
                body = ResponseTransport.JSON.readTree(exchange.getRequestBody().readAllBytes());
                exchange.getResponseHeaders().set("x-request-id", "req_draw");
                handler.handle(exchange);
            }
        });
        server.start();
        return new ResponsesClient(URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/v1/"));
    }

    @AfterEach void close() {
        if (server != null) server.stop(0);
    }

    private void draw(ResponsesClient client) throws IOException, InterruptedException {
        client.respondWithSearch("fixture", "model", "high", "rules", "question", listener);
    }

    @Test void interruptedResponseRetainsTheLastWholeEventWithoutReplayingThePost() throws Exception {
        supplied = UUID.randomUUID();
        try (var client = open(exchange -> {
            String heartbeat = "data: {\"type\":\"keepalive\",\"sequence_number\":98}\n\n";
            byte[] data = (START + heartbeat + DELTA + "data: {\"type\":\"response.completed\"").getBytes(UTF_8);
            exchange.getResponseHeaders().set("Connection", "close");
            exchange.sendResponseHeaders(200, data.length + 10);
            exchange.getResponseBody().write(data);
            exchange.getResponseBody().flush();
            try {
                preview.await(3, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        })) {
            assertEquals("body_interrupted", assertThrows(Failure.class, () -> draw(client)).code());
        }
        assertEquals(List.of("POST /v1/responses"), requests);
        assertEquals(supplied.toString(), header);
        assertFalse(body.required("store").booleanValue());
        assertTrue(body.required("stream").booleanValue());
        for (String field : List.of("background", "previous_response_id", "starting_after", "metadata")) {
            assertFalse(body.has(field));
        }
        assertEquals(List.of(new Receipt(supplied, "", "", -1),
                new Receipt(supplied, "req_draw", "", -1),
                new Receipt(supplied, "req_draw", "resp_draw", 0),
                new Receipt(supplied, "req_draw", "resp_draw", 1)), receipts);
    }

    private static Stream<Arguments> incompleteEvents() {
        String completed = """
                data: {"type":"response.completed","sequence_number":2,
                data: "response":{"id":"resp_draw","status":"completed","output":[]}}

                """;
        String partial = "data: {\"type\":\"response.failed\",\"private\":";
        return Stream.of(
                Arguments.of("", "stream_missing_completion", 1),
                Arguments.of("data: [DONE]\n\n", "stream_missing_completion", 1),
                Arguments.of("event: response.completed\n", "stream_truncated_event", 1),
                Arguments.of(partial, "stream_truncated_event", 1),
                Arguments.of(completed + partial, "stream_trailing_event", 2));
    }

    @ParameterizedTest
    @MethodSource("incompleteEvents")
    void cleanHttpEndPreservesOnlyWholeEventsForAnInterruptedRound(String tail, String shape,
                                                                    long sequence) throws Exception {
        var progress = new ArrayList<ResponsesClient.Progress>();
        supplied = UUID.randomUUID();
        try (var client = open(exchange -> {
            byte[] bytes = (START + DELTA + tail).getBytes(UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
        })) {
            var failure = assertThrows(Failure.class, () -> client.respondRound("fixture", "model", "high",
                    "rules", "question", true, listener, progress::add));
            assertEquals(ResponsesClient.Kind.INTERRUPTED, failure.kind());
            assertEquals("missing_completion", failure.code());
            assertEquals(shape, failure.shape());
            assertEquals(200, failure.status());
            assertEquals("req_draw", failure.requestId());
            assertNull(failure.getCause());
            assertFalse(failure.toString().contains("private"));
        }
        assertEquals(List.of(ResponsesClient.Progress.SENDING, ResponsesClient.Progress.ACCEPTED), progress);
        assertEquals(new Receipt(supplied, "req_draw", "resp_draw", sequence), receipts.getLast());
        assertEquals(supplied.toString(), header);
        assertEquals(List.of("POST /v1/responses"), requests);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 401, 307})
    void noReplayOnDroppedConnectionAuthenticationChallengeOrRedirect(int status) throws Exception {
        try (var client = open(exchange -> {
            if (status == 0) return; // The peer read the POST, then disconnected before any HTTP headers.
            if (status == 401) exchange.getResponseHeaders().set("WWW-Authenticate", "Bearer");
            if (status == 307) exchange.getResponseHeaders().set("Location", "/v1/other");
            exchange.sendResponseHeaders(status, -1);
        })) {
            var error = assertThrows(IOException.class, () -> draw(client));
            if (status != 0) assertEquals(status, assertInstanceOf(Failure.class, error).status());
        }
        assertEquals(List.of("POST /v1/responses"), requests);
        UUID id = UUID.fromString(header);
        assertEquals(new Receipt(id, "", "", -1), receipts.getFirst());
        assertEquals(new Receipt(id, status == 0 ? "" : "req_draw", "", -1), receipts.getLast());
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"response_id\":\"resp_other\",\"sequence_number\":1", "\"sequence_number\":3"})
    void mismatchedResponseOrSequenceCannotReplaceTheLastVerifiedPosition(String fields) throws Exception {
        try (var client = open(exchange -> {
            byte[] data = (START + DELTA.replace("\"sequence_number\":1", fields)).getBytes(UTF_8);
            exchange.sendResponseHeaders(200, data.length);
            exchange.getResponseBody().write(data);
        })) {
            assertThrows(Failure.class, () -> draw(client));
        }
        assertEquals(List.of("POST /v1/responses"), requests);
        assertEquals(new Receipt(UUID.fromString(header), "req_draw", "resp_draw", 0), receipts.getLast());
    }

    @Test void receiptOmitsUntrustedIdentifiersAndDoesNotLogEvenValidOnes() {
        var id = UUID.randomUUID();
        for (String invalid : List.of("Bearer fixture", "sk-fake", "req_very/private", "resp_x?secret",
                "req_" + "a".repeat(125), "resp_" + "b".repeat(124))) {
            assertEquals(new Receipt(id, "", "", 0), new Receipt(id, invalid, invalid, 0));
        }
        var valid = new Receipt(id, "req_example", "resp_example", 0);
        assertEquals("req_example", valid.requestId());
        assertEquals("resp_example", valid.responseId());
        assertEquals("Receipt[stream]", valid.toString());
    }

    @Test void unrecognizedFramesCannotSupplyTheReceiptIdOfAnUnidentifiedDelta() throws Exception {
        try (var client = open(exchange -> {
            String unrelated = START.replace("response.created", "ping");
            byte[] data = (unrelated + DELTA).getBytes(UTF_8);
            exchange.sendResponseHeaders(200, data.length);
            exchange.getResponseBody().write(data);
        })) {
            assertEquals("missing_completion", assertThrows(Failure.class, () -> draw(client)).code());
        }
        assertEquals(new Receipt(UUID.fromString(header), "req_draw", "", 1), receipts.getLast());
        assertTrue(receipts.stream().allMatch(value -> value.responseId().isEmpty()));
    }

    @Test void aTransportRetryCannotSubscribeToTheGenerationBodyTwice() {
        class Probe implements Flow.Subscriber<ByteBuffer> {
            int received;
            Throwable error;
            @Override public void onSubscribe(Flow.Subscription subscription) { subscription.request(Long.MAX_VALUE); }
            @Override public void onNext(ByteBuffer buffer) { received += buffer.remaining(); }
            @Override public void onComplete() { }
            @Override public void onError(Throwable failure) { error = failure; }
        }
        var body = ResponseTransport.singleUseBody("fixture".getBytes(UTF_8));
        var first = new Probe();
        var retry = new Probe();
        body.subscribe(first);
        body.subscribe(retry);
        assertEquals(7, first.received);
        assertNull(first.error);
        assertEquals(0, retry.received);
        assertInstanceOf(IOException.class, retry.error);
    }
}
