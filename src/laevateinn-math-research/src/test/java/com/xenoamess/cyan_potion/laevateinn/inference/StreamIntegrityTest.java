package com.xenoamess.cyan_potion.laevateinn.inference;

import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Failure;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Kind;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.ProtocolIssue;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchTools;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.SocketException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(10)
class StreamIntegrityTest {
    private static final String DRAFT = "<<<DRAFT>>>\nThe title\nA complete-looking manuscript.\n<<<END_DRAFT>>>";
    private static final String TEXT = DRAFT.replace("\n", "\\n");
    private static final String PREVIEW = """
            data: {"type":"response.output_text.delta","delta":"%s"}

            """.formatted(TEXT);
    private static final String SEARCHED = """
            data: {"type":"response.web_search_call.completed","item_id":"s1"}

            """;
    private static final String COMPLETED = """
            data: {"type":"response.completed","response":{"id":"r1","status":"completed","output":[
            data: {"id":"s1","type":"web_search_call","status":"completed"},
            data: {"type":"message","role":"assistant","status":"completed","phase":"final_answer",
            data: "content":[{"type":"output_text","text":"%s"}]}]}}

            """.formatted(TEXT);
    private static final String LIMITED = """
            data: {"type":"response.failed","response":{"error":{"code":"subscription_sharing_usage_limit_exceeded"}}}

            """;
    private static final String DONE = "data: [DONE]\n\n";

    private HttpServer server;
    private ResponsesClient client;
    private volatile String stream;
    private final AtomicInteger posts = new AtomicInteger();
    private final CountDownLatch endStream = new CountDownLatch(1);
    private volatile boolean holdOpen;
    private volatile boolean truncated;

    @BeforeEach
    void open() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/responses", exchange -> {
            try (exchange) {
                posts.incrementAndGet();
                exchange.getRequestBody().readAllBytes();
                exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
                byte[] data = stream.getBytes(StandardCharsets.UTF_8);
                if (truncated) {
                    exchange.getResponseHeaders().set("Connection", "close");
                }
                exchange.sendResponseHeaders(200, truncated ? data.length + 10 : 0);
                exchange.getResponseBody().write(data);
                exchange.getResponseBody().flush();
                if (holdOpen) {
                    endStream.await(5, TimeUnit.SECONDS);
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        });
        server.start();
        client = new ResponsesClient(URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/v1/"));
    }

    @AfterEach
    void close() {
        endStream.countDown();
        client.close();
        server.stop(0);
    }

    private ResponsesClient.Result send(Consumer<String> delta) throws IOException, InterruptedException {
        return client.respondWithSearch("fixture", "chosen", "high", "rules", "question", delta);
    }

    @Test
    void acceptsOnlyFinalTextAfterACleanEnd() throws Exception {
        stream = numbered(SEARCHED, 0) + numbered(PREVIEW, 1) + numbered(COMPLETED, 2) + DONE;
        assertEquals(DRAFT, send(ignored -> { }).text());
    }

    private static String numbered(String event, int sequence) {
        return event.replace("data: {\"type\":\"response.",
                "data: {\"sequence_number\":" + sequence + ",\"type\":\"response.");
    }

    @Test
    void aSuccessfulSearchDoesNotMaskLateFailureOrTransportLoss() {
        for (String tail : new String[]{"", DONE, LIMITED, COMPLETED + LIMITED,
                COMPLETED + "data: {\"type\":\"response.failed\"",
                COMPLETED + COMPLETED, "data: {\"type\":\"response.cancelled\"}\n\n" + COMPLETED,
                "data: {\"type\":\"response.error\"}\n\n" + COMPLETED,
                "event: response.failed\n\n" + COMPLETED,
                "data: {\"type\":\"response.web_search_call.failed\"}\n\n" + COMPLETED,
                "data: {\"type\":\"response.web_search_call.canceled\"}\n\n" + COMPLETED,
                "data: {\"type\":\"response.web_search_call.incomplete\"}\n\n" + COMPLETED,
                "data: {\"type\":\"response.output_item.done\",\"item\":{\"type\":\"web_search_call\","
                        + "\"status\":\"failed\"}}\n\n" + COMPLETED,
                "event: response.failed\n" + COMPLETED}) {
            stream = SEARCHED + PREVIEW + tail;
            var preview = new StringBuilder();
            Failure error = assertThrows(Failure.class, () -> send(preview::append));
            assertEquals(DRAFT, preview.toString());
            assertFalse(error.toString().contains(DRAFT));
            if (tail.endsWith(LIMITED)) {
                assertEquals(Kind.USAGE_LIMIT, error.kind());
            }
        }
    }

    @Test
    void rejectsUnconfirmedResponseOrMessageStatus() {
        for (String replacement : new String[]{"", "\"status\":null,", "\"status\":\"in_progress\",",
                "\"status\":\"cancelled\",", "\"status\":\"failed\",", "\"status\":\"incomplete\","}) {
            for (String before : new String[]{"\"id\":\"r1\",", "\"role\":\"assistant\","}) {
                stream = PREVIEW + COMPLETED.replace(before + "\"status\":\"completed\",", before + replacement);
                assertThrows(Failure.class, () -> send(ignored -> { }));
            }
        }
        stream = COMPLETED.replace("\"output\":[", "\"incomplete_details\":{\"reason\":\"stop\"},\"output\":[");
        assertThrows(Failure.class, () -> send(ignored -> { }));
        stream = COMPLETED.replace("\"output\":[", "\"output\":[{\"type\":\"reasoning\",\"status\":\"incomplete\"},");
        assertThrows(Failure.class, () -> send(ignored -> { }));
    }

    @Test
    void acceptsSparseEventNumbersOnlyWithACompleteFinalResponse() throws Exception {
        stream = numbered(SEARCHED, 0) + numbered(PREVIEW, 7) + numbered(COMPLETED, 11) + DONE;
        assertEquals(DRAFT, send(ignored -> { }).text());

        stream = numbered(SEARCHED, 0) + numbered(PREVIEW, 7) + DONE;
        assertEquals("missing_completion", assertThrows(Failure.class, () -> send(ignored -> { })).code());

        stream = numbered(SEARCHED, 0) + numbered(PREVIEW, 7) + numbered(COMPLETED, 11) + LIMITED;
        assertEquals(Kind.USAGE_LIMIT, assertThrows(Failure.class, () -> send(ignored -> { })).kind());
    }

    @ParameterizedTest
    @CsvSource({"-1, SEQUENCE_INVALID", "1.5, SEQUENCE_INVALID", "null, SEQUENCE_INVALID",
            "9223372036854775808, SEQUENCE_INVALID", "1, SEQUENCE_REPEATED", "0, SEQUENCE_REVERSED"})
    void keepaliveCounterNeverBridgesAnInvalidResponseSequence(String next, ProtocolIssue expected) {
        stream = """
                data: {"type":"response.created","sequence_number":0,"response":{"id":"r1"}}

                data: {"type":"response.in_progress","sequence_number":1,"response":{"id":"r1"}}

                data: {"type":"keepalive","sequence_number":2}

                """ + numbered(PREVIEW, 2).replace("\"sequence_number\":2", "\"sequence_number\":" + next)
                + numbered(COMPLETED, 3);
        var failure = assertThrows(Failure.class, () -> send(ignored -> fail("unverified preview")));
        assertEquals(Kind.INTERRUPTED, failure.kind());
        assertEquals("sequence_gap", failure.code());
        assertEquals(expected, failure.protocolIssue());
    }

    @Test void serviceFailureCodesAndReasonsCannotImpersonateLocalChecks() {
        for (String frame : new String[]{
                "{\"type\":\"response.failed\",\"response\":{\"error\":{\"code\":\"sequence_gap\"}}}",
                "{\"type\":\"response.incomplete\",\"response\":{\"incomplete_details\":{\"reason\":\"invalid_delta\"}}}",
                "{\"type\":\"response.completed\",\"response\":{\"incomplete_details\":{\"reason\":\"invalid_completion\"}}}"
        }) {
            stream = "data: " + frame + "\n\n";
            var failure = assertThrows(Failure.class, () -> send(ignored -> { }));
            assertEquals(ProtocolIssue.UNKNOWN, failure.protocolIssue());
        }
        stream = "data: {\"type\":\"response.completed\",\"response\":{}}\n\n";
        var failure = assertThrows(Failure.class, () -> send(ignored -> { }));
        assertEquals(ProtocolIssue.INVALID_COMPLETION, failure.protocolIssue());
    }

    @Test
    void networkDropAfterTheCompletedFrameStillFails() {
        stream = SEARCHED + PREVIEW + COMPLETED;
        truncated = true;
        assertThrows(IOException.class, () -> send(ignored -> { }));
    }

    private ResponseActivity closeAfterComment() {
        return new ResponseActivity() {
            @Override public void accept(String value) { }
            @Override public void activity(Phase phase) {
                if (holdOpen && phase == Phase.HEARTBEAT) endStream.countDown();
                assertNotEquals(Phase.COMPLETED, phase);
            }
        };
    }

    @ParameterizedTest
    @CsvSource({"OPEN,stream_read_reset", "COMPLETED,stream_read_reset_after_completed",
            "COMPLETED_DONE,stream_read_reset_after_completed_done", "DONE_ONLY,stream_read_reset_after_done_only"})
    void readFailureNamesOnlyTheWholeFramesSeenBeforeDisconnect(ResponseTransport.StreamEnd end, String reset) {
        assertEquals(reset, end.readShape(new IOException("private", new SocketException("Connection reset"))));
        String tail = switch (end) {
            case OPEN -> COMPLETED.stripTrailing() + "\n"; // No empty SSE line yet.
            case COMPLETED -> COMPLETED;
            case COMPLETED_DONE -> COMPLETED + DONE;
            case DONE_ONLY -> DONE;
        };
        // Do not let HTTP truncate before the parser has consumed the last supplied line.
        stream = PREVIEW + tail + ": checkpoint\n";
        truncated = holdOpen = true;
        var failure = assertThrows(Failure.class, () -> send(closeAfterComment()));
        assertEquals(0, endStream.getCount());
        assertEquals(Kind.INTERRUPTED, failure.kind());
        assertEquals(200, failure.status());
        assertEquals("body_interrupted", failure.code());
        assertEquals(reset.replace("reset", "eof"), failure.shape());
        assertNull(failure.getCause());
        assertEquals(1, posts.get());
    }

    @ParameterizedTest
    @CsvSource({"false,stream_read_eof", "true,stream_read_eof_after_completed"})
    void aToolContinuationHasItsOwnTerminalStateAndNeverExecutesAnUnconfirmedCall(boolean terminal,
                                                                                 String shape) throws Exception {
        String call = """
                data: {"type":"response.completed","response":{"id":"resp_1","status":"completed",
                data: "usage":{"input_tokens":7,"output_tokens":3},"output":[
                data: {"type":"function_call","namespace":"research_tools","name":"check","call_id":"call_1",
                data: "arguments":"{}","status":"completed"}]}}

                """;
        stream = call + DONE;
        var schema = ResponseTransport.JSON.createObjectNode().put("type", "object");
        var tools = new ResearchTools(List.of(new ResearchTools.Definition("check", "Check a proof", schema)),
                (name, arguments) -> {
                    assertEquals(1, posts.get());
                    stream = (terminal ? call.replace("resp_1", "resp_2").replace("call_1", "call_2") : PREVIEW)
                            + ": checkpoint\n";
                    truncated = holdOpen = true;
                    return "first result";
                });
        var progress = new ResponsesClient.RoundProgress() {
            int metered;
            @Override public void accept(ResponsesClient.Progress value) { }
            @Override public void usage(long input, long output) { metered++; }
        };
        var failure = assertThrows(Failure.class, () -> client.respondWithTools(
                "fixture", "chosen", "high", "rules", "question", tools, 3, closeAfterComment(), progress, null));
        assertEquals(0, endStream.getCount());
        assertEquals("body_interrupted", failure.code());
        assertEquals(shape, failure.shape());
        assertEquals(1, progress.metered);
        assertEquals(2, posts.get());
    }

    @Test
    void closingFromPreviewInvalidatesAlreadyBufferedCompletion() {
        stream = PREVIEW + COMPLETED;
        assertThrows(IOException.class, () -> send(ignored -> client.close()));
    }

    @Test
    void interruptDuringPreviewInvalidatesAlreadyBufferedCompletion() {
        stream = PREVIEW + COMPLETED;
        assertThrows(InterruptedException.class, () -> send(ignored -> Thread.currentThread().interrupt()));
    }

    @Test
    void closeUnblocksAStalledResponse() throws Exception {
        stream = SEARCHED + PREVIEW;
        holdOpen = true;
        var preview = new CountDownLatch(1);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var result = executor.submit(() -> send(ignored -> preview.countDown()));
            assertTrue(preview.await(2, TimeUnit.SECONDS));
            client.close();
            var failure = assertThrows(ExecutionException.class, () -> result.get(2, TimeUnit.SECONDS));
            assertInstanceOf(IOException.class, failure.getCause());
        } finally {
            endStream.countDown();
        }
    }
}
