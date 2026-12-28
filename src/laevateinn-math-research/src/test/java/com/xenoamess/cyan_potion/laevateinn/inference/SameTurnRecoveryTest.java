package com.xenoamess.cyan_potion.laevateinn.inference;

import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity.Phase;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Failure;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Stream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(10)
class SameTurnRecoveryTest {
    private static final String SEARCH = """
            {"id":"ws_1","type":"web_search_call","status":"completed",
            "action":{"type":"search","sources":[{"type":"url","url":"https://example.test/paper"}]}}""".replace("\n", "");
    private static final String MESSAGE = """
            {"id":"msg_1","type":"message","status":"completed","role":"assistant","phase":"final_answer",
            "content":[{"type":"output_text","text":"report"}]}""".replace("\n", "");
    private static final String OPEN = """
            {"id":"ws_2","type":"web_search_call","status":"completed",
             "action":{"type":"open_page","url":"https://example.test/errata"}}""".replace("\n", "");
    private static final String ITEMS = """
            data: {"type":"response.created","response":{"id":"resp_round","status":"in_progress"}}

            %s
            data: {"type":"response.output_item.done","output_index":0,"item":%s}

            data: {"type":"response.output_item.done","output_index":1,"item":%s}

            """;
    private static final String TERMINAL = """
            data: {"type":"response.completed","response":{"id":"resp_round","status":"completed","output":[%s]}}

            """;

    private final List<String> requests = new CopyOnWriteArrayList<>();
    private final List<Phase> phases = new ArrayList<>();

    private ResponsesClient.Result round(String signals, String terminal) throws IOException, InterruptedException {
        return round(List.of(ITEMS.formatted(signals, SEARCH, MESSAGE) + TERMINAL.formatted(terminal)));
    }

    private ResponsesClient.Result round(List<String> replies) throws IOException, InterruptedException {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try (exchange) {
                requests.add(exchange.getRequestMethod() + " " + exchange.getRequestURI());
                exchange.getRequestBody().readAllBytes();
                if (requests.size() > replies.size()) {
                    exchange.sendResponseHeaders(400, -1);
                    return;
                }
                byte[] data = replies.get(requests.size() - 1).getBytes(UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
                exchange.sendResponseHeaders(200, data.length);
                exchange.getResponseBody().write(data);
            }
        });
        server.start();
        try (var client = LoopbackResponses.open(server.getAddress().getPort())) {
            return client.respondRound("fixture", "chosen", "high", "rules", "question", true,
                    new ResponseActivity() {
                        @Override public void accept(String text) { }
                        @Override public void activity(Phase phase) { phases.add(phase); }
                    }, ignored -> { });
        } finally {
            server.stop(0);
            assertEquals(Collections.nCopies(replies.size(), "POST /v1/responses"), requests);
        }
    }

    @Test void finishedItemsWithoutCompletionRequireANewConfirmedResponse() throws Exception {
        String unfinished = ITEMS.formatted("", SEARCH, MESSAGE);
        String recovered = (unfinished + TERMINAL.formatted("")).replace("resp_round", "resp_resumed")
                .replace("/paper", "/verified").replace("report", "final report");
        var result = round(List.of(unfinished, recovered));
        assertEquals("resp_resumed", result.responseId());
        assertEquals("final report", result.text());
        assertEquals(List.of("https://example.test/verified"), result.searchSources());
        assertEquals(1, Collections.frequency(phases, Phase.RETRYING));
        assertEquals(1, Collections.frequency(phases, Phase.COMPLETED));
        assertEquals(Phase.COMPLETED, phases.getLast());
    }

    @Test void aRecoveredSearchListsOnlyItsOwnOpenedPagesInServiceOrder() throws Exception {
        String unfinished = ITEMS.formatted("", OPEN.replace("errata", "abandoned"), MESSAGE);
        String early = OPEN.replace("errata", "校订?from=search");
        String find = OPEN.replace("ws_2", "ws_3").replace("open_page", "find_in_page");
        String duplicate = OPEN.replace("ws_2", "ws_4").replace("errata", "paper#footnote");
        String signed = OPEN.replace("ws_2", "ws_5").replace("errata", "signed?token=private");
        String failed = OPEN.replace("ws_2", "ws_6").replace("\"url\":", "\"status\":\"failed\",\"url\":")
                .replace("errata", "unavailable");
        String late = OPEN.replace("ws_2", "ws_7").replace("errata", "too-late");
        String output = String.join(",", early, SEARCH, find, duplicate, signed, failed, MESSAGE, late);
        var result = round(List.of(unfinished, TERMINAL.formatted(output).replace("resp_round", "resp_recovered")));
        assertEquals(List.of("https://example.test/%E6%A0%A1%E8%AE%A2", "https://example.test/paper",
                "https://example.test/errata"), result.searchSources());
        assertEquals(1, Collections.frequency(phases, Phase.RETRYING));
    }

    @Test void pageActionsCannotReplaceTheSearchOrItsRequiredSourceMetadata() {
        var failed = assertThrows(Failure.class, () -> round(List.of(TERMINAL.formatted(OPEN + "," + MESSAGE))));
        assertEquals("web_search_unverified", failed.code());
    }

    @Test void anOpenedPageCannotRescueASearchWithNoPublicResultsOrCitations() {
        var items = String.join(",", SEARCH.replace("example.test", "localhost"), OPEN, MESSAGE);
        var failed = assertThrows(Failure.class, () -> round(List.of(TERMINAL.formatted(items))));
        assertEquals("web_search_no_source", failed.code());
    }

    @Test void aResumedTerminalCannotBorrowTheInterruptedRequestsSearch() {
        String unfinished = ITEMS.formatted("", SEARCH, MESSAGE);
        String answerOnly = TERMINAL.formatted(MESSAGE).replace("resp_round", "resp_next");
        Failure error = assertThrows(Failure.class, () -> round(List.of(unfinished, answerOnly)));
        assertEquals("web_search_unverified", error.code());
        assertEquals(1, Collections.frequency(phases, Phase.RETRYING));
        assertFalse(phases.contains(Phase.COMPLETED));
    }

    private static String signal(String state, String id, Integer index) {
        return "data: {\"type\":\"response.web_search_call." + state + "\",\"item_id\":\"" + id + "\""
                + (index == null ? "" : ",\"output_index\":" + index) + "}\n\n";
    }

    private static Stream<String> matching() {
        return Stream.of("", signal("completed", "ws_1", null), signal("in_progress", "ws_1", 0),
                signal("searching", "ws_1", null) + signal("completed", "ws_1", 0),
                signal("in_progress", "ws_1", 0) + signal("searching", "ws_1", null) + signal("completed", "ws_1", 0));
    }

    @ParameterizedTest
    @MethodSource("matching")
    void aFinishedSearchNeedsNoSeparateProgressOrIndexOnTheSignal(String signals) throws Exception {
        var result = round(signals, "");
        assertEquals("report", result.text());
        assertEquals(List.of("https://example.test/paper"), result.searchSources());
        assertEquals(Phase.COMPLETED, phases.getLast());
    }

    private static Stream<String> conflicting() {
        return Stream.of("data: {\"type\":\"response.web_search_call.searching\",\"output_index\":0}\n\n",
                signal("completed", " ", 0), signal("in_progress", "ws_other", 2), signal("searching", "ws_other", null),
                signal("completed", "ws_other", 0), signal("completed", "msg_1", 1),
                signal("completed", "ws_1", -1), signal("completed", "ws_1", 1),
                signal("searching", "ws_1", null) + signal("completed", "ws_1", 1),
                signal("searching", "ws_1", 1) + signal("completed", "ws_1", 0));
    }

    @ParameterizedTest
    @MethodSource("conflicting")
    void anotherCompletedSearchCannotCoverAnUnmatchedSignal(String signals) {
        Failure error = assertThrows(Failure.class, () -> round(signals, ""));
        assertEquals(ResponsesClient.Kind.INCOMPLETE, error.kind());
        assertEquals("web_search_unverified", error.code());
        assertFalse(phases.contains(Phase.COMPLETED));
    }

    @Test void aCompleteTerminalListSupersedesUnreliableProgress() throws Exception {
        var result = round(signal("searching", "ws_other", 0),
                SEARCH.replace("/paper", "/journal") + "," + MESSAGE.replace("report", "final report"));
        assertEquals("final report", result.text());
        assertEquals(List.of("https://example.test/journal"), result.searchSources());
        assertEquals(Phase.COMPLETED, phases.getLast());
    }
}
