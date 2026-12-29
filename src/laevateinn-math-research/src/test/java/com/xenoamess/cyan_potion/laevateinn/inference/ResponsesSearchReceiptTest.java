package com.xenoamess.cyan_potion.laevateinn.inference;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Failure;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchTools;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static com.xenoamess.cyan_potion.laevateinn.inference.ResponseTransport.JSON;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/** Only the streamed items can supply evidence when the completed response has an empty output array. */
@Timeout(10)
class ResponsesSearchReceiptTest {
    private static final String URL = "https://example.test/graph";
    private static final String START = """
            data: {"type":"response.output_item.added","output_index":0,"item":{"id":"ws_graph","type":"web_search_call","status":"in_progress"}}

            data: {"type":"response.web_search_call.searching","item_id":"ws_graph","output_index":0}

            """;
    private static final String COMPLETED = """
            data: {"type":"response.web_search_call.completed","item_id":"ws_graph","output_index":0}

            """;
    private static final String END = """
            data: {"type":"response.output_item.done","output_index":1,"item":{"id":"msg_1","type":"message","status":"completed","role":"assistant","content":[{"type":"output_text","text":"review"}]}}

            data: {"type":"response.completed","response":{"id":"resp_1","status":"completed","output":[]}}

            """;

    private static ObjectNode search() {
        var item = JSON.createObjectNode().put("id", "ws_graph").put("type", "web_search_call");
        item.putObject("action").put("type", "search").putArray("sources")
                .addObject().put("type", "url").put("url", URL);
        return item;
    }

    private ResponsesClient.Result review(String signal, ObjectNode item) throws IOException, InterruptedException {
        String done = "data: {\"type\":\"response.output_item.done\",\"output_index\":0,\"item\":" + item + "}\n\n";
        byte[] body = (START + signal + done + END).getBytes(UTF_8);
        var posts = new AtomicInteger();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/responses", exchange -> {
            try (exchange) {
                posts.incrementAndGet();
                exchange.getRequestBody().readAllBytes();
                exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.start();
        try (var client = LoopbackResponses.open(server.getAddress().getPort())) {
            var tools = ResearchTools.reviewEvidence(Map.of("article.txt", "fixture"), () -> true);
            return client.respondWithTools("fixture", "chosen", "medium", "rules", "graph", true, tools, 1,
                    ignored -> { }, ignored -> { }, null);
        } finally {
            server.stop(0);
            assertEquals(1, posts.get());
        }
    }

    @Test void aMatchingCompletionSuppliesOnlyTheOmittedStatus() throws Exception {
        var result = review(COMPLETED, search());
        assertEquals("review", result.text());
        assertEquals(List.of(URL), result.searchSources());
    }

    @Test void searchingAloneCannotSupplyStatus() {
        assertEquals(ResponsesClient.ProtocolIssue.SEARCH_STATUS_MISSING,
                assertThrows(Failure.class, () -> review("", search())).protocolIssue());
    }

    @ParameterizedTest
    @ValueSource(strings = {"id", "index", "failed"})
    void anotherItemOrAnExplicitFailureCannotCompleteThisSearch(String conflict) {
        String signal = switch (conflict) {
            case "id" -> COMPLETED.replace("ws_graph", "ws_other");
            case "index" -> COMPLETED.replace("index\":0", "index\":1");
            default -> COMPLETED.replace("call.completed", "call.failed");
        };
        assertEquals("web_search_unverified", assertThrows(Failure.class, () -> review(signal, search())).code());
    }

    @Test void anExplicitItemFailureOverridesTheCompletionSignal() {
        var failed = search().put("status", "failed");
        assertEquals("incomplete_output_item", assertThrows(Failure.class, () -> review(COMPLETED, failed)).code());
    }

    @Test void aCompletionCannotClearAnActionError() {
        var failed = search();
        failed.withObject("/action").putObject("error").put("code", "failed");
        assertEquals(ResponsesClient.ProtocolIssue.SEARCH_ACTION_FAILED,
                assertThrows(Failure.class, () -> review(COMPLETED, failed)).protocolIssue());
    }

    @ParameterizedTest
    @ValueSource(strings = {"open_page", "find_in_page"})
    void visitingAPageCannotSatisfyTheRequiredSearch(String action) {
        var page = search();
        page.putObject("action").put("type", action).put("url", URL);
        assertEquals(ResponsesClient.ProtocolIssue.SEARCH_PAGES_ONLY,
                assertThrows(Failure.class, () -> review(COMPLETED, page)).protocolIssue());
    }
}
