package com.xenoamess.cyan_potion.laevateinn.inference;

import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Failure;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(15)
class ResponseOutputIndexTest {
    private static final int SEARCHES = 4097;
    private static final String SEARCH = """
            {"type":"web_search_call","status":"completed","action":{"type":"search","query":"q"},"id":"ws_%d"}""";
    private static final String TEXT = """
            {"type":"output_text","text":"x"}""";
    private static final String MESSAGE = """
            {"id":"msg","type":"message","status":"completed","role":"assistant","content":[%s]}""";
    private static final String END = """
            data: {"type":"response.completed","response":{"id":"resp","status":"completed","output":[]}}

            """;

    private static String done(long index, String item) {
        return "data: {\"type\":\"response.output_item.done\",\"output_index\":" + index
                + ",\"item\":" + item + "}\n\n";
    }

    private static String searches() {
        var events = new StringBuilder();
        for (int i = 0; i < SEARCHES; i++) {
            events.append("data: {\"type\":\"response.web_search_call.completed\",\"item_id\":\"ws_")
                    .append(i).append("\",\"output_index\":").append(i).append("}\n\n")
                    .append(done(i, SEARCH.formatted(i)));
        }
        return events.toString();
    }

    private final List<String> previews = new ArrayList<>();
    private final ResponseActivity listener = new ResponseActivity() {
        @Override public void accept(String value) { previews.add(value); }
        @Override public void activity(Phase phase) { }
    };

    private String replay(String events) throws IOException, InterruptedException {
        var requests = new AtomicInteger();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/responses", exchange -> {
            try (exchange) {
                requests.incrementAndGet();
                exchange.getRequestBody().readAllBytes();
                exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
                exchange.sendResponseHeaders(200, 0);
                exchange.getResponseBody().write((events + END).getBytes(UTF_8));
            }
        });
        server.start();
        try (var client = LoopbackResponses.open(server.getAddress().getPort())) {
            return client.respondWithSearch("fixture", "chosen", "medium", "rules", "q", listener).text();
        } finally {
            server.stop(0);
            assertEquals(1, requests.get());
        }
    }

    @Test void contiguousItemsAndTheirPublicPartsSurviveTheOldIndexLimit() throws Exception {
        String parts = (TEXT + ",").repeat(4097) + TEXT;
        String events = searches() + """
                data: {"type":"response.output_item.added","output_index":4097,"item":{"id":"msg","type":"message","role":"assistant"}}

                data: {"type":"response.output_text.done","item_id":"ws_4096","text":"hidden by id"}

                data: {"type":"response.output_text.done","output_index":4096,"text":"hidden by index"}

                """ + done(SEARCHES, MESSAGE.formatted(parts));
        assertEquals("x".repeat(4098), replay(events));
        assertEquals(4098, previews.size());
        assertTrue(previews.stream().allMatch("x"::equals));
    }

    @Test void aSparsePrivateIndexCannotAllocateByIndexOrFillAResponseGap() {
        String events = done(0, SEARCH.formatted(0)) + done(1, MESSAGE.formatted(TEXT))
                + done(Integer.MAX_VALUE, "{\"id\":\"rs\",\"type\":\"reasoning\"}") + """
                data: {"type":"response.output_text.done","output_index":2147483647,"text":"hidden"}

                """;
        assertEquals("web_search_unverified", assertThrows(Failure.class, () -> replay(events)).code());
        assertEquals(List.of("x"), previews);
    }

    @ParameterizedTest
    @ValueSource(strings = {"4294967297", "-1", "1.0", "\"1\"", "null"})
    void malformedPositionsCannotAliasAValidMessageIndex(String index) {
        String events = done(0, SEARCH.formatted(0)) + done(1, MESSAGE.formatted(TEXT))
                .replace("\"output_index\":1", "\"output_index\":" + index);
        assertEquals("web_search_unverified", assertThrows(Failure.class, () -> replay(events)).code());
        assertTrue(previews.isEmpty());
    }

    @ParameterizedTest
    @ValueSource(strings = {"repeated index", "repeated id", "conflicting search"})
    void invalidHighPositionsCannotRepairAnEmptyTerminal(String conflict) {
        String extra = switch (conflict) {
            case "repeated index" -> done(4096, SEARCH.formatted(4097));
            case "repeated id" -> done(4098, SEARCH.formatted(4096));
            default -> """
                    data: {"type":"response.web_search_call.completed","item_id":"ws_4096","output_index":4097}

                    """;
        };
        String events = searches() + done(SEARCHES, MESSAGE.formatted(TEXT)) + extra;
        assertEquals("web_search_unverified", assertThrows(Failure.class, () -> replay(events)).code());
    }
}
