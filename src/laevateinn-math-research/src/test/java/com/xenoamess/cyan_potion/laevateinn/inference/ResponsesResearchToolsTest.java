package com.xenoamess.cyan_potion.laevateinn.inference;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Failure;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Kind;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Progress;
import com.xenoamess.cyan_potion.laevateinn.provider.ChatDocument;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchProvider.WebSearch;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchTools;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;

import static com.xenoamess.cyan_potion.laevateinn.inference.ResponseTransport.JSON;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(15)
class ResponsesResearchToolsTest {
    private static final String REASON = """
            {"type":"reasoning","id":"rs_1","summary":[],"encrypted_content":"opaque-fixture"}""";
    private static final String CALL = """
            {"type":"function_call","namespace":"research_tools","name":"lean_compile","id":"fc_1","call_id":"call_1","status":"completed","arguments":"{\\"proof\\":\\"rfl\\"}"}""";
    private static final String ANSWER = """
            {"type":"message","status":"completed","role":"assistant","content":[{"type":"output_text","text":"done"}]}""";
    private static final String SEARCH = """
            {"type":"web_search_call","status":"completed","action":{"type":"search","sources":[{"type":"url","url":"https://Example.test/article?q=private"},{"type":"url","url":"http://127.0.0.1/private"}]}}""";

    private record Request(UUID id, JsonNode body) {
        @Override public String toString() { return "Research tools request"; }
    }

    private final Queue<Request> requests = new ConcurrentLinkedQueue<>();
    private final Queue<String> replies = new ConcurrentLinkedQueue<>();
    private final List<String> actions = new ArrayList<>();
    private final List<String> previews = new ArrayList<>();
    private final List<ResponseActivity.Phase> phases = new ArrayList<>();
    private final List<ResponseActivity.Receipt> receipts = new ArrayList<>();
    private final UUID firstId = UUID.randomUUID();
    private UUID nextId = UUID.randomUUID();
    private boolean denyTool;

    private final ResponseActivity activity = new ResponseActivity() {
        @Override public UUID clientRequestId() { return firstId; }
        @Override public void receipt(Receipt receipt) { receipts.add(receipt); }
        @Override public void activity(Phase phase) { phases.add(phase); }
        @Override public void accept(String text) { previews.add(text); }
    };
    private final ResponsesClient.RoundProgress progress = new ResponsesClient.RoundProgress() {
        @Override public void accept(Progress event) { actions.add(event.name()); }
        @Override public void usage(long input, long output) { actions.add("usage " + input + "/" + output); }
        @Override public void beforeTool() throws IOException {
            actions.add("settle");
            if (denyTool) throw new IOException("permission revoked");
        }
        @Override public UUID beginRequest() {
            actions.add("reserve");
            UUID reserved = nextId;
            nextId = UUID.randomUUID();
            return reserved;
        }
    };

    private HttpServer server;
    private ResponsesClient client;
    private ResearchTools tools;

    @BeforeEach void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/responses", exchange -> {
            try (exchange) {
                requests.add(new Request(UUID.fromString(exchange.getRequestHeaders().getFirst("X-Client-Request-Id")),
                        JSON.readTree(exchange.getRequestBody())));
                String events = replies.poll();
                if (events == null) {
                    exchange.sendResponseHeaders(400, -1);
                    return;
                }
                exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
                byte[] body = events.getBytes(UTF_8);
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.start();
        URI base = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/v1/");
        client = new ResponsesClient(base, HttpClient.Builder.NO_PROXY);
        tools = grant((name, args) -> {
            actions.add(name);
            assertEquals(JSON.readTree("{\"proof\":\"rfl\"}"), args);
            return "compile-fixture";
        });
    }

    @AfterEach void stop() {
        client.close();
        server.stop(0);
    }

    private static ResearchTools grant(ResearchTools.Handler handler) throws IOException {
        var schema = JSON.readTree("""
                {"type":"object","additionalProperties":false,"required":["proof"],"properties":{"proof":{"type":"string"}}}
                """);
        return new ResearchTools(List.of(new ResearchTools.Definition("lean_compile", "Compile a proof", schema)), handler);
    }

    private static String completed(String id, String... items) {
        return "data: {\"type\":\"response.completed\",\"response\":{\"id\":\"" + id
                + "\",\"status\":\"completed\",\"output\":[" + String.join(",", items)
                + "],\"usage\":{\"input_tokens\":7,\"output_tokens\":3,\"total_tokens\":10}}}\n\n";
    }

    private static String done(int index, String item) {
        return "data: {\"type\":\"response.output_item.done\",\"output_index\":" + index + ",\"item\":" + item + "}\n\n";
    }

    @Test void aCompletedEmptyEnvelopeCanFinishASearchedToolRound() throws Exception {
        String reason = REASON.replace("\"summary\":[]", "\"summary\":[{\"text\":\"private fixture\"}]");
        String search = SEARCH.replace("\"action\"", "\"id\":\"ws1\",\"action\"");
        String delta = "data: {\"type\":\"response.function_call_arguments.delta\",\"item_id\":\"fc_1\","
                + "\"delta\":\"{\\\"proof\\\":\\\"rfl\\\"}\"}\n\n";
        replies.add(done(0, reason) + done(1, search) + delta + done(2, CALL) + completed("resp_first"));
        replies.add(completed("resp_second", ANSWER));
        assertEquals("done", askWithSearch().text());
        assertEquals(2, requests.size());
        requests.remove();
        var next = requests.remove().body().path("input");
        assertEquals(JSON.readTree(REASON), next.get(1));
        assertEquals(JSON.readTree(search), next.get(2));
        assertEquals(JSON.readTree(CALL), next.get(3));
        assertEquals("call_1", next.get(4).path("call_id").textValue());
        assertEquals("compile-fixture", next.get(4).path("output").textValue());
        assertEquals(1, actions.stream().filter("lean_compile"::equals).count());
        assertFalse(next.toString().contains("private fixture"));
    }

    @Test void aLocalToolAloneMayBeDeliveredByFinishedItems() throws Exception {
        replies.add(done(0, CALL) + completed("resp_first"));
        replies.add(completed("resp_second", ANSWER));
        assertEquals("done", ask(2).text());
        assertEquals(1, actions.stream().filter("lean_compile"::equals).count());
        assertEquals(2, requests.size());
    }

    @Test void incompleteConflictingOrUnboundItemsNeverAuthorizeAnyTool() throws Exception {
        String fragment = "data: {\"type\":\"response.function_call_arguments.delta\",\"item_id\":\"fc_1\","
                + "\"delta\":\"{\"}\n\n";
        String empty = completed("resp_first");
        for (var stream : List.of(
                done(0, CALL) + completed(""),
                done(0, CALL) + completed("resp_first", ANSWER),
                done(1, CALL) + empty,
                done(0, REASON) + done(0, CALL) + empty,
                done(0, REASON.replace("opaque-fixture", "")) + done(1, CALL) + empty,
                done(0, CALL).replace(".done", ".added") + empty,
                done(0, CALL.replace("completed", "in_progress")) + empty,
                done(0, CALL.replace("\"status\":\"completed\",", "")) + empty,
                done(0, CALL.replace("research_tools", "other")) + empty,
                fragment + done(0, CALL) + empty,
                done(0, CALL) + done(1, CALL) + empty)) {
            replies.add(stream);
            assertThrows(Failure.class, () -> ask(2));
            assertEquals(1, requests.size());
            requests.remove();
            assertFalse(actions.contains("lean_compile"));
        }
    }

    private ResponsesClient.Result ask(int max) throws Exception {
        return client.respondWithTools("fixture", "chosen", "high", "instructions", "question",
                tools, max, activity, progress, null);
    }

    private static String evidenceCall(int id, String path, int offset, int length) throws IOException {
        var item = JSON.createObjectNode().put("type", "function_call").put("namespace", "research_tools")
                .put("name", "read_evidence").put("id", "fc_" + id).put("call_id", "call_" + id)
                .put("status", "completed");
        return item.put("arguments", JSON.createObjectNode().put("path", path)
                .put("offset", offset).put("length", length).toString()).toString();
    }

    @Test void writerSendsSelectedImageAndThenOrdinaryWorkspaceOutputInTheSameRound(@TempDir Path root)
            throws Exception {
        var path = root.resolve("private.png");
        ImageIO.write(new BufferedImage(2, 3, BufferedImage.TYPE_INT_RGB), "png", path.toFile());
        var image = ChatDocument.file(path);
        var group = UUID.randomUUID();
        tools = tools.withInstructionFiles(id -> group.equals(id) ? List.of(image) : List.of(), () -> true);
        var args = JSON.createObjectNode().put("group", group.toString()).put("document", 1)
                .put("format", "auto").putNull("cursor");
        args.putArray("pages").add(1);
        var read = JSON.createObjectNode().put("type", "function_call").put("namespace", "research_tools")
                .put("name", "read_research_attachment").put("id", "fc_file").put("call_id", "call_file")
                .put("status", "completed").put("arguments", args.toString());
        replies.add(completed("resp_attachment", REASON, read.toString()));
        replies.add(completed("resp_workspace", CALL));
        replies.add(completed("resp_final", ANSWER));
        assertEquals("done", ask(3).text());
        var first = requests.remove().body();
        assertEquals("read_research_attachment", first.at("/tools/0/tools/1/name").textValue());
        assertFalse(first.toString().contains("private.png"));
        assertFalse(first.toString().contains("data:image"));
        var output = requests.remove().body().at("/input/3");
        assertEquals("call_file", output.path("call_id").textValue());
        assertEquals("input_text", output.at("/output/0/type").textValue());
        assertEquals(1, JSON.readTree(output.at("/output/0/text").textValue()).at("/0/image").intValue());
        assertEquals("input_image", output.at("/output/1/type").textValue());
        assertEquals("high", output.at("/output/1/detail").textValue());
        assertEquals(image.image(1), output.at("/output/1/image_url").textValue());
        var continuation = requests.remove().body().path("input");
        assertEquals(output, continuation.get(3));
        assertEquals("compile-fixture", continuation.get(5).path("output").textValue());
    }

    @Test void revocationWhileLoadingAnInstructionCannotSendAnyFollowUp() throws Exception {
        var active = new java.util.concurrent.atomic.AtomicBoolean(true);
        tools = tools.withInstructionFiles(_ -> {
            active.set(false);
            return List.of(ChatDocument.text("private-name", "private material"));
        }, active::get);
        var args = JSON.createObjectNode().put("group", UUID.randomUUID().toString()).put("document", 1)
                .put("format", "text").putNull("cursor");
        args.putArray("pages").add(1);
        var call = JSON.createObjectNode().put("type", "function_call").put("namespace", "research_tools")
                .put("name", "read_research_attachment").put("id", "fc_once").put("call_id", "call_once")
                .put("status", "completed").put("arguments", args.toString());
        replies.add(completed("resp_read", call.toString()));
        replies.add(completed("resp_unexpected", ANSWER));
        assertEquals(Kind.TOOL, assertThrows(Failure.class, () -> ask(2)).kind());
        assertFalse(active.get());
        assertEquals(1, requests.size());
        assertFalse(requests.remove().body().toString().contains("private"));
    }

    @Test void independentReviewReturnsOrderedEvidenceInOneFollowUp() throws Exception {
        tools = ResearchTools.reviewEvidence(Map.of("article.txt", "甲🟢丙", "claims.json", "[]"), () -> true);
        replies.add(completed("resp_read", SEARCH, REASON, evidenceCall(4, "article.txt", 1, 2),
                evidenceCall(3, "claims.json", 0, 2), evidenceCall(8, "article.txt", 0, 1)));
        replies.add(completed("resp_result", ANSWER));
        var answer = askWithSearch();
        assertEquals(List.of("https://example.test/article"), answer.searchSources());
        assertEquals(2, requests.size());
        var first = requests.remove().body();
        assertTrue(first.path("parallel_tool_calls").asBoolean());
        var reader = first.at("/tools/1/tools/0");
        assertTrue(reader.path("strict").asBoolean());
        var offset = reader.at("/parameters/properties/offset");
        assertEquals(0, offset.path("minimum").asInt(-1));
        assertEquals(Integer.MAX_VALUE, offset.path("maximum").asInt());
        assertEquals("From 0 to 2147483647 inclusive, or null for the default.", offset.path("description").textValue());
        var second = requests.remove().body();
        assertFalse(second.has("tool_choice"));
        List<JsonNode> replay = second.path("input").valueStream().toList();
        assertEquals(JSON.readTree(REASON), replay.get(replay.size() - 7));
        List<JsonNode> outputs = replay.subList(replay.size() - 3, replay.size());
        assertTrue(outputs.stream().allMatch(n -> "function_call_output".equals(n.path("type").textValue())));
        assertEquals(List.of("call_4", "call_3", "call_8"),
                outputs.stream().map(n -> n.path("call_id").textValue()).toList());
        assertEquals(List.of("🟢丙", "[]", "甲\n[next offset=1]"),
                outputs.stream().map(n -> n.path("output").textValue()).toList());
        assertEquals(1, actions.stream().filter("settle"::equals).count());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void parallelReadsFollowOutputPositionsEvenWhenTheSecondFinishesFirst(boolean sparse) throws Exception {
        tools = ResearchTools.reviewEvidence(Map.of("article.txt", "a", "claims.json", "[]"), () -> true);
        String first = evidenceCall(8, "article.txt", 0, 1);
        String second = evidenceCall(3, "claims.json", 0, 2);
        replies.add(done(1, second) + done(0, first)
                + (sparse ? completed("resp_read") : completed("resp_read", first, second)));
        replies.add(completed("resp_result", ANSWER));
        assertEquals("done", ask(2).text());
        assertEquals(2, requests.size());
        requests.remove();
        var input = requests.remove().body().path("input");
        assertEquals("call_8", input.at("/3/call_id").textValue());
        assertEquals("a", input.at("/3/output").textValue());
        assertEquals("call_3", input.at("/4/call_id").textValue());
        assertEquals("[]", input.at("/4/output").textValue());
    }

    @Test void conflictingPositionsCannotAuthorizeAParallelRead() throws Exception {
        String first = evidenceCall(1, "article.txt", 0, 1);
        String second = evidenceCall(2, "claims.json", 0, 2);
        String args = "data: {\"type\":\"response.function_call_arguments.done\",\"item_id\":\"fc_1\","
                + "\"output_index\":1,\"arguments\":" + JSON.readTree(first).get("arguments") + "}\n\n";
        for (String events : List.of(done(1, first) + done(0, second), args,
                done(1, first).replace(".done", ".added") + done(0, first),
                done(0, first).replace("\"output_index\":0", "\"output_index\":4294967296"))) {
            tools = ResearchTools.reviewEvidence(Map.of("article.txt", "a", "claims.json", "[]"), () -> true);
            replies.add(events + completed("resp_read", first, second));
            var failure = assertThrows(Failure.class, () -> ask(2));
            assertEquals(1, requests.size());
            assertFalse(actions.contains("settle"));
            assertEquals(ResponsesClient.ProtocolIssue.INVALID_TOOL_CALL, failure.protocolIssue());
            requests.clear();
        }
    }

    @Test void invalidEvidenceBatchCannotSendPartialResults() throws Exception {
        String first = evidenceCall(1, "article.txt", 0, 1);
        for (String bad : List.of(first, evidenceCall(2, "other.txt", 0, 1),
                CALL.replace("call_1", "call_2").replace("fc_1", "fc_2"))) {
            tools = ResearchTools.reviewEvidence(Map.of("article.txt", "private"), () -> true);
            replies.add(completed("resp_bad", SEARCH, REASON, first, bad));
            assertEquals(Kind.TOOL, assertThrows(Failure.class, this::askWithSearch).kind());
            assertEquals(1, requests.size());
            requests.clear();
        }
    }

    @Test void evidenceExpansionRespectsTransportCapacityBeforeNextPost() throws Exception {
        client.close();
        client = new ResponsesClient(URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/v1/"),
                HttpClient.Builder.NO_PROXY, new ResponseBounds.Capacity(8192, 8192, 8192, 65536));
        tools = ResearchTools.reviewEvidence(Map.of("article.txt", "a".repeat(9000)), () -> true);
        replies.add(completed("resp_large", SEARCH, REASON, evidenceCall(1, "article.txt", 0, 4500),
                evidenceCall(2, "article.txt", 4500, 4500), evidenceCall(3, "unapproved", 0, 1)));
        assertEquals(Kind.INCOMPLETE, assertThrows(Failure.class, this::askWithSearch).kind());
        assertEquals(1, requests.size());
    }

    private ResponsesClient.Result askWithSearch() throws Exception {
        return client.respondWithTools("fixture", "chosen", "high", "instructions", "question",
                true, tools, 2, activity, progress, null);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void requiredWebSearchCanPrecedeOrFollowANamespacedCall(boolean searchFirst) throws Exception {
        if (searchFirst) {
            replies.add(completed("resp_one", SEARCH, REASON, CALL));
            replies.add(completed("resp_two", ANSWER));
        } else {
            replies.add(completed("resp_one", REASON, CALL));
            replies.add(completed("resp_two", SEARCH, ANSWER));
        }
        var answer = askWithSearch();
        assertEquals(List.of("https://example.test/article"), answer.searchSources());
        assertEquals(1, phases.stream().filter(p -> p == ResponseActivity.Phase.SEARCHED).count());
        assertEquals(2, requests.size());
        var first = requests.remove().body();
        var second = requests.remove().body();
        assertEquals("required", first.path("tool_choice").textValue());
        assertEquals(!searchFirst, second.has("tool_choice"));
        for (var request : List.of(first, second)) {
            assertEquals(2, request.path("tools").size());
            assertEquals("web_search", request.at("/tools/0/type").textValue());
            assertEquals("namespace", request.at("/tools/1/type").textValue());
            assertEquals("research_tools", request.at("/tools/1/name").textValue());
            assertEquals("lean_compile", request.at("/tools/1/tools/0/name").textValue());
            assertEquals(JSON.valueToTree(List.of("reasoning.encrypted_content", "web_search_call.action.sources")),
                    request.path("include"));
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void optionalSearchPreservesOnlyObservedSourcesAcrossWorkspaceCalls(boolean searched) throws Exception {
        replies.add(searched ? completed("resp_one", SEARCH, REASON, CALL) : completed("resp_one", REASON, CALL));
        String annotated = ANSWER.replace("\"text\":",
                "\"annotations\":[{\"type\":\"url_citation\",\"url\":\"https://example.test/claim\"}],\"text\":");
        replies.add(completed("resp_two", annotated));
        var answer = client.respondWithTools("fixture", "chosen", "high", "instructions", "question",
                WebSearch.OPTIONAL, tools, 2, activity, progress, null);
        assertEquals("done", answer.text());
        assertEquals(searched ? List.of("https://example.test/article") : List.of(), answer.searchSources());
        assertEquals(searched, phases.contains(ResponseActivity.Phase.SEARCHED));
        assertEquals(2, requests.size());
        for (var request : requests) {
            assertFalse(request.body().has("tool_choice"));
            assertEquals("web_search", request.body().at("/tools/0/type").textValue());
            assertEquals("research_tools", request.body().at("/tools/1/name").textValue());
            assertEquals("web_search_call.action.sources", request.body().at("/include/1").textValue());
        }
    }

    @Test void anOpenedPageSurvivesToolContinuationAndAnIdenticalSourceStillCounts() throws Exception {
        String open = """
                {"type":"web_search_call","status":"completed","action":{"type":"open_page",
                 "url":"https://example.test/article#chapter"}}""".replace("\n", "");
        replies.add(completed("resp_one", open, SEARCH, open.replace("article", "history"), REASON, CALL));
        replies.add(completed("resp_two", open.replace("article", "erratum"), ANSWER));
        assertEquals(List.of("https://example.test/article", "https://example.test/history",
                "https://example.test/erratum"), askWithSearch().searchSources());
        assertEquals(2, requests.size());
    }

    @Test void localCallsAndProvisionalCitationsCannotReplaceVerifiedSearchEvidence() {
        replies.add(completed("resp_one", CALL));
        replies.add(completed("resp_two", ANSWER));
        assertEquals("web_search_unverified", assertThrows(Failure.class, this::askWithSearch).code());
        String provisional = ANSWER.replace("\"text\":",
                "\"annotations\":[{\"type\":\"url_citation\",\"url\":\"https://example.test/draft\"}],\"text\":");
        replies.add(completed("resp_three", provisional,
                SEARCH.replace("Example.test", "localhost"), CALL.replace("call_1", "call_2")));
        replies.add(completed("resp_four", ANSWER));
        assertEquals("web_search_no_source", assertThrows(Failure.class, this::askWithSearch).code());
        assertEquals(4, requests.size());
    }

    @Test void anExplicitSearchFailureStopsThePendingLocalCall() {
        String failed = SEARCH.replace("\"action\":{", "\"action\":{\"status\":\"failed\",");
        replies.add(completed("resp_failed", CALL, failed));
        assertEquals("web_search_unverified", assertThrows(Failure.class, this::askWithSearch).code());
        assertFalse(actions.contains("lean_compile"));
        assertEquals(1, requests.size());
    }

    @Test void continuationReplaysEncryptedReasoningAndPairsTheCallWithItsResult() throws Exception {
        replies.add("data: {\"type\":\"response.output_item.done\",\"item\":" + CALL + "}\n\n"
                + completed("resp_one", REASON, CALL));
        replies.add(completed("resp_two", ANSWER));
        UUID continuation = nextId;
        var result = ask(2);
        assertEquals(List.of("SENDING", "ACCEPTED", "usage 7/3", "settle", "lean_compile",
                "reserve", "SENDING", "ACCEPTED", "usage 7/3"), actions);
        assertEquals(List.of("done"), previews);
        assertEquals(2, result.requests());
        assertEquals(14, result.inputTokens());
        assertEquals(6, result.outputTokens());
        assertEquals("done", result.text());
        assertTrue(result.documentsRead().isEmpty());
        assertTrue(result.searchSources().isEmpty());
        assertEquals(2, requests.size());
        var first = requests.remove();
        var next = requests.remove();
        assertEquals(firstId, first.id());
        assertEquals(continuation, next.id());
        assertNotEquals(first.id(), next.id());
        assertEquals(List.of(first.id(), next.id()), receipts.stream()
                .map(ResponseActivity.Receipt::clientRequestId).distinct().toList());
        assertEquals(List.of("resp_one", "resp_two"), receipts.stream()
                .map(ResponseActivity.Receipt::responseId).filter(id -> !id.isEmpty()).distinct().toList());
        for (var request : List.of(first.body(), next.body())) {
            assertFalse(request.path("store").asBoolean(true));
            assertFalse(request.has("previous_response_id"));
            assertFalse(request.has("conversation"));
            assertFalse(request.path("parallel_tool_calls").asBoolean(true));
            assertEquals(JSON.valueToTree(List.of("reasoning.encrypted_content")), request.path("include"));
            assertEquals(1, request.path("tools").size());
            var namespace = request.at("/tools/0");
            assertEquals("namespace", namespace.path("type").textValue());
            assertEquals("research_tools", namespace.path("name").textValue());
            assertEquals(1, namespace.path("tools").size());
            JsonNode function = namespace.at("/tools/0");
            assertEquals("function", function.path("type").textValue());
            assertEquals("lean_compile", function.path("name").textValue());
            assertTrue(function.path("strict").booleanValue());
            assertEquals(tools.definitions().getFirst().inputSchema(), function.path("parameters"));
        }
        assertEquals(1, first.body().path("input").size());
        assertEquals(4, next.body().path("input").size());
        assertEquals(first.body().at("/input/0"), next.body().at("/input/0"));
        assertEquals(JSON.readTree(REASON), next.body().at("/input/1"));
        assertEquals(JSON.readTree(CALL), next.body().at("/input/2"));
        assertEquals(JSON.readTree("""
                {"type":"function_call_output","call_id":"call_1","output":"compile-fixture"}"""),
                next.body().at("/input/3"));
    }

    @Test void eachPostHasItsOwnReceiptAndOnlyItsOwnConfirmedUsage() throws Exception {
        replies.add(completed("resp_one", CALL));
        String second = CALL.replace("fc_1", "fc_2").replace("call_1", "call_2");
        replies.add(completed("resp_two", second).replace("\"usage\":", "\"unavailable\":"));
        replies.add(completed("resp_three", ANSWER));
        var result = ask(3);
        assertEquals(List.of("SENDING", "ACCEPTED", "usage 7/3", "settle", "lean_compile",
                "reserve", "SENDING", "ACCEPTED", "settle", "lean_compile",
                "reserve", "SENDING", "ACCEPTED", "usage 7/3"), actions);
        assertEquals(3, result.requests());
        assertEquals(-1, result.inputTokens());
        assertEquals(-1, result.outputTokens());
        var ids = requests.stream().map(Request::id).toList();
        assertEquals(3, ids.stream().distinct().count());
        assertEquals(ids, receipts.stream().map(ResponseActivity.Receipt::clientRequestId).distinct().toList());
        var input = List.copyOf(requests).getLast().body().path("input");
        assertEquals("call_1", input.at("/2/call_id").textValue());
        assertEquals("call_2", input.at("/4/call_id").textValue());
    }

    @Test void optionalFunctionCanBeSkippedAndTheDefaultRoundHasNoLocalGrant() throws Exception {
        replies.add(completed("resp_plain", ANSWER));
        assertEquals("done", ask(1).text());
        assertEquals(1, requests.remove().body().path("tools").size());
        replies.add(completed("resp_unapproved", CALL));
        assertEquals(Kind.TOOL, assertThrows(Failure.class, () -> client.respondRound("fixture",
                "chosen", "high", "rules", "question", false, activity, progress)).kind());
        var body = requests.remove().body();
        assertFalse(body.has("tools"));
        assertFalse(body.has("include"));
        assertFalse(actions.contains("lean_compile"));
    }

    @Test void invalidOrAmbiguousCallsNeverReachTheHandler() {
        var invalid = List.of(CALL.replace("lean_compile", "read_document"),
                CALL.replace("\"call_1\"", "\"\""), CALL.replace("\"status\":\"completed\",", ""),
                CALL.replace("completed", "in_progress"),
                CALL.replace("research_tools", "other"), CALL.replace("\"namespace\":\"research_tools\",", ""),
                CALL.replace("{\\\"proof\\\":\\\"rfl\\\"}", "[]"),
                CALL.replace("rfl", "rfl\\\",\\\"proof\\\":\\\"dup"),
                CALL.replace("rfl", "rfl\\\"} {\\\"extra\\\":\\\"dup"),
                CALL + "," + CALL.replace("call_1", "call_2"));
        for (var item : invalid) {
            replies.add(completed("resp_invalid", item));
            var failure = assertThrows(Failure.class, () -> ask(2));
            assertEquals(Kind.TOOL, failure.kind());
            assertNull(failure.getCause());
        }
        assertEquals(invalid.size(), requests.size());
        assertFalse(actions.contains("lean_compile"));
    }

    @Test void waitForVerifiedCompletionAndUsableReasoningBeforeExecuting() {
        String proposed = "data: {\"type\":\"response.output_item.done\",\"item\":" + CALL + "}\n\n";
        for (var reply : List.of(proposed, proposed + completed("resp_missing", ANSWER),
                proposed + completed("resp_conflict", CALL.replace("rfl", "decide")),
                completed("resp_missing_context", "{\"type\":\"reasoning\"}", CALL),
                completed("resp_invalid", CALL, ANSWER.replace("assistant", "user")))) {
            replies.add(reply);
            assertThrows(Failure.class, () -> ask(2));
        }
        // The first proposal ended before completion. Its recovery POST received HTTP 400.
        assertEquals(6, requests.size());
        assertFalse(actions.contains("lean_compile"));
    }

    @Test void trailingBytesAfterAConfirmedToolCallDoNotReplayIt() throws Exception {
        replies.add(completed("resp_trailing", CALL) + "data: {");
        replies.add(completed("resp_final", ANSWER));
        assertEquals("done", ask(2).text());
        assertEquals(2, requests.size());
        assertEquals(1, actions.stream().filter("lean_compile"::equals).count());
    }

    @Test void noToolRunsWithoutAnAvailableContinuation() {
        assertEquals(Kind.BUDGET, assertThrows(Failure.class, () -> ask(0)).kind());
        assertTrue(requests.isEmpty());
        replies.add(completed("resp_exhausted", CALL));
        assertEquals(Kind.BUDGET, assertThrows(Failure.class, () -> ask(1)).kind());
        assertFalse(actions.contains("lean_compile"));
        assertEquals(1, requests.size());
    }

    @Test void repeatedCallIdCannotExecuteAgainWithinOrAcrossRequestsOnTheSameGrant() {
        replies.add(completed("resp_one", CALL));
        replies.add(completed("resp_duplicate", CALL));
        assertEquals(Kind.TOOL, assertThrows(Failure.class, () -> ask(3)).kind());
        replies.add(completed("resp_reused", CALL));
        assertEquals(Kind.TOOL, assertThrows(Failure.class, () -> ask(2)).kind());
        assertEquals(1, actions.stream().filter("lean_compile"::equals).count());
        assertEquals(3, requests.size());
    }

    @Test void cancellationDuringTheToolPreventsAnyFurtherPost() throws Exception {
        tools = grant((name, arguments) -> {
            Thread.currentThread().interrupt();
            return "withheld";
        });
        replies.add(completed("resp_one", CALL));
        assertThrows(InterruptedException.class, () -> ask(2));
        assertFalse(actions.contains("reserve"));
        assertEquals(1, requests.size());
    }

    private void twoToolReplies() {
        replies.add(completed("resp_one", CALL));
        replies.add(completed("resp_two", CALL.replace("fc_1", "fc_2").replace("call_1", "call_2")));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void lateIndexedCompletionCannotRedirectAnUnlabelledDeltaAfterTwoTools(boolean commentary) throws Exception {
        twoToolReplies();
        replies.add("""
                data: {"type":"response.output_item.added","output_index":0,
                data: "item":{"id":"a","type":"message","role":"assistant"}}

                data: {"type":"response.output_text.delta","item_id":"a","delta":"甲"}

                data: {"type":"response.output_item.added","output_index":1,
                data: "item":{"id":"b","type":"message","role":"assistant","phase":"%s"}}

                data: {"type":"response.output_item.done","output_index":0,
                data: "item":{"id":"a","type":"message","role":"assistant","status":"completed",
                data: "content":[{"type":"output_text","text":"甲"}]}}

                data: {"type":"response.output_text.delta","delta":"乙"}

                data: {"type":"response.output_text.done","item_id":"b","output_index":1,"text":"乙"}

                """.formatted(commentary ? "commentary" : "final_answer"));
        replies.add(completed("resp_final", ANSWER));
        assertEquals("done", ask(3).text());
        assertEquals(2, actions.stream().filter("lean_compile"::equals).count());
        assertEquals(4, requests.size());
        var posts = List.copyOf(requests);
        JsonNode original = posts.get(2).body().required("input");
        JsonNode resumed = posts.getLast().body().required("input");
        assertEquals("call_1", original.at("/2/call_id").textValue());
        assertEquals("call_2", original.at("/4/call_id").textValue());
        for (int i = 0; i < original.size(); i++) assertEquals(original.get(i), resumed.get(i));
        assertEquals(original.size() + 2, resumed.size());
        assertEquals(commentary ? "甲" : "甲乙", resumed.get(original.size()).required("content").textValue());
        assertEquals(commentary ? List.of("甲", "done") : List.of("甲", "乙", "done"), previews);
    }

    @Test void ordinaryPreviewAlsoWithholdsCommentaryBeforeReconnecting() throws Exception {
        twoToolReplies();
        replies.add("""
                data: {"type":"response.output_item.added","output_index":0,
                data: "item":{"id":"a","type":"message","role":"assistant","phase":"commentary"}}

                data: {"type":"response.output_text.delta","item_id":"a","delta":"private"}

                data: {"type":"response.output_item.added","output_index":1,
                data: "item":{"id":"b","type":"message","role":"assistant","phase":"final_answer"}}

                data: {"type":"response.output_text.delta","item_id":"b","delta":"public"}

                """);
        replies.add(completed("resp_final", ANSWER));
        var result = client.respondWithTools("fixture", "chosen", "high", "instructions", "question",
                tools, 3, previews::add, progress, null);
        assertEquals("done", result.text());
        assertEquals(List.of("public"), previews);
    }

    @Test void cancellingTheThirdConnectionBeforeDispatchDoesNotReportAnUnknownPost() {
        twoToolReplies();
        var cancel = new ResponseActivity() {
            private int attempts;
            @Override public void receipt(Receipt value) { receipts.add(value); }
            @Override public void activity(Phase phase) {
                if (phase == Phase.CONNECTING && ++attempts == 3) Thread.currentThread().interrupt();
            }
            @Override public void accept(String text) { fail("unexpected answer"); }
        };
        assertThrows(InterruptedException.class, () -> client.respondWithTools("fixture", "chosen", "high",
                "instructions", "question", tools, 3, cancel, progress, null));
        assertEquals(2, requests.size());
        assertEquals(List.of("resp_one", "resp_two"), receipts.stream()
                .map(ResponseActivity.Receipt::responseId).filter(id -> !id.isEmpty()).toList());
        assertEquals(List.of("SENDING", "ACCEPTED", "usage 7/3", "settle", "lean_compile", "reserve",
                "SENDING", "ACCEPTED", "usage 7/3", "settle", "lean_compile", "reserve"), actions);
    }

    @ParameterizedTest
    @ValueSource(strings = {"incomplete", "cancelled", "canceled"})
    void anAcceptedButUnfinishedThirdPostKeepsItsOwnTerminalReceipt(String status) {
        twoToolReplies();
        replies.add("""
                data: {"type":"response.%s","sequence_number":9,"response":{"id":"resp_three","status":"%s"}}

                """.formatted(status, status));
        assertEquals(Kind.INCOMPLETE, assertThrows(Failure.class, () -> ask(3)).kind());
        assertEquals(3, requests.size());
        assertEquals(List.of("SENDING", "ACCEPTED", "usage 7/3", "settle", "lean_compile", "reserve",
                "SENDING", "ACCEPTED", "usage 7/3", "settle", "lean_compile", "reserve",
                "SENDING", "ACCEPTED"), actions);
        var ids = requests.stream().map(Request::id).toList();
        assertEquals(List.of(new ResponseActivity.Receipt(ids.get(0), "", "resp_one", -1),
                new ResponseActivity.Receipt(ids.get(1), "", "resp_two", -1),
                new ResponseActivity.Receipt(ids.get(2), "", "resp_three", 9)),
                receipts.stream().filter(r -> !r.responseId().isEmpty()).toList());
    }

    @Test void contradictoryStopCannotAdvanceTheLastAcceptedPosition() {
        twoToolReplies();
        replies.add("""
                data: {"type":"response.created","sequence_number":0,"response":{"id":"resp_three"}}

                data: {"type":"response.incomplete","sequence_number":1,"response":{"id":"resp_three","status":"completed"}}

                """);
        assertEquals(Kind.INCOMPLETE, assertThrows(Failure.class, () -> ask(3)).kind());
        assertEquals(3, requests.size());
        assertEquals(new ResponseActivity.Receipt(List.copyOf(requests).getLast().id(), "", "resp_three", 0),
                receipts.getLast());
    }

    @Test void settlementCanStopBothTheToolAndItsContinuation() {
        denyTool = true;
        replies.add(completed("resp_one", CALL));
        assertThrows(IOException.class, () -> ask(2));
        assertEquals(List.of("SENDING", "ACCEPTED", "usage 7/3", "settle"), actions);
        assertEquals(1, requests.size());
    }

    @Test void aContinuationCannotReuseAnEarlierBudgetReceipt() {
        nextId = firstId;
        replies.add(completed("resp_one", CALL));
        assertEquals("invalid_request_id", assertThrows(Failure.class, () -> ask(2)).code());
        assertEquals("reserve", actions.getLast());
        assertEquals(1, requests.size());
    }

    @Test void oversizedToolOutputNeverReservesOrSendsAContinuation() throws Exception {
        client.close();
        client = new ResponsesClient(URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/v1/"),
                HttpClient.Builder.NO_PROXY, SmallBuffer.BUDGET);
        tools = grant((name, arguments) -> "x".repeat(SmallBuffer.REQUEST_BYTES));
        replies.add(completed("resp_one", CALL));
        assertEquals("input_too_long", assertThrows(Failure.class, () -> ask(2)).code());
        assertFalse(actions.contains("reserve"));
        assertEquals(1, requests.size());
    }

    @Test void regularAndProofGrantsCarryTheSameLargeEventAndPreview() throws Exception {
        String item = "{\"line\":1,\"statement\":\"" + "a".repeat(425) + "\"}";
        String claims = "{\"claims\":[" + (item + ",").repeat(10_000) + "{\"line\":10001}]}";
        assertTrue(claims.length() > SmallBuffer.EVENT_CHARS);
        String encoded = JSON.writeValueAsString(claims);
        String large = "data: {\"type\":\"response.output_text.delta\",\"delta\":" + encoded + "}\n\n"
                + completed("resp_full", ANSWER.replace("\"done\"", encoded));
        replies.add(large);
        assertTrue(claims.equals(ask(1).text()));
        assertTrue(claims.equals(previews.getFirst()));

        tools = new ResearchTools(tools.definitions(), (_, _) -> fail("unexpected call"), true);
        replies.add(large);
        var result = ask(1);
        assertEquals(claims.length(), result.text().length());
        assertTrue(claims.equals(result.text()));
        assertEquals(2, previews.size());
        assertTrue(claims.equals(previews.getLast()));
        assertEquals(2, requests.size());
    }

    @Test void proofContinuationsCarryTheWholeToolHistoryBeforeReservingTheNextPost() throws Exception {
        tools = new ResearchTools(tools.definitions(), (_, _) -> "x".repeat(SmallBuffer.REQUEST_BYTES), true);
        replies.add(completed("resp_call", REASON, CALL));
        replies.add(completed("resp_final", ANSWER));
        assertEquals("done", ask(2).text());
        assertEquals(2, requests.size());
        requests.remove();
        var output = requests.remove().body().path("input").get(3);
        assertEquals("call_1", output.path("call_id").textValue());
        assertEquals(SmallBuffer.REQUEST_BYTES, output.path("output").textValue().length());
    }

    @Test void theProofReaderStillRejectsDuplicateKeysAndTrailingJson() {
        tools = new ResearchTools(tools.definitions(), (_, _) -> fail("unexpected call"), true);
        String event = completed("resp_invalid", ANSWER);
        for (String invalid : List.of(event.replace("\"done\"", "\"one\",\"text\":\"two\""),
                event.replace("\n\n", " null\n\n"))) {
            replies.add(invalid);
            var failure = assertThrows(Failure.class, () -> ask(1));
            assertEquals(Kind.INTERRUPTED, failure.kind());
            assertEquals(ResponsesClient.ProtocolIssue.MALFORMED_JSON, failure.protocolIssue());
        }
    }

    @Test void toolErrorsDoNotExposeLocalDetailsOrRetry() throws Exception {
        tools = grant((name, arguments) -> { throw new IOException("private local details"); });
        replies.add(completed("resp_one", CALL));
        var failure = assertThrows(Failure.class, () -> ask(2));
        assertEquals(Kind.TOOL, failure.kind());
        assertNull(failure.getCause());
        assertEquals("tool_failed", failure.code());
        assertFalse(failure.toString().contains("private"));
        assertEquals(1, requests.size());
    }
}
