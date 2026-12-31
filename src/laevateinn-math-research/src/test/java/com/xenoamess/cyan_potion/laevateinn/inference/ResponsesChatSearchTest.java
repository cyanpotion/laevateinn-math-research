package com.xenoamess.cyan_potion.laevateinn.inference;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.accounts.UsageWindows;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity.Phase;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(10)
class ResponsesChatSearchTest {
    private static final String MESSAGE = """
            {"type":"message","role":"assistant","status":"completed","phase":"final_answer",
             "content":[{"type":"output_text","text":"答案","annotations":[
                {"type":"url_citation","url":"https://example.test/cited#section"},
                {"type":"url_citation","url":"http://localhost/private"}]}]}""";
    private final Queue<JsonNode> requests = new ConcurrentLinkedQueue<>();
    private final List<UsageWindows> windows = new ArrayList<>();
    private final List<Phase> phases = new ArrayList<>();
    private final List<String> previews = new ArrayList<>();
    private final List<List<String>> opened = new ArrayList<>();
    private final ResponseActivity listener = new ResponseActivity() {
        @Override public void activity(Phase phase) { phases.add(phase); }
        @Override public void chatOpenedPages(List<String> pages) { opened.add(pages); }
        @Override public void accept(String value) { previews.add(value); }
    };

    private ResponsesClient.Result ask(String events, String... items) throws IOException, InterruptedException {
        return ask(List.of(), events, items);
    }

    private ResponsesClient.Result ask(List<String> interrupted, String events, String... items)
            throws IOException, InterruptedException {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/responses", exchange -> {
            try (exchange) {
                requests.add(ResponseTransport.JSON.readTree(exchange.getRequestBody()));
                exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
                exchange.getResponseHeaders().set("x-codex-primary-used-percent", "25");
                exchange.getResponseHeaders().set("x-codex-primary-window-minutes", "300");
                String terminal = "data: {\"type\":\"response.completed\",\"response\":{\"status\":\"completed\","
                        + "\"usage\":{\"input_tokens\":41,\"output_tokens\":8},\"output\":["
                        + String.join(",", items).replace("\n", "") + "]}}\n\n";
                int attempt = requests.size() - 1;
                byte[] body = (attempt < interrupted.size() ? interrupted.get(attempt) : events + terminal).getBytes(UTF_8);
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.start();
        URI base = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/v1/");
        try (var client = new ResponsesClient(base, HttpClient.Builder.NO_PROXY)) {
            return client.respondChat("fixture", "chosen", "high", "rules",
                    List.of(new ChatTurns.Turn("前问", "前答")), "追问", listener, windows::add);
        } finally {
            server.stop(0);
            assertEquals(interrupted.size() + 1, requests.size());
        }
    }

    @Test void chatCanAnswerWithoutSearchingAndKeepsOnlyExplicitHistory() throws Exception {
        var answer = ask("", MESSAGE);
        assertEquals("答案", answer.text());
        assertTrue(answer.searchSources().isEmpty(), "An annotation alone does not prove a search");
        assertTrue(answer.documentsRead().isEmpty());
        assertEquals(1, answer.requests());
        assertEquals(41, answer.inputTokens());
        assertEquals(8, answer.outputTokens());
        assertEquals(1, windows.size());
        assertFalse(phases.contains(Phase.SEARCHING));
        assertFalse(phases.contains(Phase.SEARCHED));
        assertEquals(Phase.COMPLETED, phases.getLast());

        JsonNode request = requests.element();
        assertEquals(ResponseTransport.JSON.readTree("""
                [{"role":"user","content":"前问"},{"role":"assistant","content":"前答"},
                 {"role":"user","content":"追问"}]"""), request.path("input"));
        assertEquals(ResponseTransport.JSON.readTree("""
                [{"type":"web_search"}]"""), request.path("tools"));
        assertTrue(!request.has("tool_choice") || "auto".equals(request.path("tool_choice").textValue()));
        assertEquals(1, request.path("include").size());
        assertEquals("web_search_call.action.sources", request.at("/include/0").textValue());
        assertEquals("chosen", request.path("model").textValue());
        assertEquals("high", request.at("/reasoning/effort").textValue());
        assertEquals("rules", request.path("instructions").textValue());
        assertTrue(request.path("stream").asBoolean());
        assertFalse(request.path("store").asBoolean(true));
        assertFalse(request.has("previous_response_id"));
        assertFalse(request.has("conversation"));
    }

    @Test void searchReportsActivityAndKeepsOnlyDistinctPublicPages() throws Exception {
        var answer = ask("""
                data: {"type":"response.web_search_call.searching","item_id":"ws_1","query":"private"}

                data: {"type":"response.web_search_call.completed","item_id":"ws_1"}

                """, """
                {"type":"web_search_call","id":"ws_1","status":"completed","action":{"type":"search","sources":[
                    {"type":"url","url":"https://EXAMPLE.test:443/paper?topic=private"},
                    {"type":"url","url":"https://example.test/paper#duplicate"},
                    {"type":"url","url":"https://example.test/signed?token=private"},
                    {"type":"url","url":"https://example.test/incomplete","status":"failed"}]}}""", MESSAGE);
        assertEquals(List.of("https://example.test/paper", "https://example.test/cited"), answer.searchSources());
        assertTrue(opened.isEmpty(), "Neither a search hit nor a citation proves page access");
        assertEquals(List.of(Phase.CONNECTING, Phase.CONNECTED, Phase.ACCEPTED, Phase.SEARCHING,
                Phase.SEARCHED, Phase.GENERATING, Phase.COMPLETED), phases);
        assertEquals(List.of("答案"), previews);
    }

    @Test void searchWithoutAnySafeSourceStillReturnsTheAnswer() throws Exception {
        var answer = ask("", """
                {"type":"web_search_call","status":"completed","action":{"type":"search","sources":[
                    {"type":"url","url":"file:///local"},
                    {"type":"url","url":"http://127.0.0.1/private"},
                    {"type":"url","url":"http://[::1]/private"},
                    {"type":"url","url":"https://host.internal/private"}]}}""",
                MESSAGE.replace("https://example.test/cited#section", "https://host.local/"));
        assertTrue(answer.searchSources().isEmpty());
        assertEquals("答案", answer.text());
        assertTrue(phases.contains(Phase.SEARCHED));
    }

    @Test void delayedSnapshotsWithoutAnIndexDoNotDuplicateAReplyInTheNextRequest() throws Exception {
        String lost = """
                data: {"type":"response.output_item.added","output_index":0,
                data: "item":{"id":"msg_1","type":"message","role":"assistant"}}

                data: {"type":"response.output_text.delta","item_id":"msg_1","delta":"甲"}

                data: {"type":"response.output_item.added","output_index":1,
                data: "item":{"id":"msg_2","type":"message","role":"assistant"}}

                data: {"type":"response.output_text.done","item_id":"msg_1","text":"甲"}

                data: {"type":"response.output_text.delta","item_id":"msg_2","delta":"乙"}

                data: {"type":"response.output_item.done","item":{"id":"msg_1","type":"message",
                data: "role":"assistant","status":"completed","content":[{"type":"output_text","text":"甲"}]}}

                """;
        assertEquals("答案", ask(List.of(lost), "", MESSAGE).text());
        requests.remove();
        assertEquals("甲乙", requests.element().at("/input/3/content").textValue());
        assertEquals(List.of("甲", "乙", "答案"), previews);
    }

    @Test void onlyPublicHintsFollowAReconnectAndOnlyTheFinalSearchSuppliesSources() throws Exception {
        var lost = """
                data: {"type":"response.output_item.done","output_index":0,
                data: "item":{"type":"web_search_call","id":"ws_1","status":"completed",
                data: "action":{"type":"search","query":"private","sources":[
                data: {"type":"url","url":"https://example.test/first?topic=private"},
                data: {"type":"url","url":"http://localhost/private"}]}}}

                data: {"type":"response.reasoning_text.delta","delta":"private reasoning"}

                data: {"type":"response.output_text.delta","output_index":1,"delta":"公开草稿"}

                """;
        var answer = ask(List.of(lost), "", """
                {"type":"web_search_call","status":"completed","action":{"type":"open_page",
                 "url":"https://example.test/final"}}""", MESSAGE);
        assertEquals("答案", answer.text());
        assertEquals(List.of("https://example.test/final", "https://example.test/cited"), answer.searchSources());
        assertEquals(List.of(List.of("https://example.test/final")), opened);
        assertEquals(List.of("公开草稿", "答案"), previews);
        assertEquals(2, windows.size());
        int retry = phases.indexOf(Phase.RETRYING);
        assertTrue(phases.indexOf(Phase.GENERATING) >= 0 && retry > phases.indexOf(Phase.GENERATING));
        assertEquals(Phase.CONNECTING, phases.get(retry + 1));
        assertEquals(Phase.COMPLETED, phases.getLast());

        var original = requests.remove();
        var next = requests.element();
        assertEquals(original.required("tools"), next.required("tools"));
        assertEquals(original.required("include"), next.required("include"));
        var input = next.required("input");
        assertEquals(5, input.size());
        for (int i = 0; i < 3; i++) assertEquals(original.path("input").get(i), input.get(i));
        assertEquals("assistant", input.at("/3/role").textValue());
        assertTrue(input.at("/3/content").asText().contains("公开草稿"));
        assertTrue(input.at("/3/content").asText().contains("https://example.test/first"));
        assertEquals("user", input.at("/4/role").textValue());
        assertFalse(next.toString().contains("private"));
        assertFalse(next.toString().contains("localhost"));
    }

    @Test void openedPagesAreVisibleEvenWithoutSearchSnippetsOrInlineCitations() throws Exception {
        var answer = ask("", """
                {"type":"web_search_call","status":"completed","action":{"type":"open_page",
                 "url":"https://example.test/notes"}}""", """
                {"type":"web_search_call","status":"completed","action":{"type":"find_in_page",
                 "url":"https://example.test/notes#definition"}}""", """
                {"type":"web_search_call","status":"completed","action":{"type":"open_page",
                 "url":"https://host.local/private"}}""", """
                {"type":"message","role":"assistant","status":"completed","content":[{"type":"output_text","text":"答案"}]}""");
        assertEquals(List.of("https://example.test/notes", "https://example.test/notes#definition"), answer.searchSources());
        assertEquals(List.of(answer.searchSources()), opened);
    }

    @Test void onlySuccessfulPreAnswerPageActionsForTheDisplayedAddressAreMarkedOpened() throws Exception {
        var answer = ask("", """
                {"type":"web_search_call","status":"completed","action":{"type":"search","sources":[
                 {"type":"url","url":"https://example.test/paper"}]}}""", """
                {"type":"web_search_call","status":"completed","action":{"type":"find_in_page",
                 "url":"https://example.test/paper#proof"}}""", """
                {"type":"web_search_call","status":"completed","action":{"type":"open_page",
                 "url":"https://example.test/catalog?document=1"}}""", MESSAGE, """
                {"type":"web_search_call","status":"completed","action":{"type":"open_page",
                 "url":"https://example.test/cited"}}""");
        assertEquals(List.of("https://example.test/paper", "https://example.test/paper#proof", "https://example.test/catalog?document=1",
                "https://example.test/cited"), answer.searchSources());
        assertEquals(List.of(List.of("https://example.test/paper#proof")), opened);
    }

    @Test void noLocalToolCanReadDocumentsOrStartAContinuation() {
        var failed = assertThrows(ResponsesClient.Failure.class, () -> ask("", """
                {"type":"function_call","namespace":"research","name":"read_document","status":"completed",
                 "call_id":"call_1","arguments":"{\\"id\\":\\"private\\"}"}""", MESSAGE));
        assertEquals(ResponsesClient.Kind.TOOL, failed.kind());
        assertFalse(phases.contains(Phase.COMPLETED));
    }

    @Test void anExplicitSearchFailureCannotBecomeAnUnsearchedAnswer() {
        var failed = assertThrows(ResponsesClient.Failure.class, () -> ask("", """
                {"type":"web_search_call","status":"completed","action":{"type":"search","status":"failed",
                 "sources":[{"type":"url","url":"https://example.test/failed"}]}}""", MESSAGE));
        assertEquals("web_search_unverified", failed.code());
        assertTrue(opened.isEmpty());
        assertFalse(phases.contains(Phase.SEARCHED));
        assertFalse(phases.contains(Phase.COMPLETED));
    }
}
