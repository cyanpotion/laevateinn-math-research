package com.xenoamess.cyan_potion.laevateinn.inference;

import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity.Phase;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Failure;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@Timeout(10)
class SingleStreamRecoveryTest {
    private static final String START = """
            data: {"type":"response.created","response":{"id":"resp_1","status":"in_progress"}}

            """;
    private static final String SEARCH = """
            {"id":"ws_1","type":"web_search_call","status":"completed","action":{"type":"search","query":"fixture"}}""";
    private static final String MESSAGE = """
            {"id":"msg_1","type":"message","status":"completed","role":"assistant","phase":"final_answer",
            "content":[{"type":"output_text","text":"one card"}]}""".replace("\n", "");
    private static final String SEARCH_ADDED = item(0, "added", """
            {"id":"ws_1","type":"web_search_call","status":"in_progress"}""");
    private static final String SEARCH_DONE = item(0, "done", SEARCH);
    private static final String SEARCH_EVENTS = SEARCH_ADDED + """
            data: {"type":"response.web_search_call.searching","item_id":"ws_1","output_index":0}

            data: {"type":"response.web_search_call.completed","item_id":"ws_1","output_index":0}

            """ + SEARCH_DONE;
    private static final String MESSAGE_ADDED = item(1, "added", """
            {"id":"msg_1","type":"message","status":"in_progress","role":"assistant","content":[]}""");
    private static final String DELTA = """
            data: {"type":"response.output_text.delta","item_id":"msg_1","output_index":1,"content_index":0,"delta":"one card"}

            """;
    private static final String TEXT_DONE = """
            data: {"type":"response.output_text.done","item_id":"msg_1","output_index":1,"content_index":0,"text":"one card"}

            """;
    private static final String PART_DONE = """
            data: {"type":"response.content_part.done","item_id":"msg_1","output_index":1,"content_index":0,
            data: "part":{"type":"output_text","text":"one card"}}

            """;
    private static final String MESSAGE_DONE = item(1, "done", MESSAGE);
    private static final String MESSAGE_EVENTS = MESSAGE_ADDED + DELTA + MESSAGE_DONE;
    private static final String ITEMS = START + SEARCH_EVENTS + MESSAGE_EVENTS;
    private static final String EMPTY = terminal("");
    private static final String DONE = "data: [DONE]\n\n";
    private static final String LONG_PREFIX = "item_".repeat(200);

    private static String item(int index, String state, String value) {
        return "data: {\"type\":\"response.output_item." + state + "\",\"output_index\":" + index
                + ",\"item\":" + value + "}\n\n";
    }

    private static String terminal(String entries) {
        return "data: {\"type\":\"response.completed\",\"response\":{\"id\":\"resp_1\","
                + "\"status\":\"completed\",\"output\":[" + entries + "]}}\n\n";
    }

    private final AtomicInteger requests = new AtomicInteger();
    private final List<String> previews = new ArrayList<>();
    private final List<Phase> phases = new ArrayList<>();
    private final ResponseActivity listener = new ResponseActivity() {
        @Override public void accept(String value) { previews.add(value); }
        @Override public void activity(Phase phase) { phases.add(phase); }
    };
    private HttpServer server;

    private ResponsesClient open(String events) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/responses", exchange -> {
            try (exchange) {
                if (requests.incrementAndGet() != 1) {
                    exchange.sendResponseHeaders(400, -1);
                    return;
                }
                exchange.getRequestBody().readAllBytes();
                exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
                exchange.sendResponseHeaders(200, 0);
                exchange.getResponseBody().write(events.getBytes(UTF_8));
            }
        });
        server.start();
        return new ResponsesClient(URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/v1/"),
                null, SmallBuffer.BUDGET);
    }

    @AfterEach void close() {
        if (server != null) server.stop(0);
        assertEquals(1, requests.get());
    }

    private ResponsesClient.Result draw(String events) throws IOException, InterruptedException {
        try (var client = open(events)) {
            return client.respondWithSearch("fixture", "gpt-6.3-astra", "high", "rules", "one card", listener);
        }
    }

    @Test void emptyTerminalRecoversTheCompletedSearchAndMessageExactlyOnce() throws Exception {
        var result = draw(ITEMS + EMPTY);
        assertEquals("one card", result.text());
        assertEquals("resp_1", result.responseId());
        assertEquals(1, result.requests());
        assertEquals(List.of("one card"), previews);
        assertTrue(phases.contains(Phase.SEARCHED));
        assertEquals(Phase.COMPLETED, phases.getLast());
    }

    @Test void populatedTerminalDoesNotDuplicateAlreadyStreamedItems() throws Exception {
        var result = draw(ITEMS + terminal(SEARCH + "," + MESSAGE));
        assertEquals("one card", result.text());
        assertEquals(List.of("one card"), previews);
        assertEquals(Phase.COMPLETED, phases.getLast());
    }

    @Test void completedItemsCanSupplyTextWithoutAnyDeltas() throws Exception {
        var result = draw(ITEMS.replace(DELTA, "") + EMPTY);
        assertEquals("one card", result.text());
        assertEquals(List.of("one card"), previews);
        assertEquals(Phase.COMPLETED, phases.getLast());
    }

    @Test void aSpaceDeltaDoesNotHideTheRestOfTheSamePart() throws Exception {
        String events = START + SEARCH_EVENTS + MESSAGE_ADDED + DELTA.replace("one card", " ")
                + TEXT_DONE.replace("one card", " 公开") + PART_DONE.replace("one card", " 公开")
                + MESSAGE_DONE.replace("one card", " 公开") + EMPTY;
        assertEquals(" 公开", draw(events).text());
        assertEquals(List.of(" ", "公开"), previews);
    }

    @Test void terminalTextCanCompleteAPartialPreview() throws Exception {
        String events = START + SEARCH_EVENTS + MESSAGE_ADDED + DELTA.replace("one card", "one ")
                + terminal(SEARCH + "," + MESSAGE);
        assertEquals("one card", draw(events).text());
        assertEquals(List.of("one ", "card"), previews);
    }

    @Test void aMissingIndexOnTheDeltaDoesNotDuplicateTheAnnouncedMessage() throws Exception {
        String delta = DELTA.replace("\"output_index\":1,", "");
        assertEquals("one card", draw(ITEMS.replace(DELTA, delta) + EMPTY).text());
        assertEquals(List.of("one card"), previews);
    }

    @Test void trimmingAnAllSpacePreviewCannotHideAValidatedAnswer() throws Exception {
        String events = START + SEARCH_EVENTS + MESSAGE_ADDED + DELTA.replace("one card", "    ")
                + terminal(SEARCH + "," + MESSAGE.replace("one card", "答"));
        assertEquals("答", draw(events).text());
        assertEquals(List.of("    ", "答"), previews);
    }

    private static Stream<Arguments> snapshots() {
        return Stream.of(arguments("content part", PART_DONE), arguments("message", MESSAGE_DONE));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("snapshots")
    void publicTextIsVisibleBeforeTheTerminalButCannotCompleteTheRequest(String label, String snapshot) {
        Failure error = assertThrows(Failure.class, () -> draw(START + SEARCH_EVENTS + MESSAGE_ADDED + snapshot + DONE));
        assertEquals("missing_completion", error.code());
        assertEquals(List.of("one card"), previews, label);
        assertTrue(phases.contains(Phase.GENERATING));
        assertFalse(phases.contains(Phase.COMPLETED));
    }

    @Test void repeatedSnapshotsCompleteEachContentPartOnlyOnce() throws Exception {
        String second = PART_DONE.replace("\"content_index\":0", "\"content_index\":1")
                .replace("one card", " two");
        String message = MESSAGE.replace("\"one card\"}", "\"one card\"},{\"type\":\"output_text\",\"text\":\" two\"}");
        String events = START + SEARCH_EVENTS + MESSAGE_ADDED + DELTA.replace("one card", "one")
                + PART_DONE + second + PART_DONE + item(1, "done", message) + EMPTY;
        assertEquals("one card two", draw(events).text());
        assertEquals(List.of("one", " card", " two"), previews);
    }

    @Test void onlyAssistantOutputTextCanSupplyPublicSnapshots() throws Exception {
        String privateMessage = MESSAGE.replace("one card", "private");
        String events = START + SEARCH_EVENTS
                + PART_DONE.replace("output_text", "reasoning_text").replace("one card", "private")
                + item(1, "done", privateMessage.replace("message", "reasoning"))
                + item(2, "done", privateMessage.replace("assistant", "user"))
                + item(3, "done", privateMessage.replace("final_answer", "commentary"))
                + item(4, "done", privateMessage.replace("message", "custom_tool_call"))
                + terminal(SEARCH + "," + MESSAGE);
        assertEquals("one card", draw(events).text());
        assertEquals(List.of("one card"), previews);
    }

    @Test void aTextPartInsideAKnownReasoningItemIsNotAnAssistantMessage() throws Exception {
        String events = START + SEARCH_EVENTS
                + item(1, "added", "{\"id\":\"rs_1\",\"type\":\"reasoning\"}")
                + PART_DONE.replace("msg_1", "rs_1").replace("one card", "private")
                + item(1, "done", "{\"id\":\"rs_1\",\"type\":\"reasoning\"}")
                + MESSAGE_EVENTS.replace("\"output_index\":1", "\"output_index\":2") + EMPTY;
        assertEquals("one card", draw(events).text());
        assertEquals(List.of("one card"), previews);
    }

    @Test void privateSnapshotsCannotUseAMissingIndexOrBorrowAnotherItemsIndex() throws Exception {
        String hidden = PART_DONE.replace("msg_1", "rs_1").replace("one card", "private");
        String hiddenItem = "{\"id\":\"rs_1\",\"type\":\"reasoning\"}";
        String events = START + SEARCH_EVENTS + item(1, "added", hiddenItem)
                + hidden.replace("\"output_index\":1,", "").replace("\"item_id\":\"rs_1\",", "")
                + item(1, "done", hiddenItem) + MESSAGE_ADDED.replace("\"output_index\":1", "\"output_index\":2")
                + hidden.replace("\"output_index\":1,", "")
                + hidden.replace("\"output_index\":1", "\"output_index\":2")
                + MESSAGE_DONE.replace("\"output_index\":1", "\"output_index\":2") + EMPTY;
        assertEquals("one card", draw(events).text());
        assertEquals(List.of("one card"), previews);
    }

    @Test void longIdsSurviveRecoveryAndStillHidePrivateSnapshotsByIdAlone() throws Exception {
        String hidden = PART_DONE.replace("msg_1", "ws_1").replace("one card", "private")
                .replace("\"output_index\":1,", "");
        String events = (START + SEARCH_EVENTS + MESSAGE_ADDED + hidden + MESSAGE_DONE + EMPTY)
                .replace("ws_1", LONG_PREFIX + "s").replace("msg_1", LONG_PREFIX + "m");
        assertEquals("one card", draw(events).text());
        assertEquals(List.of("one card"), previews);
        assertEquals(Phase.COMPLETED, phases.getLast());
    }

    @Test void oversizedSupplementarySnapshotCannotRejectAValidTerminalAnswer() throws Exception {
        String oversized = PART_DONE.replace("one card", "A".repeat(SmallBuffer.TEXT_CHARS + 1));
        assertEquals("one card", draw(START + SEARCH_EVENTS + oversized + terminal(SEARCH + "," + MESSAGE)).text());
        assertEquals(List.of("one card"), previews);
    }

    @Test void reasoningBetweenTheSearchAndMessageDoesNotBecomePublicText() throws Exception {
        String reasoning = """
                {"id":"rs_1","type":"reasoning","status":"completed","encrypted_content":"private"}""";
        String events = START + SEARCH_EVENTS
                + item(1, "added", reasoning.replace("completed", "in_progress"))
                + item(1, "done", reasoning)
                + MESSAGE_EVENTS.replace("\"output_index\":1", "\"output_index\":2") + EMPTY;
        assertEquals("one card", draw(events).text());
        assertEquals(List.of("one card"), previews);
    }

    private static Stream<Arguments> invalidStreams() {
        String prefix = START + SEARCH_EVENTS;
        String beforeMessageDone = prefix + MESSAGE_ADDED + DELTA;
        return Stream.of(
                arguments("preview alone", START + DELTA + EMPTY),
                arguments("search followed by preview alone", prefix + DELTA + EMPTY),
                arguments("message never finished", beforeMessageDone + EMPTY),
                arguments("search never finished", ITEMS.replace(SEARCH_DONE, "") + EMPTY),
                arguments("search signal without search item", ITEMS.replace(SEARCH_ADDED, "")
                        .replace(SEARCH_DONE, "") + EMPTY),
                arguments("unfinished search status", ITEMS.replace(SEARCH_DONE,
                        SEARCH_DONE.replace("completed", "in_progress")) + EMPTY),
                arguments("unfinished message status", beforeMessageDone
                        + MESSAGE_DONE.replace("completed", "incomplete") + EMPTY),
                arguments("missing index", beforeMessageDone
                        + MESSAGE_DONE.replace("\"output_index\":1,", "") + EMPTY),
                arguments("missing item id", beforeMessageDone
                        + MESSAGE_DONE.replace("\"id\":\"msg_1\",", "") + EMPTY),
                arguments("non-string id", ITEMS.replace("\"msg_1\"", "1") + EMPTY),
                arguments("non-string search signal", ITEMS.replace("\"item_id\":\"ws_1\"", "\"item_id\":1")
                        .replace("ws_1", "1") + EMPTY),
                arguments("blank id", ITEMS.replace("msg_1", " ") + EMPTY),
                arguments("different suffix on long id", beforeMessageDone.replace("msg_1", LONG_PREFIX + "a")
                        + MESSAGE_DONE.replace("msg_1", LONG_PREFIX + "b") + EMPTY),
                arguments("repeated start", prefix + MESSAGE_ADDED + MESSAGE_EVENTS + EMPTY),
                arguments("repeated finished index", ITEMS + MESSAGE_DONE + EMPTY),
                arguments("two items at one index", prefix
                        + MESSAGE_EVENTS.replace("\"output_index\":1", "\"output_index\":0") + EMPTY),
                arguments("index gap", prefix
                        + MESSAGE_EVENTS.replace("\"output_index\":1", "\"output_index\":2") + EMPTY),
                arguments("repeated item id", prefix + MESSAGE_EVENTS.replace("msg_1", "ws_1") + EMPTY),
                arguments("different id on finish", beforeMessageDone + MESSAGE_DONE.replace("msg_1", "msg_2") + EMPTY),
                arguments("different type on finish", prefix + MESSAGE_ADDED.replace("message", "reasoning")
                        + DELTA + MESSAGE_DONE + EMPTY),
                arguments("not an assistant message", ITEMS.replace("assistant", "user") + EMPTY),
                arguments("nonfinal phase", ITEMS.replace("final_answer", "commentary") + EMPTY),
                arguments("unrecognized tool", ITEMS + item(2, "done",
                        "{\"id\":\"x_1\",\"type\":\"custom_tool_call\",\"status\":\"completed\"}") + EMPTY),
                arguments("different response id", ITEMS + EMPTY.replace("resp_1", "resp_2")),
                arguments("missing terminal id", ITEMS + EMPTY.replace("\"id\":\"resp_1\",", "")),
                arguments("DONE without terminal", ITEMS + DONE),
                arguments("missing output array", ITEMS + EMPTY.replace(",\"output\":[]", "")),
                arguments("terminal omits the search", ITEMS + terminal(MESSAGE)),
                arguments("terminal omits the message", ITEMS + terminal(SEARCH)),
                arguments("failure before terminal", ITEMS + "data: {\"type\":\"response.failed\"}\n\n" + EMPTY)
        );
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidStreams")
    void incompleteOrConflictingEvidenceNeverProducesAnAnswer(String label, String events) {
        assertThrows(Failure.class, () -> draw(events), label);
        assertFalse(phases.contains(Phase.COMPLETED));
    }

    @Test void aValidatedRecoveredAnswerSurvivesEventsBeyondItsTerminalFrame() throws Exception {
        var result = draw(ITEMS + EMPTY + "data: {\"type\":\"response.failed\"}\n\n");
        assertEquals("one card", result.text());
        assertEquals(List.of("one card"), previews);
        assertEquals(Phase.COMPLETED, phases.getLast());
    }

    @Test void emptyTerminalCannotAuthorizeADocumentReadOrContinuation() throws Exception {
        String tool = """
                {"type":"function_call","id":"fn_1","call_id":"call_1","namespace":"research",
                "name":"read_document","status":"completed","arguments":"{\\"id\\":\\"lemma\\"}"}"""
                .replace("\n", "");
        String events = ITEMS + item(2, "added", tool.replace("completed", "in_progress"))
                + item(2, "done", tool) + EMPTY;
        var reads = new ArrayList<String>();
        try (var client = open(events)) {
            assertThrows(Failure.class, () -> client.respond("fixture", "chosen", "high", "rules", "question",
                    true, Map.of("lemma", "private fixture"), 2, listener, reads::add));
        }
        assertTrue(reads.isEmpty());
        assertFalse(phases.contains(Phase.COMPLETED));
    }

    @Test void recoveryCannotBypassRequiredSourceMetadata() throws Exception {
        try (var client = open(ITEMS + EMPTY)) {
            assertThrows(Failure.class, () -> client.respondRound("fixture", "chosen", "high", "rules",
                    "question", true, listener, ignored -> { }));
        }
        assertFalse(phases.contains(Phase.COMPLETED));
    }
}
