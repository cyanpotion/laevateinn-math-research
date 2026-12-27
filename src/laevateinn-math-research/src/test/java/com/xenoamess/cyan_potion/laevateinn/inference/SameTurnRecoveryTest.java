package com.xenoamess.cyan_potion.laevateinn.inference;

import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity.Phase;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Failure;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.ArrayList;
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
    private static final String STREAM = """
            data: {"type":"response.created","response":{"id":"resp_round","status":"in_progress"}}

            %s
            data: {"type":"response.output_item.done","output_index":0,"item":%s}

            data: {"type":"response.output_item.done","output_index":1,"item":%s}

            data: {"type":"response.completed","response":{"id":"resp_round","status":"completed","output":[%s]}}

            """;

    private final List<String> requests = new CopyOnWriteArrayList<>();
    private final List<Phase> phases = new ArrayList<>();

    private ResponsesClient.Result round(String signals, String terminal) throws IOException, InterruptedException {
        byte[] data = STREAM.formatted(signals, SEARCH, MESSAGE, terminal).getBytes(UTF_8);
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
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
        try (var client = LoopbackResponses.open(server.getAddress().getPort())) {
            return client.respondRound("fixture", "chosen", "high", "rules", "question", true,
                    new ResponseActivity() {
                        @Override public void accept(String text) { }
                        @Override public void activity(Phase phase) { phases.add(phase); }
                    }, ignored -> { });
        } finally {
            server.stop(0);
        }
    }

    @AfterEach void noReplay() {
        assertEquals(List.of("POST /v1/responses"), requests);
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
