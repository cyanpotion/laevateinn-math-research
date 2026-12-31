package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.BooleanNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ReviewMaterials;
import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage;
import com.xenoamess.cyan_potion.laevateinn.budget.BudgetLog;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook.Harness;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchRoutes;
import com.xenoamess.cyan_potion.laevateinn.researchagent.SyntheticCodexCheck;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Stream;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class StudioBlindPublicationTest {
    private static final String SOURCE = "https://example.test/independent";
    private static final String INITIAL = "Initial table only";
    private static final String INITIAL_SOURCE = "https://example.test/coordinator-only";
    private static final String PRIOR_BLIND = "Private instructions for the first reader";
    // The malformed DOI is rejected locally before any public metadata lookup.
    private static final ResponsesJourney.Call DOI = new ResponsesJourney.Call("publication_updates",
            Map.of("doi", "invalid"), text -> assertTrue(text.contains("仅填写") && text.contains("DOI")));

    private enum Role {
        BLIND, MISSING_SEARCH, DECISION, MISSING_DECISION_SEARCH, SCORE, SUPPLEMENT, REPAIR, OPINION;

        boolean decision() { return this == DECISION || this == MISSING_DECISION_SEARCH; }
        boolean citation() { return this == BLIND || this == MISSING_SEARCH || decision(); }
        boolean review() { return this == SCORE || this == SUPPLEMENT; }
        boolean search() { return citation() || review(); }
        boolean page() { return search() && this != MISSING_SEARCH && this != MISSING_DECISION_SEARCH; }
        boolean independent() { return this != REPAIR; }
    }

    private final List<JsonNode> posts = new CopyOnWriteArrayList<>();
    private final SyntheticCodexCheck codex = new SyntheticCodexCheck();

    private static Stream<Arguments> routes() {
        return Stream.of(Harness.DIRECT, Harness.CODEX)
                .flatMap(harness -> Stream.of(Role.values()).map(role -> Arguments.of(harness, role)));
    }

    @ParameterizedTest @MethodSource("routes")
    void toolsAndSearchBelongToTheReservedRole(Harness harness, Role role, @TempDir Path home)
            throws Exception {
        var profile = home.resolve("profile");
        if (harness == Harness.DIRECT)
            new StudioExecution(profile).save(StudioExecution.Feature.RESEARCH, StudioExecution.Mode.DIRECT);
        var http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        http.createContext("/v1/responses", exchange -> answer(exchange, role));
        http.start();
        try (var advisor = SyntheticAdvisor.open(home, profile, http.getAddress().getPort());
             var room = new ResearchSession(home, profile, false, advisor)) {
            room.accounts.refresh.close();
            var owner = advisor.addAccount("合成账号");
            advisor.login(owner);
            assertTrue(advisor.followPriority());
            advisor.seedModels(advisor.profiles().getFirst(), List.of(new Model("chosen", "Test", List.of("high"))));
            advisor.select("chosen", "high");
            var book = room.notebook;
            String id = book.startReviewed(book.topics().add("Trees", "How many edges?"), "", 10, harness).id();
            book.saveDraft(id, 0, "Trees", "A single vertex has no edges.");
            String revision = Stage.revisionOf(book, id);
            int step = role == Role.SCORE ? 5 : 6;
            var calls = ResearchRun.CallIds.random();
            book.saveRun(id, ResearchRun.start(id, step, 10).dispatch(revision, "rules", calls));
            var route = harness == Harness.DIRECT ? null : codexRoute(room, owner, role);
            try (var channel = new StudioChannel(room, id, profile, 70, step, route)) {
                channel.remember(step, UUID.randomUUID(), revision, INITIAL, INITIAL_SOURCE);
                var history = channel.previousAttempts(step);
                assertTrue(history.contains(INITIAL) && history.contains(INITIAL_SOURCE));
                var message = new Message("Review this edition.", "Frozen article.");
                var decision = UUID.randomUUID();
                if (role.decision()) {
                    for (var reserved : List.of(calls.independent(), calls.coordinator())) {
                        assertEquals(ResearchPilot.Delivery.REJECTED, assertThrows(ResearchPilot.Unavailable.class,
                                () -> channel.publicationDecision(reserved, message, revision, calls.independent())).delivery());
                    }
                    assertEquals(ResearchPilot.Delivery.REJECTED, assertThrows(ResearchPilot.Unavailable.class,
                            () -> channel.publicationDecision(decision, message, revision, calls.coordinator())).delivery());
                    assertEquals(ResearchPilot.Delivery.REJECTED, assertThrows(ResearchPilot.Unavailable.class,
                            () -> channel.publicationDecision(decision, message, "old", calls.independent())).delivery());
                    assertTrue(posts.isEmpty() && codex.pipe == null && BudgetLog.load(profile).receipts().isEmpty());
                    assertTrue(ProjectConversation.files(book.store().open(id)).isEmpty());
                }
                if (role == Role.DECISION) {
                    var blind = channel.blindReferences(calls.independent(), new Message(PRIOR_BLIND, "Paper."), revision);
                    assertEquals(List.of(SOURCE), blind.searchSources());
                    posts.clear();
                }
                if (role == Role.BLIND || role == Role.SCORE) {
                    assertEquals(ResearchPilot.Delivery.REJECTED, assertThrows(ResearchPilot.Unavailable.class,
                            () -> channel.blindReferences(calls.coordinator(), message, revision)).delivery());
                    assertEquals(ResearchPilot.Delivery.REJECTED, assertThrows(ResearchPilot.Unavailable.class,
                            () -> channel.blindReferences(calls.independent(), message,
                                    role == Role.SCORE ? revision : "old")).delivery());
                    assertTrue(posts.isEmpty() && codex.pipe == null && BudgetLog.load(profile).receipts().isEmpty());
                }
                if (role == Role.MISSING_SEARCH || role == Role.MISSING_DECISION_SEARCH) {
                    var missing = assertThrows(ResearchPilot.Unavailable.class,
                            () -> {
                                if (role.decision()) channel.publicationDecision(decision, message, revision, calls.independent());
                                else channel.blindReferences(calls.independent(), message, revision);
                            });
                    assertEquals(ResearchPilot.Delivery.ACCEPTED, missing.delivery());
                    assertEquals(harness == Harness.DIRECT ? ResearchPilot.Unavailable.Issue.SEARCH_UNVERIFIED
                            : ResearchPilot.Unavailable.Issue.NO_SOURCE, missing.issue());
                } else {
                    var response = switch (role) {
                        case BLIND -> channel.blindReferences(calls.independent(), message, revision);
                        case DECISION -> channel.publicationDecision(decision, message, revision, calls.independent());
                        case SCORE, SUPPLEMENT -> channel.reviewObserved(calls.independent(), message, step,
                                new ReviewMaterials(revision, Map.of("article.txt", "Frozen article."), "Read only."));
                        case REPAIR, OPINION ->
                                channel.sendObserved(UUID.randomUUID(), message, false, role.independent(), step);
                        default -> throw new AssertionError();
                    };
                    assertEquals("done", response.text());
                    assertEquals(role.page() ? List.of(SOURCE) : List.of(), response.searchSources());
                }
                if (harness == Harness.DIRECT) checkDirect(role);
                else checkCodex(role);
                var receipts = BudgetLog.load(profile).receipts();
                int perTurn = harness == Harness.DIRECT && role.citation() ? 2 : 1;
                int turns = role == Role.DECISION ? 2 : 1;
                assertEquals(perTurn * turns, receipts.size());
                if (role.decision()) {
                    var expected = BudgetLog.request(owner, id, 6, true, "chosen", decision);
                    assertEquals(expected, receipts.get(receipts.size() - perTurn).request());
                    var paper = book.store().open(id);
                    var files = ProjectConversation.files(paper);
                    assertEquals(turns, files.size());
                    if (turns == 2) {
                        assertEquals(calls.independent().toString(), receipts.getFirst().request().requestId());
                        assertEquals(calls.independent().toString(), ProjectConversation.read(paper, files.getFirst()).requestId());
                    }
                    var saved = ProjectConversation.read(paper, files.getLast());
                    assertEquals(decision.toString(), saved.requestId());
                    assertEquals("INDEPENDENT", saved.role());
                    assertEquals(6, saved.step());
                    assertEquals(role.page() ? List.of(SOURCE) : List.of(), saved.sources());
                    assertEquals(calls, book.run(id).orElseThrow().pending().calls());
                }
            }
        } finally {
            http.stop(0);
        }
    }

    private ResearchRoutes codexRoute(ResearchSession room, UUID owner, Role role) throws IOException {
        var accounts = SyntheticAccounts.restore(room.profile, ignored -> SyntheticAccounts.Refresh.OK);
        accounts.select(owner);
        var provider = new CodexResearchProvider(request -> {
            assertEquals(role.independent(), request.independent());
            assertEquals(role.search(), request.search());
            assertEquals(role.citation() || role.review(), request.tools() != null);
            if (request.tools() != null) {
                assertTrue(request.tools().readOnlyReview());
                assertEquals(role.citation(), request.tools().citationReview());
            }
            codex.events = (role.citation() ? CodexJourney.toolEvent(0, DOI) : "")
                    + (role.page() ? CodexJourney.page(SOURCE) : "") + """
                    {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"m","phase":"final_answer","text":"done"}}}
                    {"method":"turn/completed","params":{"threadId":"T","turn":{"id":"A","status":"completed","items":[]}}}
                    """;
            return codex.bindRequest(accounts, owner, room.profile.resolve("unused"), room.profile.resolve("turns"),
                    request.id(), room.notebook.rules(), request.model(), request.effort(), request.search(), ignored -> {});
        }, room.network, true);
        return new ResearchRoutes(List.of(provider));
    }

    private void answer(HttpExchange exchange, Role role) throws IOException {
        try (exchange) {
            posts.add(JSON.readTree(exchange.getRequestBody()));
            var event = JSON.createObjectNode().put("type", "response.completed").put("sequence_number", 0);
            var response = event.putObject("response").put("id", "resp_" + posts.size()).put("status", "completed");
            response.putObject("usage").put("input_tokens", 3).put("output_tokens", 2).put("total_tokens", 5);
            var output = response.putArray("output");
            if (role.citation() && posts.size() == 1) {
                output.addObject().put("type", "function_call").put("namespace", "research_tools")
                        .put("name", DOI.name()).put("status", "completed").put("id", "fc_1").put("call_id", "call_0")
                        .put("arguments", JSON.writeValueAsString(DOI.arguments()));
            } else {
                if (role.page()) output.addObject().put("type", "web_search_call").put("status", "completed")
                        .putObject("action").put("type", "search").putArray("sources").addObject()
                        .put("type", "url").put("url", SOURCE);
                output.addObject().put("type", "message").put("status", "completed").put("role", "assistant")
                        .putArray("content").addObject().put("type", "output_text").put("text", "done");
            }
            var bytes = ("data: " + event + "\n\n").getBytes(UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }

    private void checkDirect(Role role) {
        assertEquals(role.citation() ? 2 : 1, posts.size());
        for (var body : posts) {
            assertIsolated(body.toString());
            checkPublicationFields(body.path("instructions").asText(), role);
            assertEquals(role.citation(), body.path("instructions").asText().contains("检索同刊通知"));
            assertEquals(role.search() ? 2 : 0, body.path("tools").size());
            if (role.search()) {
                assertEquals("web_search", body.at("/tools/0/type").asText());
                assertEquals("required", body.path("tool_choice").asText());
                checkNamespace(body.at("/tools/1"), role, "parameters");
            }
        }
        if (role.citation()) {
            var input = posts.getLast().path("input");
            var reply = input.get(input.size() - 1);
            assertEquals("function_call_output", reply.path("type").asText());
            assertEquals("call_0", reply.path("call_id").asText());
            DOI.after(reply.path("output").asText());
        }
    }

    private void checkCodex(Role role) throws IOException {
        assertTrue(posts.isEmpty());
        var thread = codex.pipe.sent(0);
        assertEquals("thread/start", thread.path("method").asText());
        assertEquals(BooleanNode.FALSE, thread.at("/params/ephemeral"));
        assertEquals(role.search(), thread.at("/params/experimentalRawEvents").asBoolean());
        assertIsolated(thread.toString());
        assertIsolated(codex.pipe.sent(1).toString());
        checkPublicationFields(thread.toString() + codex.pipe.sent(1), role);
        assertEquals(role.citation(), (thread.toString() + codex.pipe.sent(1)).contains("检索同刊通知"));
        var tools = thread.at("/params/dynamicTools");
        assertEquals(role.search() ? 1 : 0, tools.size());
        if (role.search()) checkNamespace(tools.get(0), role, "inputSchema");
        if (role.citation()) {
            var reply = codex.pipe.sent(2);
            assertTrue(reply.at("/result/success").asBoolean());
            DOI.after(reply.at("/result/contentItems/0/text").asText());
        }
    }

    private static void assertIsolated(String message) {
        assertFalse(message.contains(INITIAL) || message.contains(INITIAL_SOURCE) || message.contains(PRIOR_BLIND));
    }

    private static void checkPublicationFields(String instructions, Role role) {
        assertEquals(role.decision(), instructions.contains("source 必须是本轮实际查到的完整 URL"));
        assertEquals(role.citation() && !role.decision(), instructions.contains("请在 basis 中说明证据和局限"));
    }

    private static void checkNamespace(JsonNode namespace, Role role, String schema) {
        assertEquals("namespace", namespace.path("type").asText());
        assertEquals("research_tools", namespace.path("name").asText());
        var functions = namespace.path("tools");
        assertEquals(1, functions.size());
        if (role.citation()) ResponsesJourney.checkTools(functions, schema, true, false, false, true);
        else assertEquals("read_evidence", functions.get(0).path("name").asText());
    }
}
