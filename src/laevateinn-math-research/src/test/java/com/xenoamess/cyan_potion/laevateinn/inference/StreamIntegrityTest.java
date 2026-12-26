package com.xenoamess.cyan_potion.laevateinn.inference;

import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Failure;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Kind;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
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
    private final CountDownLatch endStream = new CountDownLatch(1);
    private volatile boolean holdOpen;
    private volatile boolean truncated;

    @BeforeEach
    void open() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/responses", exchange -> {
            try (exchange) {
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
    void aGapInNumberedEventsCannotProduceAnAnswer() {
        stream = numbered(PREVIEW, 0) + numbered(COMPLETED, 2);
        assertThrows(Failure.class, () -> send(ignored -> { }));
    }

    @Test
    void networkDropAfterTheCompletedFrameStillFails() {
        stream = SEARCHED + PREVIEW + COMPLETED;
        truncated = true;
        assertThrows(IOException.class, () -> send(ignored -> { }));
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
