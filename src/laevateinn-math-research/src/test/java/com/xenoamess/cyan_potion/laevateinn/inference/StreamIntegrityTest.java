package com.xenoamess.cyan_potion.laevateinn.inference;

import com.fasterxml.jackson.databind.JsonNode;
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
import org.junit.jupiter.params.provider.ValueSource;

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
    private volatile String nextStream;
    private volatile JsonNode lastInput;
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
                lastInput = ResponseTransport.JSON.readTree(exchange.getRequestBody().readAllBytes()).required("input");
                exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
                byte[] data = stream.getBytes(StandardCharsets.UTF_8);
                if (nextStream != null) {
                    stream = nextStream;
                    nextStream = null;
                }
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
    void aSuccessfulSearchDoesNotMaskFailureBeforeCompletion() {
        for (String tail : new String[]{DONE, LIMITED, "data: {\"type\":\"response.cancelled\"}\n\n" + COMPLETED,
                "data: {\"type\":\"response.error\"}\n\n" + COMPLETED,
                "event: response.failed\n\n" + COMPLETED,
                "data: {\"type\":\"response.web_search_call.failed\"}\n\n" + COMPLETED,
                "data: {\"type\":\"response.web_search_call.canceled\"}\n\n" + COMPLETED,
                "data: {\"type\":\"response.web_search_call.incomplete\"}\n\n" + COMPLETED,
                "data: {\"type\":\"response.output_item.done\",\"item\":{\"type\":\"web_search_call\","
                        + "\"status\":\"failed\"}}\n\n" + COMPLETED,
                "event: response.failed\n" + COMPLETED}) {
            stream = SEARCHED + PREVIEW + tail;
            int before = posts.get();
            var preview = new StringBuilder();
            Failure error = assertThrows(Failure.class, () -> send(preview::append));
            assertEquals(before + 1, posts.get());
            assertEquals(DRAFT, preview.toString());
            assertFalse(error.toString().contains(DRAFT));
            if (tail.endsWith(LIMITED)) {
                assertEquals(Kind.USAGE_LIMIT, error.kind());
            }
        }
    }

    @Test void theFirstValidatedCompletionEndsTheStream() throws Exception {
        for (String tail : new String[]{LIMITED, "data: {\"type\":\"response.failed\"", COMPLETED}) {
            stream = SEARCHED + PREVIEW + COMPLETED + tail;
            int before = posts.get();
            var preview = new StringBuilder();
            assertEquals(DRAFT, send(preview::append).text());
            assertEquals(DRAFT, preview.toString());
            assertEquals(before + 1, posts.get());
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
        assertEquals(DRAFT, send(ignored -> { }).text());
        assertEquals(3, posts.get());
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
        assertEquals(1, posts.get());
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
    void networkDropAfterTheCompletedFrameDoesNotStartAnotherRequest() throws Exception {
        stream = SEARCHED + PREVIEW + COMPLETED;
        truncated = true;
        assertEquals(DRAFT, send(ignored -> { }).text());
        assertEquals(1, posts.get());
    }

    @ParameterizedTest
    @CsvSource({"OPEN,stream_read_reset", "COMPLETED,stream_read_reset_after_completed",
            "COMPLETED_DONE,stream_read_reset_after_completed_done", "DONE_ONLY,stream_read_reset_after_done_only"})
    void readFailureNamesOnlyTheWholeFramesSeenBeforeDisconnect(ResponseTransport.StreamEnd end, String reset) {
        assertEquals(reset, end.readShape(new IOException("private", new SocketException("Connection reset"))));
    }

    // Hold the socket until the reader has consumed the last supplied line.
    private ResponseActivity closeAfterComment() {
        return new ResponseActivity() {
            @Override public void accept(String text) { }
            @Override public void activity(Phase phase) {
                if (phase == Phase.HEARTBEAT) endStream.countDown();
            }
        };
    }

    @Test void aDisconnectAfterDoneAloneCannotAuthorizeRecovery() {
        stream = PREVIEW + DONE + ": checkpoint\n";
        truncated = holdOpen = true;
        var failure = assertThrows(Failure.class, () -> send(closeAfterComment()));
        assertEquals(0, endStream.getCount());
        assertEquals(Kind.INTERRUPTED, failure.kind());
        assertEquals(200, failure.status());
        assertEquals("body_interrupted", failure.code());
        assertEquals("stream_read_eof_after_done_only", failure.shape());
        assertNull(failure.getCause());
        assertEquals(1, posts.get());
    }

    @Test void aMissingFrameSeparatorRequiresAConfirmedRetry() throws Exception {
        stream = PREVIEW + COMPLETED.stripTrailing() + "\n: checkpoint\n";
        nextStream = COMPLETED.replace("r1", "r2").replace(TEXT, "recovered");
        truncated = holdOpen = true;
        var answer = send(closeAfterComment());
        assertEquals(0, endStream.getCount());
        assertEquals("recovered", answer.text());
        assertEquals("r2", answer.responseId());
        assertEquals(2, posts.get());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aToolContinuationHasItsOwnTerminalStateAndNeverExecutesAnUnconfirmedCall(boolean terminal) throws Exception {
        String call = """
                data: {"type":"response.completed","response":{"id":"resp_1","status":"completed",
                data: "usage":{"input_tokens":7,"output_tokens":3},"output":[
                data: {"type":"function_call","namespace":"research_tools","name":"check","call_id":"call_1",
                data: "arguments":"{}","status":"completed"}]}}

                """;
        String nextCall = call.replace("resp_1", "resp_2").replace("call_1", "call_2");
        String announced = """
                data: {"type":"response.output_item.done","output_index":0,"item":{"type":"function_call","id":"fn_2",
                data: "namespace":"research_tools","name":"check","call_id":"call_2","arguments":"{}","status":"completed"}}

                """;
        String answer = """
                data: {"type":"response.completed","response":{"id":"resp_3","status":"completed",
                data: "usage":{"input_tokens":8,"output_tokens":4},"output":[
                data: {"type":"message","role":"assistant","status":"completed","phase":"final_answer",
                data: "content":[{"type":"output_text","text":"verified"}]}]}}

                """;
        stream = call + DONE;
        var executions = new AtomicInteger();
        var schema = ResponseTransport.JSON.createObjectNode().put("type", "object");
        var tools = new ResearchTools(List.of(new ResearchTools.Definition("check", "Check a proof", schema)),
                (name, arguments) -> {
                    int count = executions.incrementAndGet();
                    assertEquals(count, posts.get());
                    if (count == 1) {
                        stream = terminal ? nextCall : announced;
                        nextStream = answer;
                        truncated = true;
                    }
                    return "result " + count;
                });
        var progress = new ResponsesClient.RoundProgress() {
            int metered;
            @Override public void accept(ResponsesClient.Progress value) { }
            @Override public void usage(long input, long output) { metered++; }
        };
        var result = client.respondWithTools(
                "fixture", "chosen", "high", "rules", "question", tools, 3, ignored -> { }, progress, null);
        assertEquals("verified", result.text());
        assertEquals(terminal ? 2 : 1, executions.get());
        assertEquals(terminal ? 3 : 2, progress.metered);
        assertEquals(3, posts.get());
        var outputs = lastInput.valueStream().filter(item -> "function_call_output".equals(item.path("type").asText()))
                .map(item -> item.path("call_id").asText() + "=" + item.path("output").asText()).toList();
        assertEquals(terminal ? List.of("call_1=result 1", "call_2=result 2") : List.of("call_1=result 1"), outputs);
    }

    @Test
    void closingFromPreviewInvalidatesAlreadyBufferedCompletion() {
        stream = PREVIEW + COMPLETED;
        assertThrows(IOException.class, () -> send(ignored -> client.close()));
        assertEquals(1, posts.get());
    }

    @Test
    void interruptDuringPreviewInvalidatesAlreadyBufferedCompletion() {
        stream = PREVIEW + COMPLETED;
        assertThrows(InterruptedException.class, () -> send(ignored -> Thread.currentThread().interrupt()));
        assertEquals(1, posts.get());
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
