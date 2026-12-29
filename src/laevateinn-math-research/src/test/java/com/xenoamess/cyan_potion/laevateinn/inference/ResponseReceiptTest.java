package com.xenoamess.cyan_potion.laevateinn.inference;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity.Receipt;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Failure;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.ProtocolIssue;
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
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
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
    private static final String ADMITTED = START + """
            data: {"type":"response.in_progress","sequence_number":1,"response":{"id":"resp_draw"}}

            """;
    private static final String SEARCHED = """
            data: {"type":"response.web_search_call.completed","sequence_number":2,"item_id":"ws_1"}

            """;
    private static final String COMPLETED = """
            data: {"type":"response.completed","sequence_number":3,"response":{"id":"resp_draw","status":"completed",
            data: "output":[{"type":"web_search_call","id":"ws_1","status":"completed"},
            data: {"type":"message","status":"completed","role":"assistant","content":[{"type":"output_text","text":"done"}]}]}}

            """;
    private final List<String> requests = new CopyOnWriteArrayList<>();
    private final List<byte[]> bodies = new CopyOnWriteArrayList<>();
    private final List<String> clientIds = new CopyOnWriteArrayList<>();
    private final List<Receipt> receipts = new ArrayList<>();
    private final List<Boolean> acceptedBeforeReconnect = new ArrayList<>();
    private final CountDownLatch preview = new CountDownLatch(1);
    private UUID supplied;
    private HttpServer server;
    private volatile String header;
    private volatile JsonNode body;

    private final ResponseActivity listener = new ResponseActivity() {
        @Override public UUID clientRequestId() { return supplied; }
        @Override public UUID beforeReconnect(UUID current, boolean accepted)
                throws IOException, InterruptedException {
            assertEquals(receipts.getLast().clientRequestId(), current);
            acceptedBeforeReconnect.add(accepted);
            return ResponseActivity.super.beforeReconnect(current, accepted);
        }
        @Override public void receipt(Receipt value) {
            receipts.add(value);
            if (value.sequenceNumber() == 1) preview.countDown();
        }
        @Override public void activity(Phase phase) { }
        @Override public void accept(String text) { }
    };

    private URI serve(HttpHandler handler) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try (exchange) {
                requests.add(exchange.getRequestMethod() + " " + exchange.getRequestURI());
                header = exchange.getRequestHeaders().getFirst("X-Client-Request-Id");
                clientIds.add(header);
                byte[] bytes = exchange.getRequestBody().readAllBytes();
                bodies.add(bytes);
                body = ResponseTransport.JSON.readTree(bytes);
                exchange.getResponseHeaders().set("x-request-id", "req_draw");
                handler.handle(exchange);
            }
        });
        server.start();
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/v1/");
    }

    private ResponsesClient open(HttpHandler handler) throws IOException {
        return new ResponsesClient(serve(handler));
    }

    @AfterEach void close() {
        if (server != null) server.stop(0);
    }

    private void draw(ResponsesClient client) throws IOException, InterruptedException {
        client.respondWithSearch("fixture", "model", "high", "rules", "question", listener);
    }

    private ResponsesClient stream(String events) throws IOException {
        return open(exchange -> send(exchange, events));
    }

    private static void send(HttpExchange exchange, String events) throws IOException {
        byte[] bytes = events.getBytes(UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
        exchange.sendResponseHeaders(200, bytes.length);
        exchange.getResponseBody().write(bytes);
    }

    private static Stream<String> heartbeats() {
        return Stream.of("event: ping\n\n", "event: keepalive\n\n",
                "event: ping\ndata:\n\n", "event: keepalive\ndata:\n\n",
                "data: {\"type\":\"ping\"}\n\n",
                "event: message\ndata: {\"type\":\"keepalive\",\"sequence_number\":98}\n\n");
    }

    private static Stream<String> beforeSearch() {
        return Stream.concat(heartbeats(), Stream.of("event: message\n"));
    }

    @ParameterizedTest
    @MethodSource("beforeSearch")
    void onlyResponseEventsAdvanceTheNumberedStream(String prefix) throws Exception {
        try (var client = stream(ADMITTED + prefix + SEARCHED + COMPLETED)) {
            draw(client);
        }
        assertEquals(List.of(-1L, -1L, 0L, 1L, 2L, 3L), receipts.stream().map(Receipt::sequenceNumber).toList());
        assertEquals(new Receipt(UUID.fromString(header), "req_draw", "resp_draw", 3), receipts.getLast());
        assertEquals(List.of("POST /v1/responses"), requests);
    }

    @Test void sparseResponseEventsKeepTheirOriginalNumbersAndUseOnlyOnePost() throws Exception {
        String events = ADMITTED + "event: message\n" + SEARCHED.replace("\"sequence_number\":2", "\"sequence_number\":8")
                + COMPLETED.replace("\"sequence_number\":3", "\"sequence_number\":25");
        try (var client = stream(events)) {
            draw(client);
        }
        assertEquals(List.of(-1L, -1L, 0L, 1L, 8L, 25L), receipts.stream().map(Receipt::sequenceNumber).toList());
        assertEquals(new Receipt(UUID.fromString(header), "req_draw", "resp_draw", 25), receipts.getLast());
        assertEquals(List.of("POST /v1/responses"), requests);
    }

    @Test void heartbeatsAloneCannotAcknowledgeTheRequestOrSupplyAReceipt() throws Exception {
        var progress = new ArrayList<ResponsesClient.Progress>();
        try (var client = stream(String.join("", heartbeats().toList()) + "data: [DONE]\n\n")) {
            var error = assertThrows(Failure.class, () -> client.respondRound("fixture", "model", "high",
                    "rules", "question", true, listener, progress::add));
            assertEquals("missing_completion", error.code());
        }
        assertEquals(List.of(ResponsesClient.Progress.SENDING), progress);
        UUID id = UUID.fromString(header);
        assertEquals(List.of(new Receipt(id, "", "", -1), new Receipt(id, "req_draw", "", -1)), receipts);
        assertEquals(List.of("POST /v1/responses"), requests);
    }

    private static Stream<Arguments> invalidFrames() {
        return Stream.of(
                Arguments.of("event: response.failed\n\n" + SEARCHED, ProtocolIssue.MISSING_EVENT_DATA),
                Arguments.of("event: response.failed\n" + SEARCHED, ProtocolIssue.CONFLICTING_EVENT),
                Arguments.of("event: response.failed\nevent: message\n" + SEARCHED, ProtocolIssue.CONFLICTING_EVENT),
                Arguments.of("event: message\ndata: {\"sequence_number\":2,\"item_id\":\"ws_1\"}\n\n",
                        ProtocolIssue.CONFLICTING_EVENT),
                Arguments.of("event: ping\n" + SEARCHED, ProtocolIssue.CONFLICTING_EVENT),
                Arguments.of("data: {\"type\":\"ping\",\"delta\":\"ignored\"}\n\n" + SEARCHED, ProtocolIssue.SEQUENCE_MISSING),
                Arguments.of("event: message\ndata: {\"type\":\"keepalive\",\"response_id\":\"resp_other\"}\n\n" + SEARCHED,
                        ProtocolIssue.CONFLICTING_RESPONSE));
    }

    @ParameterizedTest(name = "{index} {1}")
    @MethodSource("invalidFrames")
    void neitherHeartbeatNorMessageCanHideAConflictingFrame(String frame, ProtocolIssue issue) throws Exception {
        try (var client = stream(ADMITTED + frame + COMPLETED)) {
            Failure error = assertThrows(Failure.class, () -> draw(client));
            assertEquals(ResponsesClient.Kind.INTERRUPTED, error.kind());
            assertEquals(issue, error.protocolIssue());
        }
        assertEquals(new Receipt(UUID.fromString(header), "req_draw", "resp_draw", 1), receipts.getLast());
        assertEquals(List.of("POST /v1/responses"), requests);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void reconnectKeepsTheClientIdAndResetsServerIdsAndSequence(boolean accepted) throws Exception {
        if (accepted) supplied = UUID.randomUUID();
        try (var client = open(exchange -> {
            if (requests.size() > 1) {
                exchange.getResponseHeaders().set("x-request-id", "req_next");
                send(exchange, (ADMITTED + SEARCHED + COMPLETED).replace("resp_draw", "resp_next"));
                return;
            }
            if (!accepted) return; // Connection lost before any headers.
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
            var result = client.respondWithSearch("fixture", "model", "high", "rules", "question", listener);
            assertEquals("done", result.text());
            assertEquals("resp_next", result.responseId());
        }
        UUID id = supplied == null ? UUID.fromString(header) : supplied;
        assertEquals(List.of("POST /v1/responses", "POST /v1/responses"), requests);
        assertEquals(List.of(id.toString(), id.toString()), clientIds);
        assertEquals(List.of(accepted), acceptedBeforeReconnect);
        var input = body.required("input");
        assertEquals("question", input.required(0).required("content").textValue());
        assertEquals(accepted ? 3 : 1, input.size());
        if (accepted) {
            assertEquals("assistant", input.required(1).required("role").textValue());
            assertEquals("preview", input.required(1).required("content").textValue());
            assertEquals("user", input.required(2).required("role").textValue());
        }
        assertFalse(body.required("store").booleanValue());
        assertTrue(body.required("stream").booleanValue());
        for (String field : List.of("background", "previous_response_id", "starting_after", "metadata")) {
            assertFalse(body.has(field));
        }
        var expected = new ArrayList<Receipt>();
        expected.add(new Receipt(id, "", "", -1));
        if (accepted) {
            expected.add(new Receipt(id, "req_draw", "", -1));
            expected.add(new Receipt(id, "req_draw", "resp_draw", 0));
            expected.add(new Receipt(id, "req_draw", "resp_draw", 1));
        }
        expected.add(new Receipt(id, "", "", -1));
        expected.add(new Receipt(id, "req_next", "", -1));
        for (int sequence = 0; sequence <= 3; sequence++) {
            expected.add(new Receipt(id, "req_next", "resp_next", sequence));
        }
        assertEquals(expected, receipts);
    }

    @Test void verifiedCompletionDoesNotWaitForAnUnfinishedHttpTail() throws Exception {
        try (var client = stream(ADMITTED + SEARCHED + COMPLETED + "data: {\"type\":\"response.failed\",")) {
            draw(client);
        }
        assertEquals(new Receipt(UUID.fromString(header), "req_draw", "resp_draw", 3), receipts.getLast());
        assertEquals(List.of("POST /v1/responses"), requests);
    }

    private static Stream<Arguments> incompleteEvents() {
        return Stream.of(
                Arguments.of("", "stream_missing_completion", 6),
                Arguments.of("data: [DONE]\n\n", "stream_missing_completion", 1),
                Arguments.of("event: response.completed\n", "stream_truncated_event", 6),
                Arguments.of("data: {\"type\":\"response.failed\",\"private\":", "stream_truncated_event", 6));
    }

    @ParameterizedTest
    @MethodSource("incompleteEvents")
    void missingCompletionRetriesOnlyWithoutDoneAndPreservesWholeEvents(String tail, String shape,
                                                                         int attempts) throws Exception {
        var progress = new ArrayList<ResponsesClient.Progress>();
        supplied = UUID.randomUUID();
        var base = serve(exchange -> send(exchange, START + DELTA + tail));
        try (var transport = new ResponseTransport(base, null, Duration.ofSeconds(5), Duration.ZERO)) {
            var payload = ResponseTransport.JSON.createObjectNode();
            payload.putArray("input").addObject().put("role", "user").put("content", "question");
            var failure = assertThrows(Failure.class, () -> transport.respond("fixture", payload,
                    new ResponseTransport.Stream(listener, progress::add), null));
            assertEquals(ResponsesClient.Kind.INTERRUPTED, failure.kind());
            assertEquals("missing_completion", failure.code());
            assertEquals(shape, failure.shape());
            assertEquals(200, failure.status());
            assertEquals("req_draw", failure.requestId());
            assertNull(failure.getCause());
            assertFalse(failure.toString().contains("private"));
        }
        assertEquals(Collections.nCopies(attempts, List.of(ResponsesClient.Progress.SENDING,
                ResponsesClient.Progress.ACCEPTED)).stream().flatMap(List::stream).toList(), progress);
        assertEquals(new Receipt(supplied, "req_draw", "resp_draw", 1), receipts.getLast());
        assertEquals(Collections.nCopies(attempts, supplied.toString()), clientIds);
        assertEquals(Collections.nCopies(attempts, "POST /v1/responses"), requests);
        assertEquals(Collections.nCopies(attempts - 1, true), acceptedBeforeReconnect);
    }

    @ParameterizedTest
    @ValueSource(ints = {401, 307, 429, 400})
    void noReconnectOnAuthenticationChallengeRedirectOrRefusal(int status) throws Exception {
        try (var client = open(exchange -> {
            if (status == 401) exchange.getResponseHeaders().set("WWW-Authenticate", "Bearer");
            if (status == 307) exchange.getResponseHeaders().set("Location", "/v1/other");
            exchange.sendResponseHeaders(status, -1);
        })) {
            var error = assertThrows(Failure.class, () -> draw(client));
            assertEquals(status, error.status());
        }
        assertEquals(List.of("POST /v1/responses"), requests);
        UUID id = UUID.fromString(header);
        assertEquals(new Receipt(id, "", "", -1), receipts.getFirst());
        assertEquals(new Receipt(id, "req_draw", "", -1), receipts.getLast());
        assertTrue(acceptedBeforeReconnect.isEmpty());
    }

    @Test void serviceRetriesPreserveEachPayloadAndDoNotUseTheStreamReconnects() throws Exception {
        var base = serve(exchange -> {
            int index = bodies.size();
            if (index <= 4 || index >= 6 && index <= 9) exchange.sendResponseHeaders(503, -1);
            else if (index < 14) send(exchange, START + DELTA);
            else send(exchange, ADMITTED + SEARCHED + COMPLETED);
        });
        var progress = new ArrayList<ResponsesClient.Progress>();
        supplied = UUID.randomUUID();
        var input = ResponseTransport.JSON.createObjectNode();
        input.putArray("input").addObject().put("role", "user").put("content", "question");
        try (var transport = new ResponseTransport(base, null, Duration.ofSeconds(3), Duration.ZERO)) {
            var result = transport.respond("fixture", input, new ResponseTransport.Stream(listener, progress::add), null);
            assertEquals("resp_draw", result.required("id").textValue());
        }
        assertEquals(Collections.nCopies(14, supplied.toString()), clientIds);
        assertEquals(14, Collections.frequency(progress, ResponsesClient.Progress.SENDING));
        assertEquals(6, Collections.frequency(progress, ResponsesClient.Progress.ACCEPTED));
        assertEquals(List.of(false, false, false, false, true, false, false, false, false, true, true, true, true),
                acceptedBeforeReconnect);
        assertEquals(input, ResponseTransport.JSON.readTree(bodies.getFirst()));
        var recovered = ResponseTransport.JSON.readTree(bodies.get(5));
        assertEquals("preview", recovered.at("/input/1/content").textValue());
        for (int i = 1; i <= 4; i++) {
            assertArrayEquals(bodies.getFirst(), bodies.get(i));
            assertArrayEquals(bodies.get(5), bodies.get(i + 5));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"response_id\":\"resp_other\",\"sequence_number\":3", "\"sequence_number\":0"})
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
            byte[] data = (unrelated + DELTA + "data: [DONE]\n\n").getBytes(UTF_8);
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
