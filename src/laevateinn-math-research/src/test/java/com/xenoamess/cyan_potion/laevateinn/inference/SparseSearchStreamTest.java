package com.xenoamess.cyan_potion.laevateinn.inference;

import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity.Phase;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity.Receipt;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Failure;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.ProtocolIssue;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/** A subscription can omit intermediate events while supplying every completed output item. */
@Timeout(10)
class SparseSearchStreamTest {
    private static final String START = event(0, "created", """
            "response":{"id":"resp_graph","status":"in_progress"}""")
            + event(1, "in_progress", """
            "response":{"id":"resp_graph","status":"in_progress"}""");
    private static final String SEARCHING = event(5, "web_search_call.searching", """
            "item_id":"ws_graph","output_index":0""");
    private static final String SEARCH = SEARCHING + event(10, "web_search_call.completed", """
            "item_id":"ws_graph","output_index":0""") + event(15, "output_item.done", """
            "output_index":0,"item":{"id":"ws_graph","type":"web_search_call","status":"completed",
            "action":{"type":"search","sources":[{"type":"url","url":"https://example.test/graph"}]}}""");
    private static final String MESSAGE = event(20, "output_item.done", """
            "output_index":1,"item":{"id":"msg_graph","type":"message","status":"completed","role":"assistant",
            "phase":"final_answer","content":[{"type":"output_text","text":"graph report"}]}""");
    private static final String END = event(25, "completed", """
            "response":{"id":"resp_graph","status":"completed","output":[]}""");

    private static String event(int sequence, String type, String fields) {
        return "event: message\ndata: {\"type\":\"response." + type + "\",\"response_id\":\"resp_graph\","
                + "\"sequence_number\":" + sequence + "," + fields.replace("\n", "") + "}\n\n";
    }

    private final List<String> requests = new CopyOnWriteArrayList<>();
    private final List<Phase> phases = new ArrayList<>();
    private final List<Receipt> receipts = new ArrayList<>();
    private final List<String> previews = new ArrayList<>();
    private final ResponseActivity listener = new ResponseActivity() {
        @Override public void accept(String text) { previews.add(text); }
        @Override public void activity(Phase phase) { phases.add(phase); }
        @Override public void receipt(Receipt receipt) { receipts.add(receipt); }
    };
    private HttpServer server;

    private ResponsesClient open(String events) throws IOException {
        byte[] data = events.getBytes(UTF_8);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try (exchange) {
                requests.add(exchange.getRequestMethod() + " " + exchange.getRequestURI());
                exchange.getRequestBody().readAllBytes();
                exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
                exchange.sendResponseHeaders(200, data.length);
                exchange.getResponseBody().write(data);
            }
        });
        server.start();
        return LoopbackResponses.open(server.getAddress().getPort());
    }

    @AfterEach void noReplay() {
        if (server != null) server.stop(0);
        assertEquals(List.of("POST /v1/responses"), requests);
    }

    private ResponsesClient.DrawResult draw(String events) throws IOException, InterruptedException {
        try (var client = open(START + events)) {
            return client.respondDraw("fixture", "chosen", "medium", "rules", "graph", listener, null);
        }
    }

    @Test void emptyTerminalRecoversContiguousItemsAcrossSparseEventNumbers() throws Exception {
        var result = draw(SEARCH + MESSAGE + END);
        assertEquals("graph report", result.text());
        assertEquals(List.of("https://example.test/graph"), result.references());
        assertTrue(result.opened().isEmpty());
        assertEquals(List.of("graph report"), previews);
        assertEquals(Phase.COMPLETED, phases.getLast());
        assertEquals(List.of(0L, 1L, 5L, 10L, 15L, 20L, 25L), receipts.stream()
                .map(Receipt::sequenceNumber).filter(n -> n >= 0).toList());
        assertEquals("resp_graph", receipts.getLast().responseId());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "\"output_index\":2,"})
    void gapsInItemIndicesStillPreventRecovery(String index) {
        var error = assertThrows(Failure.class, () ->
                draw(SEARCH + MESSAGE.replace("\"output_index\":1,", index) + END));
        assertEquals("web_search_unverified", error.code());
        assertFalse(phases.contains(Phase.COMPLETED));
    }

    @Test void aFailedSearchCannotBeRepairedByLaterCompletedItems() {
        var error = assertThrows(Failure.class, () ->
                draw(SEARCH.replace("web_search_call.completed", "web_search_call.failed") + MESSAGE + END));
        assertEquals("web_search_unverified", error.code());
        assertFalse(phases.contains(Phase.COMPLETED));
    }

    @Test void finishedItemsAndDoneCannotReplaceTheTerminalResponse() {
        var error = assertThrows(Failure.class, () -> draw(SEARCH + MESSAGE + "data: [DONE]\n\n"));
        assertEquals("missing_completion", error.code());
        assertEquals(20, receipts.getLast().sequenceNumber());
        assertFalse(phases.contains(Phase.COMPLETED));
    }

    @Test void aReversedSequenceStopsAtTheLastVerifiedSparseEvent() {
        var error = assertThrows(Failure.class, () ->
                draw(SEARCH + MESSAGE.replace("\"sequence_number\":20", "\"sequence_number\":14") + END));
        assertEquals(ProtocolIssue.SEQUENCE_REVERSED, error.protocolIssue());
        assertEquals(15, receipts.getLast().sequenceNumber());
        assertFalse(phases.contains(Phase.COMPLETED));
    }

    @Test void anUnfinishedToolCallCannotReadOrContinueTheTurn() throws Exception {
        String pending = event(22, "output_item.added", """
                "output_index":2,"item":{"type":"function_call","id":"fn_graph","call_id":"call_graph",
                "namespace":"research","name":"read_document","status":"in_progress","arguments":"{\\"id\\":\\"lemma\\"}"}""");
        var reads = new ArrayList<String>();
        try (var client = open(START + SEARCH + MESSAGE + pending + END)) {
            var error = assertThrows(Failure.class, () -> client.respond("fixture", "chosen", "medium",
                    "rules", "graph", true, Map.of("lemma", "fixture"), 2, listener, reads::add));
            assertEquals(ProtocolIssue.INVALID_TOOL_CALL, error.protocolIssue());
        }
        assertTrue(reads.isEmpty());
        assertFalse(phases.contains(Phase.COMPLETED));
    }
}
