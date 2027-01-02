package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ProofStage;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ProofVerdictTest;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot;
import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage;
import com.xenoamess.cyan_potion.laevateinn.budget.BudgetLog;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexRoundProbeTest;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchProvider;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchRoutes;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.PaperWorkspace;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.StageHistory;
import com.xenoamess.cyan_potion.laevateinn.researchagent.SyntheticDiscussion;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.File;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** Native proof replay and real author commands. Only the two model answers are simulated. */
@EnabledIfSystemProperty(named = "laevateinn.test.nativeLean", matches = ".+")
@ResourceLock(Resources.SYSTEM_PROPERTIES)
@Timeout(360)
class StudioProofExperimentJourneyTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String CLAIM = "Theorem 1. One equals one.";
    private static final String HEAD = "theorem Trial.one : (1 : Nat) = 1 := by";
    private static final String REPLY = """
            {"status":"COMPLETE","summary":"本版全文所有数学结论均已完成形式化证明。",
             "quote":"本版全文所有数学结论均已完成形式化证明。","gaps":[],
             "data":{"claims":[{"line":1,"statement":"%s","target":"Trial.one","premises":"无","evidenceLine":2}]}}
            """.formatted(CLAIM).strip();
    private static final boolean WINDOWS = File.separatorChar == '\\';
    private static final String PROGRAM = WINDOWS ? "count.cmd" : "count.sh";
    private static final String COMMAND = WINDOWS ? PROGRAM : "sh " + PROGRAM;
    private static final String SOURCE = WINDOWS
            ? "@echo off\r\nset /a product=6*7\r\necho SAMPLE_%product%\r\n"
            : "echo SAMPLE_$((6*7))\n";
    private static final String OBJECTION = "需再核对正文有无漏项。";
    private static final String NATIVE = "laevateinn.proof.nativeRoot";
    @TempDir Path home;

    @ParameterizedTest
    @ValueSource(strings = {"DIRECT", "CODEX"})
    void theReaderAndRecordedEvidenceReceiveOnlyTheSubmittedExperiment(String route) throws Exception {
        boolean codex = "CODEX".equals(route);
        if (codex) assumeTrue(!System.getProperty("laevateinn.codex.executable", "").isBlank());
        var publicRules = Path.of("math_research_public");
        for (var path : new RuleLoader(publicRules).snapshot(4, RuleLoader.Role.COORDINATOR).paths()) {
            var copy = home.resolve("math_research_public").resolve(path);
            Files.createDirectories(copy.getParent());
            Files.copy(publicRules.resolve(path), copy);
        }
        var profile = home.resolve("profile");
        if (!codex) new StudioExecution(profile).save(StudioExecution.Feature.RESEARCH, StudioExecution.Mode.DIRECT);
        var model = new Fixture();
        var http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        http.createContext("/v1/responses", model);
        http.start();
        String previous = System.setProperty(NATIVE, System.getProperty("laevateinn.test.nativeLean"));
        try (var room = new ResearchSession(home, profile, false,
                SyntheticAdvisor.open(home, profile, http.getAddress().getPort()))) {
            room.accounts.refresh.close();
            var owner = room.advisor.addAccount("Synthetic");
            room.advisor.login(owner);
            assertTrue(room.advisor.followPriority());
            room.advisor.seedModels(room.advisor.profiles().getFirst(),
                    List.of(new Model("gpt-5.4", "Test", List.of("high"))));
            room.advisor.select("gpt-5.4", "high");
            var book = room.notebook;
            var card = book.topics().add("One", "Prove reflexivity.");
            String lock = "leanprover/lean4:v" + System.getProperty("laevateinn.test.nativeVersion", "4.37.1");
            String id = book.startReviewed(card, lock, 1, Notebook.Harness.valueOf(route)).id();
            book.saveDraft(id, "One", CLAIM + "\nProof. By reflexivity.");
            String revision = Stage.revisionOf(book, id);
            var ready = book.saveRun(id, ResearchRun.start(id, 4, 1).instruct("all", "逐项核对全文结论。"));
            StudioGoal.save(profile, id, "70");
            try (var old = PaperWorkspace.author(home, book.collection(), id, revision, "Previous turn.",
                    lock, () -> true, null)) {
                old.commandHistory(4, UUID.randomUUID());
                var tools = old.tools(true, true);
                assertTrue(tools.call("old", "run_experiment", JSON.createObjectNode()
                        .put("command", "echo EARLIER_EXPERIMENT").put("source_path", "")).contains("EARLIER_EXPERIMENT"));
                assertEquals(1, old.experiments().size());
            }
            if (codex) {
                var accounts = SyntheticAccounts.restore(profile, ignored -> SyntheticAccounts.Refresh.OK);
                accounts.select(owner);
                try {
                    CodexRoundProbeTest.runLocal(home.resolve("author"), model, writer ->
                            CodexRoundProbeTest.runLocal(home.resolve("reader"), model, reader -> {
                                var provider = new CodexResearchProvider(request -> SyntheticDiscussion.bind(
                                        accounts, owner, home.resolve("state"), request.id(), book.rules(),
                                        request.independent() ? reader : writer), room.network);
                                delegate(room, provider, ready, revision, model);
                            }));
                } finally {
                    accounts.disconnect();
                }
            } else {
                delegate(room, new ResponsesResearchProvider(room.advisor, owner, profile), ready, revision, model);
            }
            var ledger = BudgetLog.load(profile).receipts();
            assertEquals(codex ? 2 : 7, ledger.size());
            assertTrue(ledger.stream().allMatch(row -> row.usage().outcome() == ResearchBudget.Outcome.COMPLETED));
            model.verify(StageHistory.read(profile, id, 4, owner.toString(), route));
        } finally {
            http.stop(0);
            if (previous == null) System.clearProperty(NATIVE);
            else System.setProperty(NATIVE, previous);
        }
    }

    private void delegate(ResearchSession room, ResearchProvider provider, ResearchRun ready, String revision,
                          Fixture model) throws Exception {
        var channel = new StudioChannel(room, ready.id(), room.profile, 70, 4, new ResearchRoutes(List.of(provider)));
        try (var pilot = new ResearchPilot(room.notebook, home, room.profile, 1,
                Map.of(4, new ProofStage()), ignored -> {})) {
            var run = pilot.start(ready, 70, revision, new OneTurn(channel))
                    .toCompletableFuture().get(300, TimeUnit.SECONDS);
            assertEquals(7, model.posts.size(), () -> run.status() + " " + run.gaps());
            var last = run.history().getLast();
            assertEquals(ResearchRun.Action.RETRY, last.action());
            assertTrue(last.report().localGaps().stream().anyMatch(gap -> gap.contains(OBJECTION)));
            assertEquals(List.of(StepReport.Check.COMMIT), last.report().receipts().stream()
                    .map(StepReport.Receipt::check).toList());
            assertEquals(run, room.notebook.run(ready.id()).orElseThrow());
        }
    }

    // Forward the desktop's real dispatch and history. Do not grant the next group after the objection.
    private record OneTurn(StudioChannel channel) implements ResearchPilot.Channel {
        @Override public boolean valid() { return channel.valid(); }
        @Override public boolean workspaces() { return channel.workspaces(); }
        @Override public void close() { channel.close(); }
        @Override public StageHistory.Transcript priorContext(int step) throws IOException {
            return channel.priorContext(step);
        }
        @Override public ResearchPilot.Response coordinateProof(UUID request, Message message, String revision,
                                                                Consumer<String> activity)
                throws IOException, InterruptedException {
            return channel.coordinateProof(request, message, revision, activity);
        }
        @Override public String send(UUID request, Message message, boolean search, boolean independent, int step)
                throws IOException, InterruptedException {
            assertTrue(independent);
            assertFalse(search);
            return channel.send(request, message, search, true, step);
        }
        @Override public void remember(int step, UUID request, String revision, String text, String evidence)
                throws IOException {
            channel.remember(step, request, revision, text, evidence);
        }
    }

    private static final class Fixture implements HttpHandler {
        private final List<JsonNode> posts = new CopyOnWriteArrayList<>();

        private static String prompt(JsonNode post) {
            var user = post.required("input").valueStream().filter(i -> "user".equals(i.path("role").asText()))
                    .map(i -> i.required("content")).toList().getLast();
            return user.isTextual() ? user.textValue() : user.required(0).required("text").textValue();
        }

        private static ObjectNode call(int id, String name, Map<String, String> arguments) {
            return JSON.createObjectNode().put("type", "function_call").put("namespace", "research_tools")
                    .put("id", "fc_" + id).put("call_id", "call_" + id).put("status", "completed")
                    .put("name", name).put("arguments", JSON.valueToTree(arguments).toString());
        }

        private static ObjectNode write(int id, String path, String content) {
            return call(id, "write_file", Map.of("path", path, "content", content));
        }

        private static ObjectNode answer(String text) {
            var message = JSON.createObjectNode().put("id", "reply").put("type", "message")
                    .put("role", "assistant").put("status", "completed").put("phase", "final_answer");
            message.putArray("content").addObject().put("type", "output_text").put("text", text);
            return message;
        }

        @Override public void handle(HttpExchange exchange) throws IOException {
            try (exchange) {
                var request = JSON.readTree(exchange.getRequestBody());
                posts.add(request);
                int n = posts.size();
                var item = switch (n) {
                    case 1 -> write(n, PROGRAM, SOURCE);
                    case 2 -> call(n, "run_experiment", Map.of("command", COMMAND, "source_path", PROGRAM));
                    case 3 -> call(n, "run_shell", Map.of("command", "echo ORDINARY_COMMAND"));
                    case 4 -> write(n, "lean/Challenge.lean", HEAD + " sorry\n");
                    case 5 -> write(n, "lean/Solution.lean", HEAD + "\n  rfl\n");
                    case 6 -> answer(REPLY);
                    case 7 -> answer(ProofVerdictTest.reject(prompt(request), "coverage", "UNKNOWN", OBJECTION));
                    default -> null;
                };
                if (item == null) {
                    exchange.sendResponseHeaders(400, -1);
                    return;
                }
                var started = item.deepCopy();
                if (started.has("arguments")) started.put("arguments", "").put("status", "in_progress");
                else started.putArray("content");
                CodexRoundProbeTest.stream(exchange, """
                        data: {"type":"response.created","response":{"id":"resp_%1$d","status":"in_progress"}}

                        data: {"type":"response.output_item.added","output_index":0,"item":%2$s}

                        data: {"type":"response.output_item.done","output_index":0,"item":%3$s}

                        data: {"type":"response.completed","response":{"id":"resp_%1$d","status":"completed","output":[%3$s],"usage":{"input_tokens":11,"output_tokens":7,"total_tokens":18}}}

                        """.formatted(n, started, item));
            }
        }

        private String output(int n) {
            return posts.get(5).path("input").valueStream().filter(i -> "function_call_output".equals(i.path("type").asText()))
                    .filter(i -> ("call_" + n).equals(i.path("call_id").asText()))
                    .map(i -> i.required("output").textValue()).findFirst().orElseThrow();
        }

        void verify(String history) throws Exception {
            assertTrue(output(3).contains("ORDINARY_COMMAND"));
            var post = posts.getLast();
            for (var tool : post.path("tools")) {
                if (com.xenoamess.cyan_potion.laevateinn.codex.CodexRoundProbeTest.interactiveTool(tool)) continue;
                assertEquals("message_user", tool.path("name").asText());
                assertEquals(1, tool.path("tools").size());
                assertEquals("request_user_input", tool.at("/tools/0/name").asText());
            }
            var prompt = prompt(post);
            var packet = JSON.readTree(prompt.substring(prompt.lastIndexOf('\n') + 1));
            assertEquals(REPLY, packet.required("originalReply").asText());
            var execution = packet.required("execution").asText();
            var local = JSON.readTree(execution);
            assertEquals("native", local.required("mode").asText());
            assertEquals(2, local.required("runs").size());
            var experiments = local.required("experiments");
            assertEquals(1, experiments.size());
            var run = experiments.get(0);
            assertEquals(COMMAND, run.required("command").asText());
            assertEquals(PROGRAM, run.required("sourcePath").asText());
            assertEquals(SOURCE, run.required("source").asText());
            assertEquals("exit=0\nSAMPLE_42\n", output(2).replace("\r\n", "\n"));
            assertEquals(output(2), run.required("result").asText());
            assertTrue(history.contains(execution));
            assertTrue(history.contains(OBJECTION));
            for (String text : List.of(history, post.toString())) {
                assertFalse(text.contains("EARLIER_EXPERIMENT"));
                assertFalse(text.contains("ORDINARY_COMMAND"));
            }
        }
    }
}
