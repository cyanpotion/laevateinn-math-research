package com.xenoamess.cyan_potion.laevateinn.inference;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Failure;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Kind;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Progress;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ResponsesClientTest {
    private static final String DELTA = """
            : keep-alive

            event: response.output_text.delta
            data: {"type":"response.output_text.delta",
            data: "delta":"预览"}

            """;
    private static final String CALL = """
            {"type":"function_call","namespace":"research","name":"read_document",
             "call_id":"call_1","arguments":"{\\"id\\":\\"lemma\\"}","status":"completed"}""";
    private static final String MESSAGE = """
            {"type":"message","role":"assistant","status":"completed","content":[{"type":"output_text","text":"已完成"}]}""";
    private static final String SEARCH = """
            {"type":"web_search_call","status":"completed","action":{"type":"search","query":"question"}}""";
    private static final String TOKEN = "fake-oauth";
    private record Reply(int status, String data) { }
    private record Request(String route, String auth, JsonNode body) { }
    private final Queue<Reply> replies = new ConcurrentLinkedQueue<>();
    private final Queue<Request> requests = new ConcurrentLinkedQueue<>();
    private final List<String> reads = new ArrayList<>();
    private final List<String> preview = new ArrayList<>();
    private HttpServer server;
    private ResponsesClient client;

    @BeforeEach
    void open() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try (exchange) {
                requests.add(new Request(exchange.getRequestMethod() + " " + exchange.getRequestURI(),
                        exchange.getRequestHeaders().getFirst("Authorization"),
                        ResponseTransport.JSON.readTree(exchange.getRequestBody().readAllBytes())));
                Reply reply = replies.poll();
                if (reply == null) {
                    exchange.sendResponseHeaders(400, -1);
                    return;
                }
                exchange.getResponseHeaders().set("x-request-id", "req_test");
                exchange.getResponseHeaders().set("Retry-After", reply.status() == 503 ? "0" : "30");
                byte[] bytes = reply.data().getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(reply.status(), bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        server.start();
        client = new ResponsesClient(URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/v1/"),
                null, SmallBuffer.BUDGET);
    }

    @AfterEach
    void close() {
        client.close();
        server.stop(0);
    }

    private static String completed(String output) {
        return completed(output, "{\"input_tokens\":5,\"output_tokens\":3}");
    }

    private static String completed(String output, String usage) {
        return "data: {\"type\":\"response.completed\",\"response\":{\"id\":\"resp_fake\",\"status\":\"completed\",\"output\":["
                + output.replace("\n", "") + "],\"usage\":" + usage + "}}\n\n";
    }

    private void assertRoundUsage(String body, long input, long output) throws Exception {
        replies.add(new Reply(200, body));
        var receipts = new ArrayList<List<Long>>();
        var result = client.respondRound(TOKEN, "chosen", "high", "rules", "question", false,
                preview::add, new ResponsesClient.RoundProgress() {
                    @Override public void accept(Progress event) { }
                    @Override public void usage(long in, long out) { receipts.add(List.of(in, out)); }
                });
        assertEquals("已完成", result.text());
        assertEquals(input, result.inputTokens());
        assertEquals(output, result.outputTokens());
        assertEquals(input >= 0 && output >= 0 ? List.of(List.of(input, output)) : List.of(), receipts);
    }

    @Test void terminalUsageKeepsReportedCountsWithoutReconstructingMissingOnes() throws Exception {
        assertRoundUsage(completed(MESSAGE), 5, 3);
        assertRoundUsage(DELTA + completed(MESSAGE), 5, 3);
        assertRoundUsage(completed(MESSAGE, "{\"input_tokens\":5,\"output_tokens\":3,\"total_tokens\":8}"), 5, 3);
        assertRoundUsage(completed(MESSAGE, "{\"input_tokens\":0}"), 0, -1);
        assertRoundUsage(completed(MESSAGE, "{\"output_tokens\":3,\"total_tokens\":8}"), -1, 3);
        assertEquals(List.of("预览"), preview);
        assertEquals(5, requests.size());
    }

    @Test void contradictoryTotalsWithholdUsageWithoutRejectingOrRepeatingTheAnswer() throws Exception {
        for (String total : List.of("7", "9", "-1", "null", "\"8\"", "8.0", "9223372036854775808")) {
            assertRoundUsage(completed(MESSAGE, "{\"input_tokens\":5,\"output_tokens\":3,\"total_tokens\":"
                    + total + "}"), -1, -1);
        }
        assertRoundUsage(DELTA + completed(MESSAGE, "{\"output_tokens\":3,\"total_tokens\":2}"), -1, -1);
        assertEquals(8, requests.size());
    }

    @Test void aStreamedChatReturnsTheAnswerButDoesNotCountConflictingUsage() throws Exception {
        replies.add(new Reply(200, DELTA + completed(MESSAGE,
                "{\"input_tokens\":5,\"output_tokens\":3,\"total_tokens\":9}")));
        var result = client.respondChat(TOKEN, "chosen", "high", "rules", List.of(), "question", preview::add, null);
        assertEquals("已完成", result.text());
        assertEquals(List.of("预览"), preview);
        assertEquals(-1, result.inputTokens());
        assertEquals(-1, result.outputTokens());
        assertEquals(1, requests.size());
    }

    @Test void aConflictingToolReceiptStaysUnknownAfterAValidContinuation() throws Exception {
        replies.add(new Reply(200, DELTA + completed(CALL,
                "{\"input_tokens\":5,\"output_tokens\":3,\"total_tokens\":9}")));
        replies.add(new Reply(200, completed(MESSAGE)));
        assertEquals(new ResponsesClient.Result("已完成", "resp_fake", 2, -1, -1, List.of("lemma")), ask(2));
        assertEquals(List.of("lemma"), reads);
        assertEquals(2, requests.size());
    }

    @Test void drawUsesOnlyCompletedPageActionsBeforeTheAnswerAndKeepsTheTextSeparate() throws Exception {
        replies.add(new Reply(200, completed("""
                {"type":"web_search_call","status":"completed","action":{"type":"open_page","url":"https://example.org/a?x=1"}},
                {"type":"web_search_call","status":"completed","action":{"type":"find_in_page","url":"https://EXAMPLE.org/a#s"}},
                {"type":"web_search_call","status":"completed","action":{"type":"open_page","url":"https://example.org/b?token=redacted"}},
                {"type":"web_search_call","status":"completed","action":{"type":"open_page","url":"https://example.org/c","status":"failed"}},
                {"type":"message","role":"assistant","status":"completed","content":[{"type":"output_text","text":"https://example.org/self"}]},
                {"type":"web_search_call","status":"completed","action":{"type":"open_page","url":"https://example.org/late"}}
                """)));
        var result = client.respondDraw(TOKEN, "model", "high", "rules", "one", preview::add, null);
        assertEquals(List.of("https://example.org/a"), result.opened());
        assertTrue(result.references().isEmpty());
        assertEquals("https://example.org/self", result.text());
        assertFalse(result.toString().contains("example.org"));
        assertEquals("web_search_call.action.sources", requests.remove().body().at("/include/0").textValue());
        assertTrue(requests.isEmpty());
    }

    @Test void reconnectDoesNotReplayDrawProgressAsDraftOrSuppressTheNextAttemptsEvents() throws Exception {
        var events = new ArrayList<String>();
        var listener = new ResponseActivity() {
            @Override public void activity(Phase phase) { if (phase == Phase.RETRYING) events.add("retry"); }
            @Override public void accept(String text) { preview.add(text); }
            @Override public void searchQuery(String text) { events.add(text); }
            @Override public void drawCommentary(String text) { events.add(text); }
        };
        String search = SEARCH.replace("question", "four color theorem");
        String note = message("commentary", "核对定理");
        String items = """
                data: {"type":"response.output_item.done","output_index":0,"item":%s}

                data: {"type":"response.output_item.done","output_index":1,"item":%s}

                """.formatted(search, note);
        replies.add(new Reply(200, items));
        replies.add(new Reply(200, items + completed(String.join(",", search, note, message("final_answer", "result")))));
        var result = client.respondDraw(TOKEN, "chosen", "high", "rules", "question", listener, null);
        assertEquals("result", result.text());
        assertEquals(List.of("result"), preview);
        assertEquals(List.of("four color theorem", "核对定理", "retry", "four color theorem", "核对定理"), events);
        assertEquals(2, requests.size());
        assertEquals(requests.remove().body(), requests.remove().body());
    }

    @Test void drawSearchMetadataAndCitationsCannotStandInForAnOpenedPage() throws Exception {
        replies.add(new Reply(200, completed("""
                {"type":"web_search_call","status":"completed","action":{"type":"search","sources":[
                  {"type":"url","url":"https://example.org/a#s"},{"type":"url","url":"https://example.org/a"},
                  {"type":"url","url":"http://localhost/private"}]}},
                {"type":"message","role":"assistant","status":"completed","content":[{"type":"output_text",
                  "text":"https://example.org/claimed","annotations":[{"type":"url_citation","url":"https://example.org/b"}]}]}
                """)));
        var result = client.respondDraw(TOKEN, "model", "high", "rules", "one", preview::add, null);
        assertTrue(result.opened().isEmpty());
        assertEquals(List.of("https://example.org/a", "https://example.org/b"), result.references());
        replies.add(new Reply(200, completed(SEARCH + "," + MESSAGE)));
        var next = client.respondDraw(TOKEN, "model", "high", "rules", "another", preview::add, null);
        assertTrue(next.opened().isEmpty());
        assertTrue(next.references().isEmpty());
        assertEquals(2, requests.size());
    }

    private ResponsesClient.Result ask(int budget) throws IOException, InterruptedException {
        return client.respond(TOKEN, "gpt-6.10-astra", "xhigh", "rules", "question", true,
                Map.of("lemma", "approved text"), budget, preview::add, reads::add);
    }

    @Test
    void catalogIsAccountScopedOrderedAndUsesNumericVersions() throws Exception {
        replies.add(new Reply(200, """
                {"models":[
                  {"slug":"gpt-6.9-astra","display_name":"Nine","visibility":"list"},
                  {"slug":"gpt-8-astra","display_name":"Hidden","visibility":"hide"},
                  {"slug":"gpt-6.10-astra","display_name":"Ten","visibility":"list",
                   "supported_reasoning_levels":[{"effort":"high"},{"effort":"xhigh"}]},
                  {"slug":"gpt-7-astra-preview","display_name":"Preview","visibility":"list"}
                ]}"""));
        List<Model> models = client.models(TOKEN);
        assertEquals(List.of("Nine", "Ten", "Preview"), models.stream().map(Model::displayName).toList());
        assertEquals(new Model("gpt-6.10-astra", "Ten", List.of("high", "xhigh")),
                ResponsesClient.latestAstra(models));
        replies.add(new Reply(200, "{\"models\":[]}"));
        assertTrue(client.models("another").isEmpty());
        Request first = requests.remove();
        assertEquals("GET /v1/models", first.route());
        assertEquals("Bearer " + TOKEN, first.auth());
        assertEquals("Bearer another", requests.remove().auth());
    }

    @Test
    void visibleModelsRetainTheirOwnPositiveIntegralTokenLimits() throws Exception {
        replies.add(new Reply(200, """
                {"models":[
                  {"slug":"primary","display_name":"A","visibility":"list",
                   "context_window":200000,"max_context_window":400000,"auto_compact_token_limit":180000},
                  {"slug":"fallback","display_name":"B","visibility":"list","max_context_window":3000000000},
                  {"slug":"unknown","display_name":"C","visibility":"list",
                   "context_window":"5000","max_context_window":200.5,"auto_compact_token_limit":9223372036854775808},
                  {"slug":"negative","display_name":"D","visibility":"list",
                   "context_window":-1,"max_context_window":64000,"auto_compact_token_limit":-2},
                  {"slug":"hidden","display_name":"E","visibility":"hide","context_window":1000}
                ]}
                """));
        assertEquals(List.of(new Model("primary", "A", List.of(), 200000, 180000),
                new Model("fallback", "B", List.of(), 3000000000L, 0),
                new Model("unknown", "C", List.of()),
                new Model("negative", "D", List.of(), 64000, 0)), client.models(TOKEN));
    }

    @Test
    void repeatedCatalogEntriesDoNotTrapThePlayerOnTheFirstModelOrEffort() throws Exception {
        String first = """
                {"slug":"gpt-7-astra","display_name":"Astra","visibility":"list",
                 "supported_reasoning_levels":["high",{"effort":"high"},"xhigh"]}""";
        String next = """
                {"slug":"chosen","display_name":"Another","visibility":"list"}""";
        replies.add(new Reply(200, "{\"models\":[" + first + "," + first + "," + next + "]}"));
        List<Model> catalog = client.models(TOKEN);
        assertEquals(List.of(new Model("gpt-7-astra", "Astra", List.of("high", "xhigh")),
                new Model("chosen", "Another", List.of())), catalog);
        assertEquals(catalog.getFirst(), ResponsesClient.latestAstra(catalog));

        // A contradictory record must not silently grant an effort which one entry denies.
        replies.add(new Reply(200, "{\"models\":[" + first + "," + first.replace("xhigh", "low") + "]}"));
        assertEquals(Kind.MODEL, assertThrows(Failure.class, () -> client.models(TOKEN)).kind());
    }

    @Test
    void anInvalidNewerEntryCannotSilentlySelectAnOlderAstra() {
        String visible = """
                {"slug":"gpt-7-astra","display_name":"Astra","visibility":"list"}""";
        for (String entry : List.of(visible.replace("\"gpt-7-astra\"", "42"),
                visible.replace("\"Astra\"", "false"), visible.replace("\"Astra\"", "\"\""))) {
            replies.add(new Reply(200, "{\"models\":[" + visible + "," + entry + "]}"));
            assertEquals(Kind.MODEL, assertThrows(Failure.class, () -> client.models(TOKEN)).kind());
        }
        replies.add(new Reply(200, "{\"models\":[" + visible + "],\"error\":{\"code\":\"model_not_found\"}}"));
        assertEquals(Kind.MODEL, assertThrows(Failure.class, () -> client.models(TOKEN)).kind());
    }

    @Test
    void malformedAdvertisedEffortsCannotBecomeAnUnrestrictedAstra() {
        for (String levels : List.of("\"high\"", "{\"effort\":\"high\"}", "[{}]", "[false]",
                "[{\"effort\":5}]", "[\"high\", \" \"]")) {
            replies.add(new Reply(200, """
                    {"models":[{"slug":"gpt-7-astra","display_name":"Astra","visibility":"list",
                     "supported_reasoning_levels":%s}]}""".formatted(levels)));
            assertEquals(Kind.MODEL, assertThrows(Failure.class, () -> client.models(TOKEN)).kind());
        }
    }

    @Test
    void latestCannotSilentlyFallBackToAnAliasOrWeakerModel() {
        var older = new Model("gpt-6.3-astra", "Astra", List.of("xhigh"));
        var latest = new Model("gpt-7-astra", "New", List.of("high"));
        assertEquals("xhigh_unavailable", assertThrows(Failure.class,
                () -> ResponsesClient.latestAstra(List.of(older, latest))).code());
        assertEquals(Kind.MODEL, assertThrows(Failure.class, () -> ResponsesClient.latestAstra(
                List.of(new Model("astra-latest", "Latest", List.of())))).kind());
    }

    @Test
    void onlyCompletedCallsMayReadAndReplayStatelessHistory() throws Exception {
        replies.add(new Reply(200, DELTA + completed("{\"type\":\"reasoning\",\"encrypted_content\":\"abc\"}," + CALL)));
        replies.add(new Reply(200, completed(MESSAGE)));
        var result = ask(2);
        assertEquals(List.of("预览"), preview);
        assertEquals(List.of("lemma"), reads);
        assertEquals(new ResponsesClient.Result("已完成", "resp_fake", 2, 10, 6, reads), result);
        Request initial = requests.remove();
        assertEquals("POST /v1/responses", initial.route());
        assertEquals("Bearer " + TOKEN, initial.auth());
        JsonNode request = initial.body();
        assertFalse(request.toString().contains(TOKEN));
        assertFalse(request.toString().contains("approved text"));
        assertEquals("gpt-6.10-astra", request.path("model").asText());
        assertEquals("xhigh", request.at("/reasoning/effort").asText());
        assertEquals("question", request.at("/input/0/content").asText());
        assertEquals("web_search", request.at("/tools/0/type").asText());
        assertEquals("namespace", request.at("/tools/1/type").asText());
        assertEquals("research", request.at("/tools/1/name").asText());
        assertEquals("lemma", request.at("/tools/1/tools/0/parameters/properties/id/enum/0").asText());
        JsonNode next = requests.remove().body();
        assertTrue(next.path("stream").asBoolean());
        assertFalse(next.path("store").asBoolean(true));
        assertFalse(next.has("previous_response_id"));
        assertEquals("abc", next.at("/input/1/encrypted_content").asText());
        assertEquals("function_call", next.at("/input/2/type").asText());
        assertEquals("function_call_output", next.at("/input/3/type").asText());
        assertEquals("call_1", next.at("/input/3/call_id").asText());
        assertEquals("approved text", next.at("/input/3/output").asText());
    }

    @Test
    void usageLimitAfterPartialTextAndToolProposalStopsTheTurn() {
        replies.add(new Reply(200, DELTA + "data: {\"type\":\"response.output_item.done\",\"item\":"
                + CALL.replace("\n", "") + "}\n\n" + """
                data: {"type":"response.failed","response":{"error":{"code":"subscription_sharing_usage_limit_exceeded"}}}

                """));
        Failure failure = assertThrows(Failure.class, () -> ask(4));
        assertEquals(Kind.USAGE_LIMIT, failure.kind());
        assertEquals(200, failure.status());
        assertEquals("req_test", failure.requestId());
        assertEquals("30", failure.retryAfter());
        assertEquals(List.of("预览"), preview);
        assertTrue(reads.isEmpty());
        assertEquals(1, requests.size());
    }

    @Test
    void statusAndStructuredErrorsAreDistinctAndRawMessagesStayPrivate() throws Exception {
        replies.add(new Reply(403, "{\"detail\":\"fake-oauth\"}"));
        Failure rejected = assertThrows(Failure.class, () -> client.models(TOKEN));
        assertEquals(Kind.RESTRICTED, rejected.kind());
        assertEquals("detail", rejected.shape());
        assertFalse(rejected.toString().contains(TOKEN));
        replies.add(new Reply(429, "rate limited"));
        assertEquals(Kind.RATE_LIMIT, assertThrows(Failure.class, () -> ask(1)).kind());
        replies.add(new Reply(400, """
                {"error":{"code":"subscription_sharing_unsupported_capability","param":"reasoning.effort"}}"""));
        Failure unsupported = assertThrows(Failure.class, () -> ask(1));
        assertEquals(Kind.UNSUPPORTED, unsupported.kind());
        assertEquals("reasoning.effort", unsupported.param());
        replies.add(new Reply(200, """
                data: {"type":"error","code":"subscription_sharing_usage_unavailable"}

                """));
        assertEquals(Kind.TEMPORARY, assertThrows(Failure.class, () -> ask(1)).kind());
        replies.add(new Reply(503, "{\"error\":{\"code\":\"server_error\"}}"));
        replies.add(new Reply(200, completed(MESSAGE)));
        assertEquals("已完成", ask(1).text());
        assertEquals(6, requests.size());
    }

    @Test
    void onlyExplicitCapacityAdviceCanResumeAfterTheHttpRetrySequence() throws Exception {
        for (String code : List.of("server_is_overloaded", "policy_capacity_unavailable")) {
            requests.clear();
            for (int i = 0; i < 5; i++) replies.add(new Reply(503, "{\"error\":{\"code\":\"" + code + "\"}}"));
            replies.add(new Reply(200, completed(MESSAGE)));
            assertEquals("已完成", ask(1).text());
            assertEquals(6, requests.size());
            assertEquals(1, requests.stream().distinct().count());
        }
        for (String body : List.of("{\"error\":{\"code\":\"server_error\"}}", "{\"code\":\"server_is_overloaded\"}")) {
            requests.clear();
            for (int i = 0; i < 5; i++) replies.add(new Reply(503, body));
            assertEquals(503, assertThrows(Failure.class, () -> ask(1)).status());
            assertEquals(5, requests.size());
        }
    }

    @Test
    void explicitModelAndEffortErrorsBlockOnlyTheRejectedChoice() {
        replies.add(new Reply(400, """
                {"error":{"code":"unsupported_value","param":"reasoning.effort","message":"private detail"}}"""));
        replies.add(new Reply(200, DELTA + """
                data: {"type":"response.failed","response":{"error":{"code":"invalid_value","param":"model"}}}

                """));
        for (String param : List.of("reasoning.effort", "model")) {
            Failure rejection = assertThrows(Failure.class, () -> ask(2));
            assertEquals(Kind.MODEL, rejection.kind());
            assertEquals(param, rejection.param());
            assertFalse(rejection.toString().contains("private detail"));
        }
        replies.add(new Reply(400, """
                {"error":{"code":"unsupported_value","param":"tools"}}"""));
        assertEquals(Kind.FAILED, assertThrows(Failure.class, () -> ask(1)).kind());
        assertEquals(3, requests.size());
        assertTrue(reads.isEmpty());
    }

    @Test
    void mismatchedStreamCannotFinishAPaperOrAuthorizeARead() throws Exception {
        String opened = """
                data: {"type":"response.created","response":{"id":"resp_fake","status":"in_progress"}}

                """;
        replies.add(new Reply(200, opened + DELTA + completed(MESSAGE)));
        assertEquals("已完成", ask(1).text());
        for (String finalItem : List.of(MESSAGE, CALL)) {
            replies.add(new Reply(200, opened + DELTA + completed(finalItem).replace("resp_fake", "another_paper")));
            Failure interrupted = assertThrows(Failure.class, () -> ask(2));
            assertEquals(Kind.INTERRUPTED, interrupted.kind());
            assertFalse(interrupted.toString().contains("another_paper"));
        }
        replies.add(new Reply(200, opened + DELTA.replace("\"delta\":", "\"response_id\":\"other\",\"delta\":")
                + completed(MESSAGE)));
        assertEquals(Kind.INTERRUPTED, assertThrows(Failure.class, () -> ask(2)).kind());
        assertEquals(3, preview.size());
        assertEquals(4, requests.size());
        assertTrue(reads.isEmpty());
    }

    @Test
    void contradictoryToolEvidenceCannotReadDocumentsOrAuthorizeAContinuation() {
        String unfinished = "\"incomplete_details\":{\"reason\":\"private detail\"},";
        String damagedCall = CALL.replace("\"call_id\"", unfinished + "\"call_id\"");
        String damagedItem = "data: {\"type\":\"response.output_item.done\",\"item\":"
                + damagedCall.replace("\n", "") + "}\n\n";
        String damagedComment = message("commentary", "处理中")
                .replace("\"text\"", unfinished + "\"text\"");
        for (String stream : List.of(completed(damagedCall), completed(damagedComment + "," + CALL),
                completed(CALL.replace("\"call_id\"", "\"error\":{\"message\":\"private detail\"},\"call_id\"")),
                damagedItem + completed(CALL),
                completed(CALL + "," + SEARCH.replace("\"action\"", unfinished + "\"action\"")),
                completed(CALL + ",{\"type\":\"reasoning\"," + unfinished + "\"status\":\"completed\"}"))) {
            replies.add(new Reply(200, stream));
            replies.add(new Reply(200, completed(MESSAGE)));
            Failure failure = assertThrows(Failure.class, () -> ask(2));
            assertFalse(failure.toString().contains("private detail"));
            assertTrue(reads.isEmpty());
            assertEquals(1, requests.size());
            assertFalse(requests.remove().body().toString().contains("approved text"));
            replies.clear();
        }
    }

    @Test
    void aRefusalCannotBeOverwrittenByAnAnswerOrAnApprovedRead() {
        String refusal = "{\"type\":\"refusal\",\"refusal\":\"private detail\"}";
        for (String event : List.of(
                "{\"type\":\"response.refusal.delta\",\"delta\":\"private detail\"}",
                "{\"type\":\"response.refusal.done\",\"refusal\":\"private detail\"}",
                "{\"type\":\"response.content_part.added\",\"part\":" + refusal + "}",
                "{\"type\":\"response.content_part.done\",\"part\":" + refusal + "}",
                "{\"type\":\"response.output_item.done\",\"item\":{\"type\":\"message\",\"content\":["
                        + refusal + "]}}")) {
            for (String item : List.of(MESSAGE, CALL)) {
                replies.add(new Reply(200, "data: " + event + "\n\n" + completed(item)));
                Failure failure = assertThrows(Failure.class, () -> ask(2));
                assertEquals(Kind.RESTRICTED, failure.kind());
                assertFalse(failure.toString().contains("private detail"));
                assertTrue(reads.isEmpty());
            }
        }
        assertEquals(10, requests.size());
    }

    @Test
    void aStreamedFunctionCallMustMatchTheFinalOutputBeforeReading() throws Exception {
        String call = CALL.replace("\n", "").replace("\"call_id\"", "\"id\":\"f1\",\"call_id\"");
        String proposed = "data: {\"type\":\"response.output_item.done\",\"item\":" + call + "}\n\n";
        String added = proposed.replace(".done", ".added").replace("completed", "in_progress");
        String fragment = "data: {\"type\":\"response.function_call_arguments.delta\","
                + "\"item_id\":\"f1\",\"delta\":\"{\"}\n\n";
        String tail = fragment.replace("\"{\"", "\"\\\"id\\\":\\\"lemma\\\"}\"");
        String arguments = "data: {\"type\":\"response.function_call_arguments.done\","
                + "\"item_id\":\"f1\",\"arguments\":\"{\\\"id\\\":\\\"lemma\\\"}\"}\n\n";
        for (String stream : List.of(proposed + completed(MESSAGE), fragment + completed(MESSAGE),
                fragment + completed(call), fragment + arguments + completed(call),
                added + proposed.replace("f1", "f2") + completed(call),
                arguments.replace("lemma", "other") + completed(call),
                proposed.replace("lemma", "other") + completed(call),
                proposed + completed(call.replace("call_1", "call_2")))) {
            replies.add(new Reply(200, stream));
            assertEquals(Kind.INCOMPLETE, assertThrows(Failure.class, () -> ask(2)).kind());
            assertTrue(reads.isEmpty());
        }
        replies.add(new Reply(200, added + fragment + tail + arguments + proposed + completed(call)));
        replies.add(new Reply(200, completed(MESSAGE)));
        assertEquals("已完成", ask(2).text());
        assertEquals(List.of("lemma"), reads);
        assertEquals(10, requests.size());
    }

    @Test
    void noToolAccessOutsideTheApprovedSetOrBudget() {
        for (String invalid : List.of(CALL.replace("lemma", "../secret"),
                CALL.replace("research", "shell"), CALL.replace("read_document", "write_document"),
                CALL.replace("completed", "incomplete"), CALL + "," + CALL,
                CALL + "," + CALL.replace("call_1", "call_2"))) {
            replies.add(new Reply(200, completed(invalid)));
            assertEquals(Kind.TOOL, assertThrows(Failure.class, () -> ask(2)).kind());
        }
        replies.add(new Reply(200, completed(CALL)));
        assertEquals(Kind.BUDGET, assertThrows(Failure.class, () -> ask(1)).kind());
        assertEquals(Kind.BUDGET, assertThrows(Failure.class, () -> ask(0)).kind());
        assertTrue(reads.isEmpty());
        assertEquals(7, requests.size());
    }

    @Test
    void explicitEndAndMalformedOrIncompleteStreamsCannotStartARecovery() {
        for (String partial : List.of(DELTA + "data: [DONE]\n\n", DELTA + "data: bad JSON\n\n")) {
            replies.add(new Reply(200, partial));
            assertEquals(Kind.INTERRUPTED, assertThrows(Failure.class, () -> ask(2)).kind());
        }
        replies.add(new Reply(200, DELTA + "data: {\"type\":\"response.incomplete\"}\n\n"));
        assertEquals(Kind.INCOMPLETE, assertThrows(Failure.class, () -> ask(2)).kind());
        assertEquals(3, requests.size());
        assertTrue(reads.isEmpty());
    }

    @Test
    void aLostToolProposalCannotReadAndRecoveryAfterAReadDoesNotExecuteItAgain() throws Exception {
        String proposed = "data: {\"type\":\"response.output_item.done\",\"item\":"
                + CALL.replace("\n", "").replace("call_1", "call_abandoned") + "}\n\n";
        replies.add(new Reply(200, DELTA + proposed));
        replies.add(new Reply(200, completed(CALL)));
        replies.add(new Reply(200, DELTA.replace("预览", "读后草稿")));
        replies.add(new Reply(200, completed(MESSAGE)));
        var result = ask(2);
        assertEquals("已完成", result.text());
        assertEquals(List.of("lemma"), reads);
        assertEquals(4, requests.size());
        var initial = requests.remove().body().required("input");
        var retry = requests.remove().body().required("input");
        assertEquals(initial.get(0), retry.get(0));
        assertEquals(3, retry.size());
        assertEquals("预览", retry.at("/1/content").textValue());
        assertFalse(retry.toString().contains("call_abandoned"));
        assertFalse(retry.toString().contains("approved text"));
        var continuation = requests.remove().body().required("input");
        assertEquals(3, continuation.size());
        assertEquals("call_1", continuation.at("/1/call_id").textValue());
        assertEquals("function_call_output", continuation.at("/2/type").textValue());
        assertEquals("approved text", continuation.at("/2/output").textValue());
        var resumed = requests.remove().body().required("input");
        for (int i = 0; i < continuation.size(); i++) assertEquals(continuation.get(i), resumed.get(i));
        assertEquals(5, resumed.size());
        assertEquals("读后草稿", resumed.at("/3/content").textValue());
        assertFalse(resumed.toString().contains("call_abandoned"));
    }

    @Test
    void aBomCannotHideAdmissionWhenTheStreamEndsBeforeCompletion() throws Exception {
        replies.add(new Reply(200, "\uFEFFdata: {\"type\":\"response.created\",\"response\":{\"id\":\"r1\"}}\n\n"));
        replies.add(new Reply(200, "\uFEFF" + completed(MESSAGE)));
        var progress = new ArrayList<Progress>();
        var result = client.respondRound(TOKEN, "chosen", "high", "rules", "question", false,
                preview::add, progress::add);
        assertEquals("已完成", result.text());
        assertEquals(List.of(Progress.SENDING, Progress.ACCEPTED, Progress.SENDING, Progress.ACCEPTED), progress);
        assertEquals(2, requests.size());
        assertEquals(requests.remove().body(), requests.remove().body());
    }

    @Test
    void aBomCannotHideAPlanStopAndAuthorizeARead() {
        replies.add(new Reply(200, "\uFEFFdata: {\"type\":\"error\",\"code\":\"subscription_sharing_usage_limit_exceeded\"}\n\n"
                + completed(CALL)));
        Failure failure = assertThrows(Failure.class, () -> ask(2));
        assertEquals(Kind.USAGE_LIMIT, failure.kind());
        assertEquals("30", failure.retryAfter());
        assertTrue(reads.isEmpty());
        assertEquals(1, requests.size());
    }

    @Test
    void aMissingFrameBoundaryCannotEraseFailureOrAuthorizeARead() {
        for (String stream : List.of("event: response.failed\ndata: [DONE]\n\n" + completed(CALL),
                "event: response.failed\nevent: response.completed\n" + completed(CALL),
                "event: response.failed\n" + completed(CALL))) {
            replies.add(new Reply(200, stream));
            Failure failure = assertThrows(Failure.class, () -> ask(2));
            assertEquals(Kind.INTERRUPTED, failure.kind());
            assertTrue(reads.isEmpty());
            assertEquals(1, requests.size());
            requests.clear();
        }
    }

    @Test
    void completedToolTurnDoesNotConsumeTheHttpTailOrExecuteAnExtraCall() throws Exception {
        for (String tail : List.of("event: response.failed\ndata: [DONE]\n\n", "data",
                completed(CALL.replace("call_1", "call_tail")))) {
            replies.add(new Reply(200, completed(CALL) + tail));
            replies.add(new Reply(200, completed(MESSAGE)));
            assertEquals("已完成", ask(2).text());
            assertEquals(List.of("lemma"), reads);
            assertEquals(2, requests.size());
            requests.remove();
            var continued = requests.remove().body().required("input");
            assertEquals("call_1", continued.at("/2/call_id").textValue());
            assertFalse(continued.toString().contains("call_tail"));
            reads.clear();
        }
    }

    @Test
    void noToolsMeansNoWebOrLocalAccess() throws Exception {
        replies.add(new Reply(200, completed(MESSAGE)));
        client.respond(TOKEN, "chosen", "low", "", "question", false, Map.of(), 1, preview::add);
        assertFalse(requests.remove().body().has("tools"));
    }

    @Test
    void mandatoryWebSearchIsTheOnlyToolAndUsesOneRequest() throws Exception {
        replies.add(new Reply(200, DELTA + completed(SEARCH + "," + MESSAGE)));
        var result = client.respondWithSearch(TOKEN, "chosen", "high", "rules", "question", preview::add);
        assertEquals("已完成", result.text());
        assertEquals(1, result.requests());
        assertEquals(1, requests.size());
        JsonNode body = requests.remove().body();
        assertEquals("required", body.path("tool_choice").asText());
        assertEquals(1, body.path("tools").size());
        assertEquals("web_search", body.at("/tools/0/type").asText());
    }

    @Test
    void journalPoolReachesTheStepTwoRequestInOrder() throws Exception {
        Path rules = Path.of("math_research_public");
        String file = "docs/research/JOURNAL_POOL.md";
        var expected = Files.readAllLines(rules.resolve(file), StandardCharsets.UTF_8).stream()
                .filter(line -> line.startsWith("|")).toList();
        assertTrue(expected.stream().skip(2).anyMatch(row -> row.codePoints().anyMatch(c -> c > 127)));

        var paper = new ResearchInstructions.Paper("p", "v1", "Trees", "Is a path unique?",
                "核查选刊政策", "A tree has a unique path between any two vertices.");
        var message = new ResearchInstructions(new RuleLoader(rules))
                .prepare(ResearchRun.start(paper.id(), 2), paper).coordinator();
        replies.add(new Reply(200, completed(search("https://example.org/guidelines") + "," + MESSAGE)));
        client.respondRound(TOKEN, "chosen", "high", message.instructions(), message.input(), true,
                preview::add, ignored -> {});

        assertEquals(1, requests.size());
        var request = requests.remove();
        assertEquals("POST /v1/responses", request.route());
        assertEquals("required", request.body().path("tool_choice").asText());
        String marker = "--- " + file + " ---";
        String instructions = request.body().path("instructions").asText();
        assertEquals(1, instructions.lines().filter(marker::equals).count());
        var actual = instructions.lines().dropWhile(line -> !marker.equals(line)).skip(1)
                .takeWhile(line -> !line.startsWith("--- ")).filter(line -> line.startsWith("|")).toList();
        assertEquals(expected.size(), actual.size());
        for (int i = 0; i < expected.size(); i++) {
            assertEquals(expected.get(i), actual.get(i), "JOURNAL_POOL.md 表格第 " + (i + 1) + " 行");
        }
    }

    @Test
    void mandatorySearchRequiresFinalEvidenceAndRejectsPartialFailure() {
        String proposal = "data: {\"type\":\"response.output_item.done\",\"item\":" + SEARCH + "}\n\n";
        for (String output : List.of(MESSAGE, "{\"type\":\"web_search_call\"}," + MESSAGE,
                SEARCH.replace("completed", "in_progress") + "," + MESSAGE,
                SEARCH + "," + SEARCH.replace("completed", "failed") + "," + MESSAGE)) {
            replies.add(new Reply(200, proposal + completed(output)));
            Failure failure = assertThrows(Failure.class, () -> client.respondWithSearch(
                    TOKEN, "chosen", "high", "rules", "question", preview::add));
            assertEquals(Kind.INCOMPLETE, failure.kind());
            assertEquals("web_search_unverified", failure.code());
        }
        assertEquals(4, requests.size());
    }

    private static String message(String phase, String text) {
        return MESSAGE.replace("\"role\"", "\"phase\":\"" + phase + "\",\"role\"").replace("已完成", text);
    }

    private static String search(String... urls) {
        var sources = ResponseTransport.JSON.createArrayNode();
        for (String url : urls) sources.addObject().put("type", "url").put("url", url);
        return SEARCH.replace("\"query\"", "\"sources\":" + sources + ",\"query\"");
    }

    private static String cited(String phase, String url) {
        return message(phase, "答复中的 https://model.example.test/guess").replace("\"text\":",
                "\"annotations\":[{\"type\":\"url_citation\",\"url\":\"" + url + "\"}],\"text\":");
    }

    private ResponsesClient.Result round() throws IOException, InterruptedException {
        return client.respondRound(TOKEN, "chosen", "high", "rules", "question", true, preview::add, ignored -> { });
    }

    @Test
    void publicProgressKeepsMathematicsAndRejectsSensitiveValuesAfterCleaning() {
        assertEquals(" 核对\tχ(G) ≤ 3？", ResponsesClient.publicProgress(" \u202e核对\tχ(G) ≤ 3？\u0000").orElseThrow());
        assertEquals("比值  α/β", ResponsesClient.publicProgress("比值 \u200B α/β").orElseThrow());
        String original = "  Erdős\r\n12% bound\n\nA @ B  ⇔  χ(G) ≤ 3？ α/β, α /β, ½𝔽  ";
        assertEquals(original, ResponsesClient.publicProgress(original).orElseThrow());
        assertTrue(ResponsesClient.publicProgress(null).isEmpty());
        for (String value : List.of("\u202e", "a＠example.test", "api_\u200Bkey=fixture", "sk-test_fixture",
                "Bearer fixture", "C:\\Users\\fixture", "/home/test", "~/notes", "\\\\machine\\archive",
                "file:///tmp/abc", "http://127.0.0.1/path", "https://example.test/?token=unpublished",
                "账号：甲", "密钥=合成样例")) {
            assertTrue(ResponsesClient.publicProgress(value).isEmpty());
        }
    }

    @Test
    void publicProgressRetainsEverySafeFragmentAndDoesNotExposePrivateSpansOnRedisplay() {
        String publicPart = "½𝔽  χ(G)\r\n核对 https://example.test/Graph，继续。";
        assertEquals(publicPart, ResponsesClient.publicProgress(
                "½𝔽  χ(G)\r\n核对 HTTPS://EXAMPLE.test:443/Graph?q=hidden#section，继续。").orElseThrow());
        assertEquals("ㄱㅏ https://example.test/？继续。", ResponsesClient.publicProgress(
                "ㄱㅏ https://example.test/?q=hidden？继续。").orElseThrow());
        String cleaned = publicPart + "\n（内容已隐藏）  next";
        for (String value : List.of("mail＠example.test", "sk-test_fixture", "api_\u200Bkey=fixture",
                "Authorization: Bearer fixture", "密钥＝合成样例", "C:\\Users\\fixture", "/home/test",
                "api_key=<fixture>", "%USERNAME%", "username fixture", "localhost",
                "用户＠本地.示例", "api_key=“two words”", "C:\\Users\\Test Name\\file", "data:text/plain;base64,QUJDRA==",
                "\"C:\\Users\\Test Name\\file\"", "~/private", "https://example.test/path?access_token=fixture",
                "http://127.0.0.1/test", "http://[::1]/test", "https://user:password@example.test/path")) {
            String actual = ResponsesClient.publicProgress(publicPart + "\n" + value + "  next").orElseThrow();
            assertEquals(cleaned, actual);
            assertEquals(actual, ResponsesClient.publicProgress(actual).orElseThrow());
        }
    }

    @Test
    void publicPageCanonicalizesUnicodeWithoutChangingPathCaseOrEscapedSeparators() {
        String page = "https://example.test/%E8%AE%BA%E6%96%87/A%2Fb";
        assertEquals(page, ResponsesClient.publicPage("HTTPS://Example.Test.:443/论文/A%2fb?q=代数#页码").orElseThrow());
        assertEquals(page, ResponsesClient.publicPage("https://example.test/%e8%ae%ba%e6%96%87/A%2Fb").orElseThrow());
        assertEquals("http://example.test:8080/Title",
                ResponsesClient.publicPage("http://Example.Test:8080/Title?query=terms").orElseThrow());
        assertTrue(ResponsesClient.publicPage(null).isEmpty());
        for (String suffix : List.of("?q=math&X-Amz-Signature=PRIVATE", "?%61ccess_token=PRIVATE",
                "?API_KEY=PRIVATE", "?X-Goog-Credential=PRIVATE", "#sig=PRIVATE", "#令牌=PRIVATE",
                "/%E4%BB%A4%E7%89%8C/PRIVATE", "/%EF%BC%A0name", "/%FF")) {
            assertTrue(ResponsesClient.publicPage("https://example.test/article" + suffix).isEmpty());
        }
    }

    @Test
    void literaturePagesKeepOnlyPublicIdentifiersAndRecognizableLocations() {
        String base = "https://example.test/lookup";
        for (String suffix : List.of("?id=42#page=5", "?doi=10.1234%2FGraph.17#theorem-2.1", "#section-3",
                "?arxiv=2401.12345v3#S4.SS2.Thm1", "?q=doi%3A10.1234%2FGraph", "?pmid=1234567#abstract",
                "?volume=9&issue=2&page=15#page=3&zoom=125", "?articleId=9&format=pdf#lemma-3")) {
            assertEquals(base + suffix, ResponsesClient.publicPage(base + suffix).orElseThrow(), suffix);
            assertEquals(base + suffix, ResponsesClient.exactPublicPage(base + suffix).orElseThrow(), suffix);
        }
        String mixed = base + "?page=18&q=private+draft&utm_source=fixture#fig-2";
        assertEquals(base + "?page=18#fig-2", ResponsesClient.publicPage(mixed).orElseThrow());
        assertTrue(ResponsesClient.exactPublicPage(mixed).isEmpty());
        for (String suffix : List.of("?q=unpublished+manuscript", "?q=doi%3A10.1234%2Fprivate-note",
                "?id=15%26name%3Dhidden", "?id%3D42", "?doi=10.1234%2F%2574oken", "#page=9%0Aprivate", "#:~:text=private")) {
            assertEquals(base, ResponsesClient.publicPage(base + suffix).orElseThrow(), suffix);
            assertTrue(ResponsesClient.exactPublicPage(base + suffix).isEmpty());
        }
        for (String suffix : List.of("?id=1&signature=hidden", "?id=1&%61ccess_token=hidden",
                "?article=42#session=hidden", "?id=2&manuscriptId=42", "/login?id=23", "/drafts?id=23",
                "/private/3", "/draft/4", "/submission?id=47"))
            assertTrue(ResponsesClient.publicPage(base + suffix).isEmpty(), suffix);
    }

    @Test void distinctPublicPaperIdsAndPhysicalPagesSurviveStreamedCitations() throws Exception {
        String base = "https://journal.test/article?id=";
        String output = search(base + "3#page=1", base + "4", base + "3&login=hidden",
                base + "3&utm_source=hidden#page=1") + "," + cited("final_answer", base + "3#page=2");
        replies.add(new Reply(200, completed(output)));
        assertEquals(List.of(base + "3#page=1", base + "4", base + "3#page=2"), round().searchSources());
    }

    @Test
    void longPathsKeepTheirFullEscapesAndLateSecretsNeverBecomePublicPages() {
        String base = "https://example.test/";
        String unicode = "文".repeat(250);
        assertEquals(base + "%E6%96%87".repeat(250), ResponsesClient.publicPage(base + unicode).orElseThrow());
        String path = base + "eyJ".repeat(32_768) + "/end";
        assertEquals(path, ResponsesClient.publicPage(path + "?q=" + "a".repeat(65536)).orElseThrow());
        for (String tail : List.of("/%74oken/value", "/%FF", "/%E4%BB%A4%E7%89%8C/value", "/%2540",
                "/prefixeyJab.cd.ef", "/%EF%BC%A0name", "/sk-abcdef", "?q=" + "x".repeat(65536) + "&sig=secret",
                "?" + "x".repeat(65536) + "%74oken=secret", "#x-goog-signature=secret")) {
            assertTrue(ResponsesClient.publicPage(path + tail).isEmpty());
        }
        assertTrue(ResponsesClient.publicPage(path.replace("example.test", "127.0.0.1")).isEmpty());
        assertTrue(ResponsesClient.publicPage(path.replace("example.test", "example.local")).isEmpty());
    }

    @Test
    void streamedSearchAndFinalCitationsKeepDistinctLongTailsAndDiscardSignedLinks() throws Exception {
        String prefix = "https://example.test/" + "segment/".repeat(9_000);
        String output = search(prefix + "first?query=ordinary", prefix + "bad?access_token=private",
                prefix + "first#duplicate") + "," + cited("final_answer", prefix + "%e6%96%87%2ftail");
        replies.add(new Reply(200, completed(output)));
        assertEquals(List.of(prefix + "first", prefix + "%E6%96%87%2Ftail"), round().searchSources());
    }

    @Test
    void onlyCompletedSearchAndFinalCitationsContributeInMetadataOrder() throws Exception {
        String proposed = "data: {\"type\":\"response.output_item.done\",\"item\":"
                + search("https://proposed.example.test/preview") + "}\n\n";
        String output = String.join(",",
                cited("commentary", "https://example.test/comment"),
                search("HTTPS://Math.Example.Test/paper?a=1#part", "http://example.test/a%20b?q=PRIVATE",
                        "https://math.example.test/paper#duplicate"),
                search("https://example.test/ignored").replace("\"search\"", "\"open_page\""),
                cited("partial_answer", "https://example.test/partial"),
                cited("final_answer", "https://example.test/other?q=PRIVATE#quote"),
                cited("final_answer", "http://example.test/a%20b"),
                search("https://example.test/last"));
        replies.add(new Reply(200, proposed + completed(output)));
        var result = round();
        assertEquals(List.of("https://math.example.test/paper", "http://example.test/a%20b",
                "https://example.test/other", "https://example.test/last"), result.searchSources());
        assertThrows(UnsupportedOperationException.class, () -> result.searchSources().clear());
        assertFalse(result.toString().contains("example.test"));
        assertFalse(result.toString().contains(result.responseId()));
        assertFalse(result.toString().contains(result.text()));
        assertEquals(1, requests.size());
    }

    @Test
    void unsafePagesIncompleteMetadataAndNonFinalCitationsCannotProveASource() throws Exception {
        String bad = search("file:///private", "http://localhost/a", "http://x.localHOST./a",
                "https://x.local", "http://127.0.0.1/a", "http://[::1]/a", "https://intranet.lan/",
                "https://x.internal/", "https://user:PRIVATE@example.test/", "https://example.test:65536/",
                "https://example.test:0/", "https://example.test/bad%2", "https://example.test/%74oken/PRIVATE",
                "https://example.test/%2540private", "https://example.test/bearer%20PRIVATE",
                "https://example.test/user%40example.test", "https://example.test/sk-SECRET123456",
                "https://example.test/sessionid=PRIVATE", "https://example.test/%0aprivate",
                "https://example.test/temporary?X-Amz-Signature=PRIVATE");
        String good = search("https://example.test/article");
        String answer = cited("final_answer", "https://example.test/other");
        String output = String.join(",", bad, good.replace("\"url\",", "\"url_citation\","),
                good.replace("\"url\",", "\"url\",\"status\":\"in_progress\","),
                good.replace("\"type\":\"search\"", "\"type\":\"search\",\"error\":{}"),
                cited("commentary", "https://example.test/comment"),
                answer.replace("\"url_citation\",", "\"url_citation\",\"incomplete_details\":{},"),
                answer.replace("\"url_citation\"", "\"url\""));
        replies.add(new Reply(200, completed(output)));
        assertEquals("web_search_no_source", assertThrows(Failure.class, this::round).code());
        replies.add(new Reply(200, completed(good + "," + SEARCH.replace("completed", "failed") + "," + answer)));
        assertEquals("web_search_unverified", assertThrows(Failure.class, this::round).code());
        replies.add(new Reply(200, completed(SEARCH + "," + answer)));
        assertEquals(List.of("https://example.test/other"), round().searchSources());
        replies.add(new Reply(200, completed(search("https://example.test/lookup?q=trees") + "," + MESSAGE)));
        assertEquals(List.of("https://example.test/lookup"), round().searchSources());
        assertEquals(4, requests.size());
    }

    @Test
    void manyDistinctPagesAndLateCitationsRetainTheirOrderWithoutTruncatingAnAddress() throws Exception {
        String base = "https://math.example.test/";
        String prefix = base + "a".repeat(2048 - base.length());
        var pages = new ArrayList<>(List.of(prefix + "b", prefix, prefix + "?query=duplicate"));
        for (int i = 0; i < 140; i++) pages.add(base + i);
        pages.add("https://localhost/private");
        replies.add(new Reply(200, completed(search(pages.toArray(String[]::new)) + ","
                + cited("final_answer", base + "citation"))));
        var sources = round().searchSources();
        assertEquals(143, sources.size());
        assertEquals(prefix + "b", sources.getFirst());
        assertEquals(prefix, sources.get(1));
        assertEquals(base + "139", sources.get(141));
        assertEquals(base + "citation", sources.getLast());
    }

    @Test void drawAndChatKeepAllCompletedPublicPageOpens() throws Exception {
        var output = new ArrayList<String>();
        var pages = new ArrayList<String>();
        for (int i = 0; i < 150; i++) {
            String page = "https://example.test/open/" + i;
            pages.add(page);
            output.add("""
                    {"type":"web_search_call","status":"completed","action":{"type":"%s","url":"%s"}}
                    """.formatted(i % 2 == 0 ? "open_page" : "find_in_page", page));
        }
        output.add(output.getLast());
        output.add(output.getFirst().replace("example.test", "localhost"));
        output.add(MESSAGE);
        var reply = new Reply(200, completed(String.join(",", output)));
        replies.add(reply);
        replies.add(reply);
        var drawn = client.respondDraw(TOKEN, "chosen", "high", "", "draw", preview::add, null);
        assertEquals(pages, drawn.opened());
        assertTrue(drawn.references().isEmpty());
        var chat = client.respondChat(TOKEN, "chosen", "high", "", List.of(), "chat", preview::add, null);
        assertEquals(pages, chat.searchSources());
    }

    @Test
    void otherSearchModesNeverRetainPages() throws Exception {
        String answer = cited("final_answer", "https://example.test/other");
        String output = search("https://example.test/paper") + "," + answer;
        replies.add(new Reply(200, completed(output)));
        assertTrue(ask(1).searchSources().isEmpty());
        replies.add(new Reply(200, completed(output)));
        assertTrue(client.respondWithSearch(TOKEN, "chosen", "high", "", "question", preview::add)
                .searchSources().isEmpty());
        replies.add(new Reply(200, completed(answer)));
        assertTrue(client.respondRound(TOKEN, "chosen", "high", "", "question", false, preview::add, ignored -> { })
                .searchSources().isEmpty());
    }

    @Test
    void finalAnswerExcludesSearchCommentaryAndPartialAnswers() throws Exception {
        replies.add(new Reply(200, DELTA + completed(String.join(",",
                message("commentary", "正在查资料"), SEARCH, message("partial_answer", "草稿"),
                message("final_answer", "{}")))));
        var result = client.respondWithSearch(TOKEN, "chosen", "high", "rules", "question", preview::add);
        assertEquals("{}", result.text());
        assertEquals(List.of("预览"), preview);
    }

    @Test
    void commentaryAloneCannotProduceAFinalAnswerButIsReplayedDuringToolUse() throws Exception {
        String commentary = message("commentary", "处理中");
        replies.add(new Reply(200, completed(commentary)));
        assertEquals("no_answer", assertThrows(Failure.class, () -> ask(1)).code());
        requests.remove();
        replies.add(new Reply(200, completed(commentary + "," + CALL)));
        replies.add(new Reply(200, completed(MESSAGE)));
        assertEquals("已完成", ask(2).text());
        requests.remove();
        assertEquals("commentary", requests.remove().body().at("/input/1/phase").textValue());
    }

    @Test
    void invalidCredentialsAndMissingCallbacksFailBeforeSending() {
        assertEquals(Kind.AUTHORIZATION, assertThrows(Failure.class, () -> client.models("token\r\n")).kind());
        assertThrows(NullPointerException.class,
                () -> client.respond(TOKEN, "chosen", "low", "", "question", false, Map.of(), 1, null));
        assertTrue(requests.isEmpty());
    }

    @Test
    void cancellingAfterPreviewPreventsToolExecutionAndContinuation() {
        replies.add(new Reply(200, DELTA + completed(CALL)));
        assertThrows(InterruptedException.class, () -> client.respond(TOKEN, "chosen", "low", "", "question",
                false, Map.of("lemma", "approved text"), 2, part -> Thread.currentThread().interrupt(), reads::add));
        assertTrue(reads.isEmpty());
        assertEquals(1, requests.size());
    }

    @Test void aLocalWireBudgetFailureDoesNotRestartGeneration() {
        client.close();
        client = new ResponsesClient(URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/v1/"),
                null, new ResponseBounds.Capacity(4096, 4096, 4096, 128));
        replies.add(new Reply(200, ": keep-alive\n\n".repeat(30) + completed(MESSAGE)));
        var failure = assertThrows(Failure.class, () -> ask(1));
        assertEquals(Kind.INCOMPLETE, failure.kind());
        assertEquals("output_too_long", failure.code());
        assertEquals("local", failure.shape());
        assertEquals(1, requests.size());
    }

    @Test void productionBuffersUseResearchHeapAllowanceForOrdinaryMessages() throws Exception {
        var limits = ResponseBounds.Capacity.HEAP;
        int allowance = com.xenoamess.cyan_potion.laevateinn.provider.ResearchTools.REPLY_BUFFER;
        assertEquals(allowance, limits.requestBytes());
        assertEquals(allowance, limits.textChars());
        assertEquals(allowance, limits.eventChars());
        assertEquals(Runtime.getRuntime().maxMemory() / 4, limits.responseBytes());
        client.close();
        client = new ResponsesClient(URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/v1/"));
        String large = "x".repeat(Math.min(SmallBuffer.TEXT_CHARS + 1, allowance / 2));
        replies.add(new Reply(200, completed(MESSAGE.replace("已完成", large))));
        assertTrue(large.equals(ask(1).text()));
        assertEquals(1, requests.size());
    }

    @Test
    void requestByteBudgetCountsEscapingAndStopsBeforeSending() {
        String question = "private-body" + "\n".repeat(SmallBuffer.REQUEST_BYTES / 2);
        Failure failure = assertThrows(Failure.class, () -> client.respond(
                TOKEN, "chosen", "low", "rules", question, false, Map.of(), 1, preview::add));
        assertEquals(Kind.INCOMPLETE, failure.kind());
        assertEquals("input_too_long", failure.code());
        assertFalse(failure.toString().contains("private-body"));
        assertTrue(requests.isEmpty());
    }

    @Test
    void continuationsIncludeDocumentBytesWithoutSendingTruncatedInput() {
        replies.add(new Reply(200, completed(CALL)));
        var failure = assertThrows(Failure.class, () -> client.respond(TOKEN, "chosen", "low", "rules", "question",
                false, Map.of("lemma", "草".repeat(SmallBuffer.REQUEST_BYTES / 3)), 2, preview::add, reads::add));
        assertEquals("input_too_long", failure.code());
        assertEquals(1, requests.size());
        assertEquals(List.of("lemma"), reads);
    }

    @Test
    void longManuscriptsAreIntactAtTheBoundaryAndOverlongPartsAreRejected() throws Exception {
        String longDraft = "A".repeat(SmallBuffer.TEXT_CHARS);
        replies.add(new Reply(200, completed(MESSAGE.replace("已完成", longDraft))));
        assertEquals(longDraft, ask(1).text());
        replies.add(new Reply(200, completed(MESSAGE.replace("已完成", longDraft) + "," + MESSAGE)));
        Failure failure = assertThrows(Failure.class, () -> ask(1));
        assertEquals(Kind.INCOMPLETE, failure.kind());
        assertEquals("output_too_long", failure.code());
        assertEquals(2, requests.size());
    }

    @Test
    void previewBudgetSurvivesToolContinuationsAndResetsForANewTurn() throws Exception {
        replies.add(new Reply(200, DELTA.replace("预览", "p".repeat(SmallBuffer.TEXT_CHARS)) + completed(CALL)));
        replies.add(new Reply(200, DELTA + completed(MESSAGE)));
        assertEquals("output_too_long", assertThrows(Failure.class, () -> ask(2)).code());
        assertEquals(1, preview.size());
        replies.add(new Reply(200, DELTA + completed(MESSAGE)));
        assertEquals("已完成", ask(1).text());
        assertEquals("预览", preview.getLast());
    }

    @Test
    void splitEventsAndUnterminatedLinesAreBoundedEvenWithoutACompletion() {
        String piece = " ".repeat(SmallBuffer.EVENT_CHARS / 2);
        for (String event : List.of("data:" + piece + "\ndata:" + piece + "\n\n", ":" + piece + piece)) {
            replies.add(new Reply(200, event));
            assertEquals("output_too_long", assertThrows(Failure.class, () -> ask(1)).code());
        }
        assertTrue(preview.isEmpty());
    }

    @Test
    void distinguishesContextAndGenerationLimitsFromSubscriptionExhaustion() {
        replies.add(new Reply(413, "too big"));
        replies.add(new Reply(400, "{\"error\":{\"code\":\"context_length_exceeded\"}}"));
        replies.add(new Reply(200, DELTA + """
                data: {"type":"response.incomplete","response":{"incomplete_details":{"reason":"max_output_tokens"}}}

                """));
        replies.add(new Reply(200, completed(MESSAGE).replace("\"output\":[",
                "\"incomplete_details\":{\"reason\":\"max_output_tokens\"},\"output\":[")));
        for (String expected : List.of("input_too_long", "context_length_exceeded", "max_output_tokens", "max_output_tokens")) {
            Failure failure = assertThrows(Failure.class, () -> ask(1));
            assertEquals(Kind.INCOMPLETE, failure.kind());
            assertEquals(expected, failure.code());
        }
    }

    @Test
    void aValidFirstParagraphCannotHideAnIncompleteSecondPart() {
        for (String invalid : List.of("{\"type\":\"output_text\"}", "{\"type\":\"output_text\",\"text\":null}",
                "{\"type\":\"output_text\",\"text\":\"end\",\"status\":\"incomplete\"}")) {
            replies.add(new Reply(200, completed(MESSAGE.replace("]}", "," + invalid + "]}"))));
            assertEquals("invalid_text_part", assertThrows(Failure.class, () -> ask(1)).code());
        }
    }

    @Test
    void malformedOrRefusedFinalOutputDoesNotBecomeAnAnswer() {
        replies.add(new Reply(200, completed(MESSAGE.replace("assistant", "system"))));
        assertEquals(Kind.INCOMPLETE, assertThrows(Failure.class, () -> ask(2)).kind());
        replies.add(new Reply(200, completed(MESSAGE.replace("output_text", "refusal"))));
        assertEquals(Kind.RESTRICTED, assertThrows(Failure.class, () -> ask(2)).kind());
        replies.add(new Reply(200, completed(MESSAGE).replace("response.completed", "response.output_item.done")));
        replies.add(new Reply(200, "data: [DONE]\n\n"));
        var interrupted = assertThrows(Failure.class, () -> ask(2));
        assertEquals(Kind.INTERRUPTED, interrupted.kind());
        assertEquals("missing_completion", interrupted.code());
        assertEquals(4, requests.size());
        assertTrue(reads.isEmpty());
    }
}
