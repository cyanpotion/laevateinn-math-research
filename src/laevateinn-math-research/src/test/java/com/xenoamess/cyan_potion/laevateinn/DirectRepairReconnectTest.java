package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.autopilot.OpeningStage;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot;
import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage;
import com.xenoamess.cyan_potion.laevateinn.budget.BudgetLog;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Outcome;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Usage;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchProvider;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchRoutes;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchTools;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/** A direct opening with one real workspace write, two interrupted streams and a tool-free format repair. */
@Timeout(90)
final class DirectRepairReconnectTest {
    private static final JsonMapper JSON = new JsonMapper();
    private static final String PAGE = "https://example.org/paths";
    private static final String EXTRA = "https://example.org/search-only";
    private static final String NOTE = "Workspace note on finite paths.";
    private static final String COMPLETE = """
            {"status":"COLLISION","summary":"定理一覆盖了本题。","quote":"定理一覆盖了本题。","gaps":[],
             "data":{"channels":"合成目录","terms":"finite paths","limits":"仅查合成目录",
                     "prior":[{"reference":"A. Example, Path lengths (2024).","url":"%s",
                               "locator":"p. 2, Theorem 1","assumptions":"有限路径","result":"边数等于顶点数减一",
                               "comparison":"条件一致，已给出相同结论","relation":"covered"}]}}
            """.formatted(PAGE).strip();
    private static final String MISSING_QUOTE = COMPLETE.replace("\"quote\":\"定理一覆盖了本题。\",", "");

    private record Post(UUID id, JsonNode body) {}

    // Count actual tool executions, not the number of POSTs carrying the already saved result.
    private record Observed(ResponsesResearchProvider direct, AtomicInteger writes) implements ResearchProvider {
        @Override public String id() { return direct.id(); }
        @Override public String label() { return direct.label(); }
        @Override public Set<Capability> capabilities() { return direct.capabilities(); }

        @Override public Session open(Request request) throws IOException {
            var tools = request.tools();
            if (tools == null) return direct.open(request);
            var observed = new ResearchTools(tools.definitions(), (name, arguments) -> {
                assertEquals("write_file", name);
                assertEquals(1, writes.incrementAndGet());
                return tools.call("call_note", name, arguments);
            });
            return direct.open(new Request(request.id(), request.message(), request.model(), request.effort(),
                    request.searchMode(), request.independent(), observed, request.stageReply()));
        }
    }

    private static String interrupted(String id, String fragment) {
        return """
                data: {"type":"response.created","sequence_number":0,"response":{"id":"%s","status":"in_progress"}}

                data: {"type":"response.output_text.delta","sequence_number":1,"delta":"%s"}

                """.formatted(id, fragment);
    }

    private static String completed(String id, String answer) {
        var event = JSON.createObjectNode().put("type", "response.completed").put("sequence_number", 0);
        var response = event.putObject("response").put("id", id).put("status", "completed");
        response.putObject("usage").put("input_tokens", 11).put("output_tokens", 5);
        var output = response.putArray("output");
        if (answer == null) {
            var pages = output.addObject().put("type", "web_search_call").put("status", "completed")
                    .putObject("action").put("type", "search").putArray("sources");
            for (String page : List.of(PAGE, EXTRA)) pages.addObject().put("type", "url").put("url", page);
            output.addObject().put("type", "reasoning").put("id", "rs_note").put("encrypted_content", "opaque-note")
                    .putArray("summary");
            var arguments = JSON.createObjectNode().put("path", "notes/once.txt").put("content", NOTE);
            output.addObject().put("type", "function_call").put("namespace", "research_tools")
                    .put("name", "write_file").put("id", "fc_note").put("call_id", "call_note")
                    .put("status", "completed").put("arguments", arguments.toString());
        } else {
            output.addObject().put("type", "message").put("role", "assistant").put("status", "completed")
                    .putArray("content").addObject().put("type", "output_text").put("text", answer);
        }
        return "data: " + event + "\n\n";
    }

    @Test void bothReconnectsKeepOneAttemptAndTheOriginalSearchWithoutRepeatingTheWrite(@TempDir Path home)
            throws Exception {
        Path rules = Path.of("math_research_public");
        for (String path : new RuleLoader(rules).snapshot(1, RuleLoader.Role.COORDINATOR).paths()) {
            Path copy = home.resolve(rules).resolve(path);
            Files.createDirectories(copy.getParent());
            Files.copy(rules.resolve(path), copy);
        }
        var profile = home.resolve("profile");
        new StudioExecution(profile).save(StudioExecution.Feature.RESEARCH, StudioExecution.Mode.DIRECT);
        var posts = new CopyOnWriteArrayList<Post>();
        var writes = new AtomicInteger();
        var replies = List.of(completed("resp_search", null), interrupted("resp_author", "AUTHOR_FRAGMENT"),
                completed("resp_invalid", MISSING_QUOTE), interrupted("resp_repair", "REPAIR_FRAGMENT"),
                completed("resp_fixed", COMPLETE));
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/responses", exchange -> {
            try (exchange) {
                var id = UUID.fromString(exchange.getRequestHeaders().getFirst("X-Client-Request-Id"));
                posts.add(new Post(id, JSON.readTree(exchange.getRequestBody())));
                if (posts.size() > replies.size()) {
                    exchange.sendResponseHeaders(400, -1);
                    return;
                }
                var bytes = replies.get(posts.size() - 1).getBytes(UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        server.start();
        UUID owner;
        String paper;
        ResearchRun run;
        try (var room = new ResearchSession(home, profile, false,
                SyntheticAdvisor.open(home, profile, server.getAddress().getPort()))) {
            room.accounts.refresh.close();
            owner = room.advisor.addAccount("合成账号");
            room.advisor.login(owner);
            assertTrue(room.advisor.followPriority());
            var model = new Model("chosen", "Test", List.of("high"));
            room.advisor.seedModels(room.advisor.profiles().getFirst(), List.of(model));
            room.advisor.select("chosen", "high");
            var book = room.notebook;
            var card = book.topics().add("Paths", "How many edges does a finite path have?");
            paper = book.startReviewed(card, "", 1, Notebook.Harness.DIRECT).id();
            var ready = book.run(paper).orElseThrow();
            var revision = Stage.revisionOf(book, paper);
            var route = new Observed(new ResponsesResearchProvider(room.advisor, owner, profile), writes);
            try (var channel = new StudioChannel(room, paper, profile, 70, 1, new ResearchRoutes(List.of(route)));
                 var pilot = new ResearchPilot(book, home, profile, 1, Map.of(1, new OpeningStage()), ignored -> {})) {
                assertEquals(StudioExecution.Mode.DIRECT, channel.mode());
                channel.previewOpening(ready, revision);
                channel.approveOpening(ready, revision);
                run = pilot.start(ready, 70, revision, channel).toCompletableFuture().get(60, TimeUnit.SECONDS);
            }
        } finally {
            server.stop(0);
        }
        assertEquals(5, posts.size(), run.gaps()::toString);
        assertEquals(1, writes.get());
        var reopened = new Notebook(home, profile);
        var work = reopened.store().open(paper).directory().resolve("private/workspace");
        assertTrue(Files.notExists(home.resolve("research-workspaces")));
        try (var paths = Files.walk(reopened.collection())) {
            var notes = paths.filter(p -> p.endsWith(Path.of("notes", "once.txt"))).toList();
            assertEquals(List.of(work.resolve("notes/once.txt")), notes);
            assertEquals(NOTE, Files.readString(notes.getFirst()));
        }
        assertEquals(ResearchRun.Status.COLLISION, run.status(), run.gaps()::toString);
        assertEquals(List.of(ResearchRun.Action.DISPATCH, ResearchRun.Action.COLLISION),
                run.history().stream().map(ResearchRun.Event::action).toList());
        var receipt = run.history().getLast().report().receipts().getFirst();
        assertEquals(StepReport.Check.OVERLAP, receipt.check());
        assertEquals(posts.getFirst().id().toString(), receipt.source());
        assertEquals(run, reopened.run(paper).orElseThrow());
        var path = receipt.location().split("#")[0];
        var evidence = new String(reopened.store().readCommittedEvidence(paper, path, 65536).orElseThrow(), UTF_8);
        assertTrue(evidence.contains("检索页 1  " + PAGE + "\n检索页 2  " + EXTRA));
        assertTrue(evidence.contains("检索页对照 匹配（检索页 1）"));
        assertFalse(evidence.contains("FRAGMENT") || evidence.contains(NOTE));
        verifyPosts(profile, posts, owner, paper);
    }

    private static void verifyPosts(Path profile, List<Post> posts, UUID owner, String paper) throws IOException {
        assertEquals("required", posts.getFirst().body().path("tool_choice").textValue());
        var rows = BudgetLog.load(profile).receipts();
        assertEquals(5, posts.stream().map(Post::id).distinct().count());
        assertEquals(posts.stream().map(p -> BudgetLog.request(owner, paper, 1, false, "chosen", p.id())).toList(),
                rows.stream().map(r -> r.request()).toList());
        for (int i = 0; i < posts.size(); i++) {
            var post = posts.get(i);
            var body = post.body();
            var input = body.path("input");
            var row = rows.get(i);
            boolean cut = i == 1 || i == 3;
            boolean resumed = i == 2 || i == 4;
            assertEquals(resumed ? posts.get(i - 1).id() : null, row.reconnectOf());
            assertEquals(cut ? new Usage(Outcome.FAILED, -1, -1) : new Usage(Outcome.COMPLETED, 11, 5), row.usage());
            var stop = BudgetLog.responseStop(profile, post.id());
            assertEquals(cut, stop.isPresent());
            if (cut) assertTrue(stop.orElseThrow().reconnectAllowed());
            var cursor = BudgetLog.response(profile, post.id()).orElseThrow();
            assertEquals(List.of("resp_search", "resp_author", "resp_invalid", "resp_repair", "resp_fixed").get(i),
                    cursor.responseId());
            assertEquals(cut ? 1 : 0, cursor.sequenceNumber());
            if (i == 1 || i == 2) {
                var outputs = input.valueStream()
                        .filter(node -> "function_call_output".equals(node.path("type").asText())).toList();
                assertEquals(1, outputs.size());
                assertEquals("call_note", outputs.getFirst().path("call_id").textValue());
                assertEquals("saved", outputs.getFirst().path("output").textValue());
                assertTrue(input.toString().contains("opaque-note"));
                assertFalse(body.has("tool_choice"));
            }
            if (i >= 3) {
                assertTrue(body.path("instructions").asText().contains("本次仅修复"));
                assertTrue(body.path("tools").isEmpty());
                assertTrue(input.at("/0/content").asText().contains(MISSING_QUOTE));
                assertFalse(input.toString().contains("call_note") || input.toString().contains("opaque-note")
                        || input.toString().contains(NOTE));
            }
            assertEquals(i == 2, input.toString().contains("AUTHOR_FRAGMENT"));
            assertEquals(i == 4, input.toString().contains("REPAIR_FRAGMENT"));
        }
    }
}
