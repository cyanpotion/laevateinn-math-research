package com.xenoamess.cyan_potion.laevateinn.provider;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.autopilot.JournalStage;
import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage;
import com.xenoamess.cyan_potion.laevateinn.autopilot.StageReply;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexRoundProbeTest;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.PaperWorkspace;
import com.xenoamess.cyan_potion.laevateinn.researchagent.ResearchAgent;
import com.xenoamess.cyan_potion.laevateinn.researchagent.SyntheticDiscussion;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** Exercise the same search, workspace read and final answer through both coordinator transports. */
@Timeout(120)
final class ResearchSearchParityTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Path RULES = Path.of("math_research_public");
    private static final String TABLE = "docs/research/JOURNAL_POOL.md";
    private static final String PAGE = "https://example.org/authors";
    private static final String POLICY = "https://example.org/fees";
    private static final String UNSOURCED = "https://example.org/unconfirmed";
    private static final String MANUSCRIPT = "Private draft marker. The isolated vertex has degree zero.";
    private static final Duration TIMEOUT = Duration.ofSeconds(40);
    private static final Set<String> TOOLS = Set.of("list_files", "search_files", "read_file", "read_files",
            "write_file", "apply_patch", "run_shell", "exec_command", "write_stdin", "stop_command");

    @TempDir Path root;
    private final RuleLoader rules = new RuleLoader(RULES);
    private Stage.Context survey;

    private static void requireTransport(String route) {
        if (route.equals("CODEX")) assumeTrue(!System.getProperty("laevateinn.codex.executable", "").isBlank());
    }

    @ParameterizedTest
    @CsvSource({"DIRECT,1", "DIRECT,2", "DIRECT,3", "CODEX,1", "CODEX,2", "CODEX,3"})
    void searchPagesSurviveReadingTheApprovedDraft(String route, int step) throws Exception {
        requireTransport(route);
        var fixture = new Fixture(step, false);
        var result = execute(route, fixture);
        assertEquals(fixture.answer, result.text());
        assertEquals(List.of(PAGE, POLICY), result.searchSources());
        assertEquals(2, fixture.posts.size());
        var first = fixture.posts.remove();
        assertEquals(step == 2, first.toString().contains(MANUSCRIPT));
        var followup = fixture.posts.remove();
        assertTrue(followup.path("input").valueStream().anyMatch(item ->
                "call_read".equals(item.path("call_id").asText()) && item.path("output").asText().contains(MANUSCRIPT)));
        assertFalse(followup.toString().contains(root.getFileName().toString()));
        if (step == 2) verifyJournalEvidence(result);
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 2})
    void journalReconnectKeepsOneFullTableAndOneVerifiedWorkspaceRead(int interruptAt) throws Exception {
        var fixture = new Fixture(2, false, interruptAt);
        var result = execute("DIRECT", fixture);
        assertEquals(fixture.answer, result.text());
        assertEquals(List.of(PAGE, POLICY), result.searchSources());
        assertEquals(1, fixture.reads.get());
        // No read until the tool proposal has a terminal event. Never repeat it after a broken answer.
        var readsAtPost = List.copyOf(fixture.readsAtPost);
        assertEquals(interruptAt == 1 ? List.of(0, 0, 1) : List.of(0, 1, 1), readsAtPost);
        var ids = List.copyOf(fixture.ids);
        assertEquals(3, Set.copyOf(ids).size());
        assertEquals(ids.get(interruptAt - 1), fixture.interrupted.get());
        assertEquals(ids.get(interruptAt), fixture.replacement);
        var requests = List.copyOf(fixture.posts);
        assertEquals(3, requests.size());
        String pool = Files.readString(RULES.resolve(TABLE), UTF_8).replaceFirst("^\uFEFF", "").replace("\r\n", "\n");
        String encoded = JSON.writeValueAsString(pool);
        String block = encoded.substring(1, encoded.length() - 1);
        for (int i = 0; i < requests.size(); i++) {
            var post = requests.get(i);
            assertTrue(post.required("instructions").asText().contains("\n--- " + TABLE + " ---\n" + pool + "\n"));
            String wire = post.toString();
            assertTrue(wire.indexOf(block) >= 0);
            assertEquals(wire.indexOf(block), wire.lastIndexOf(block));
            var items = post.required("input").valueStream().toList();
            var calls = items.stream().filter(item -> "call_read".equals(item.path("call_id").asText())).toList();
            if (readsAtPost.get(i) == 0) {
                assertTrue(calls.isEmpty());
                assertEquals("required", post.path("tool_choice").asText());
            } else {
                assertFalse(post.has("tool_choice"));
                assertEquals(List.of("function_call", "function_call_output"),
                        calls.stream().map(item -> item.required("type").asText()).toList());
                assertEquals("read_file", calls.getFirst().required("name").asText());
                assertTrue(calls.getLast().required("output").asText().contains(MANUSCRIPT));
                assertEquals(List.of("ws_hit", "ws_open", "ws_find"), items.stream()
                        .filter(item -> "web_search_call".equals(item.path("type").asText()))
                        .map(item -> item.required("id").asText()).toList());
            }
        }
        var sent = requests.get(interruptAt - 1).required("input").valueStream().toList();
        var resumed = requests.get(interruptAt).required("input").valueStream().toList();
        assertEquals(sent, resumed.subList(0, sent.size()));
        assertEquals(sent.size() + 2, resumed.size());
        String preview = resumed.get(sent.size()).required("content").asText();
        assertTrue(preview.contains(interruptAt == 1 ? UNSOURCED : "半份选刊"));
        verifyJournalEvidence(result);
    }

    @ParameterizedTest
    @CsvSource({"DIRECT", "CODEX"})
    void withdrawingFileAccessBeforeTheToolCallWithholdsTheDraft(String route) throws Exception {
        requireTransport(route);
        var fixture = new Fixture(3, true);
        if (route.equals("DIRECT")) {
            var failure = assertThrows(Advisor.RoundFailure.class, () -> execute(route, fixture));
            assertEquals(Advisor.Delivery.ACCEPTED, failure.delivery());
            assertEquals(1, fixture.posts.size());
        } else {
            var failure = assertThrows(ResearchAgent.RoundFailure.class, () -> execute(route, fixture));
            assertEquals(ResearchAgent.Delivery.ACCEPTED, failure.delivery());
            assertEquals(2, fixture.posts.size());
            assertTrue(fixture.posts.getLast().toString().contains("Research tool unavailable"));
        }
        assertFalse(fixture.live.get());
        for (var post : fixture.posts) assertFalse(post.toString().contains(MANUSCRIPT));
    }

    private ResearchProvider.Result execute(String route, Fixture fixture) throws Exception {
        boolean nativeApp = route.equals("CODEX");
        int step = fixture.step;
        // The journal coordinator gets the approved text in the request. Only writing steps mount a draft.
        if (step == 2) survey = prepareSurvey();
        var paper = new ResearchInstructions.Paper(step == 2 ? survey.id() : "trees",
                step == 2 ? survey.revision() : "edition1", "Trees", "Count edges.",
                step == 2 ? "当前可编辑稿件\n" + MANUSCRIPT : "Read the draft in manuscript/main.tex.", "");
        var round = new ResearchInstructions(rules).prepare(ResearchRun.start(paper.id(), step), paper);
        if (step == 2) assertEquals(survey.run().pending().rulesVersion(), round.rules().digest());
        var message = round.coordinator();
        try (var work = PaperWorkspace.open(Files.createDirectory(root.resolve("work")), message.input(), "",
                fixture.live::get)) {
            if (step != 2) work.restoreManuscript(MANUSCRIPT);
            var tools = work.tools(false);
            if (fixture.interruptAt != 0) {
                var counted = new ResearchTools(tools.definitions(), (name, arguments) -> {
                    fixture.reads.incrementAndGet();
                    return tools.call("call_read", name, arguments);
                });
                return directTurn(fixture, message, counted);
            }
            return nativeApp ? nativeTurn(fixture, message, tools) : directTurn(fixture, message, tools);
        } finally {
            if (!fixture.posts.isEmpty()) verifyRequest(fixture.posts.element(), nativeApp, step, message);
        }
    }

    private static void verifyRequest(JsonNode post, boolean nativeApp, int step, Message message) throws IOException {
        var tools = post.path("tools");
        var web = tools.valueStream().filter(t -> t.path("type").asText().equals("web_search")).toList();
        assertEquals(1, web.size());
        if (nativeApp) assertTrue(web.getFirst().path("external_web_access").asBoolean());
        else assertEquals("required", post.path("tool_choice").asText());
        var workspace = tools.valueStream().filter(t -> "research_tools".equals(t.path("name").asText()))
                .findFirst().orElseThrow();
        assertEquals(TOOLS, workspace.path("tools").valueStream().map(t -> t.path("name").asText())
                .collect(Collectors.toSet()));
        String instructions = nativeApp ? post.path("input").valueStream()
                .filter(m -> m.path("role").asText().equals("developer")).map(m -> m.at("/content/0/text").asText())
                .collect(Collectors.joining("\n")) : post.path("instructions").asText();
        assertTrue(instructions.contains(message.instructions()));
        String table = "\n--- " + TABLE + " ---\n";
        if (step == 2) {
            String pool = Files.readString(RULES.resolve(TABLE), UTF_8).replaceFirst("^\uFEFF", "").replace("\r\n", "\n");
            assertTrue(instructions.contains(table + pool + "\n"));
            assertEquals(instructions.indexOf(table), instructions.lastIndexOf(table));
        }
    }

    private ResearchProvider.Result nativeTurn(Fixture fixture, Message message, ResearchTools tools) throws Exception {
        var accounts = SyntheticAccounts.open(root.resolve("profile"));
        var result = new AtomicReference<ResearchProvider.Result>();
        try {
            var owner = accounts.add("Synthetic");
            accounts.login(owner);
            accounts.select(owner);
            CodexRoundProbeTest.runLocal(root.resolve("native"), accounts.accessToken(owner), true, fixture, server -> {
                var request = UUID.randomUUID();
                try (var agent = SyntheticDiscussion.bind(accounts, owner, root.resolve("state"), request, rules, server, true)) {
                    var turn = agent.executeCoordinatorTurn(request, message, TIMEOUT, tools, () -> {
                        if (!fixture.live.get()) throw new CancellationException();
                    });
                    result.set(new ResearchProvider.Result(turn.text(), turn.searchSources(), turn.inputTokens(), turn.outputTokens()));
                }
            });
        } finally {
            accounts.disconnect();
        }
        return result.get();
    }

    private ResearchProvider.Result directTurn(Fixture fixture, Message message, ResearchTools tools) throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/models", exchange -> {
            try (exchange) {
                byte[] catalog = """
                        {"models":[{"slug":"gpt-5.4","display_name":"Fixture","visibility":"list","supported_reasoning_levels":["high"]}]}
                        """.getBytes(UTF_8);
                exchange.sendResponseHeaders(200, catalog.length);
                exchange.getResponseBody().write(catalog);
            }
        });
        server.createContext("/v1/responses", fixture);
        server.start();
        try (var advisor = SyntheticAdvisor.open(root, root.resolve("profile"), server.getAddress().getPort())) {
            var owner = advisor.addAccount("Synthetic");
            advisor.login(owner);
            advisor.selectAccount(owner);
            var posts = new Advisor.ToolBudget() {
                public int maxRequests() { return 2; }
                public void beforeTool(long in, long out) { assertEquals(11, in); assertEquals(7, out); }
                public Advisor.Reservation next() { return new Advisor.Reservation(UUID.randomUUID(), TIMEOUT); }
            };
            var turn = advisor.executeMeteredRound(owner, message, true, fixture.interruptAt == 0 ? ignored -> {} : fixture,
                    new Advisor.Choice("gpt-5.4", "high"),
                    TIMEOUT, tools, posts);
            return new ResearchProvider.Result(turn.text(), turn.searchSources(), turn.inputTokens(), turn.outputTokens());
        } finally {
            server.stop(0);
        }
    }

    private static String reply(int step) {
        var result = JSON.createObjectNode().put("status", "COMPLETE").put("summary", "本轮已完成。")
                .put("quote", "已完成");
        result.putArray("gaps");
        var data = result.putObject("data");
        if (step != 2) return result.toString();
        var routes = data.putArray("routes");
        var date = LocalDate.now();
        for (String tier : List.of("主投", "冲刺", "备选")) {
            var row = routes.addObject().put("期刊", "Tree Journal " + routes.size()).put("路线", "regular")
                    .put("级别", tier).put("分区体系", "合成分区").put("学科", "图论").put("分区版本", "样本")
                    .put("分区", "三区").put("匹配", "是").put("理由", "该刊曾刊载有限树的计数研究")
                    .put("AI研究", "允许").put("AI写作", "允许").put("AI披露", "要求").put("AI署名", "禁止")
                    .put("AI代投", "禁止").put("名额", "1").put("冷却天数", "0").put("冷却适用", "否")
                    .put("触发条件", "拒稿日").put("开放获取", "否").put("费用", "0").put("币种", "USD")
                    .put("条款支持", "是").put("费用有据", "是").put("可预留", "是")
                    .put("本稿录用区间", "21-39").put("不确定性", "小样本判断");
            for (String field : List.of("分区", "同类成果", "AI研究", "AI写作", "AI披露", "AI署名", "AI代投",
                    "名额", "冷却", "费用", "录用估计")) {
                String url = !field.equals("费用") ? PAGE : tier.equals("备选") ? UNSOURCED : POLICY;
                row.put(field + "来源", url + " | 合成检索依据 " + field + " | " + date + " | " + date.plusDays(7));
            }
        }
        return result.toString();
    }

    private Stage.Context prepareSurvey() throws IOException {
        var profile = root.resolve("journal");
        var book = new Notebook(Path.of("."), profile, profile.resolve("collection"));
        var id = book.start(book.topics().add("Trees", "Count edges.").id(), "stable").id();
        book.store().saveDraft(id, MANUSCRIPT, null);
        var revision = Stage.revisionOf(book, id);
        var policy = rules.snapshot(2, RuleLoader.Role.COORDINATOR);
        var run = book.saveRun(id, ResearchRun.start(id, 2).dispatch(revision, policy.digest()));
        return new Stage.Context(book, Path.of("."), profile, run, 1, 70, revision);
    }

    private void verifyJournalEvidence(ResearchProvider.Result result) throws Exception {
        var reply = StageReply.parse(result.text());
        var answer = new Stage.Answer(reply.data(), "survey", true, Instant.now(), Instant.now(), false,
                reply.meaning(), result.searchSources());
        var checked = new JournalStage().apply(survey, answer, null);
        assertTrue(checked.gaps().isEmpty(), checked.gaps()::toString);
        var bytes = survey.notebook().store().readCommittedEvidence(survey.id(), "research/journal/search-sources.md",
                1 << 20).orElseThrow();
        String report = new String(bytes, UTF_8);
        assertTrue(report.contains("共 33 栏，其中 32 栏的网址在清单中，另有 1 栏需补核"), report);
    }

    private static final class Fixture implements HttpHandler, ResponseActivity {
        final AtomicBoolean live = new AtomicBoolean(true);
        final ConcurrentLinkedDeque<JsonNode> posts = new ConcurrentLinkedDeque<>();
        final int step;
        final String answer;
        final boolean withdraw;
        final int interruptAt;
        final AtomicInteger reads = new AtomicInteger();
        final ConcurrentLinkedDeque<Integer> readsAtPost = new ConcurrentLinkedDeque<>();
        final ConcurrentLinkedDeque<UUID> ids = new ConcurrentLinkedDeque<>();
        final AtomicReference<UUID> interrupted = new AtomicReference<>();
        final UUID replacement = UUID.randomUUID();

        Fixture(int step, boolean withdraw) {
            this(step, withdraw, 0);
        }

        Fixture(int step, boolean withdraw, int interruptAt) {
            this.step = step;
            this.withdraw = withdraw;
            this.interruptAt = interruptAt;
            this.answer = reply(step);
        }

        @Override public void accept(String preview) { }
        @Override public void activity(Phase phase) { }
        @Override public boolean stageReply() { return true; }
        @Override public UUID beforeReconnect(UUID current, boolean accepted) {
            assertTrue(accepted);
            assertTrue(interrupted.compareAndSet(null, current));
            return replacement;
        }

        @Override public void handle(HttpExchange exchange) throws IOException {
            try (exchange) {
                posts.add(JSON.readTree(exchange.getRequestBody()));
                if (interruptAt != 0) {
                    ids.add(UUID.fromString(exchange.getRequestHeaders().getFirst("X-Client-Request-Id")));
                    readsAtPost.add(reads.get());
                }
                if (withdraw) live.set(false);
                var output = new ArrayList<Map<String, ?>>();
                if (posts.size() == 1 || interruptAt == 1 && posts.size() == 2) {
                    output.add(Map.of("id", "ws_hit", "type", "web_search_call", "status", "completed",
                            "action", Map.of("type", "search", "query", "tree journals",
                                    "sources", List.of(Map.of("type", "url", "url", PAGE)))));
                    output.add(Map.of("id", "ws_open", "type", "web_search_call", "status", "completed",
                            "action", Map.of("type", "open_page", "url", PAGE)));
                    output.add(Map.of("id", "ws_find", "type", "web_search_call", "status", "completed",
                            "action", Map.of("type", "find_in_page", "url", POLICY, "pattern", "fee")));
                    output.add(Map.of("id", "fc_read", "type", "function_call", "status", "completed",
                            "namespace", "research_tools", "name", "read_file", "call_id", "call_read",
                            "arguments", "{\"path\":\"%s\",\"offset\":null,\"length\":null}"
                                    .formatted(step == 2 ? "request.txt" : "manuscript/main.tex")));
                } else {
                    output.add(Map.of("id", "msg", "type", "message", "role", "assistant", "status", "completed",
                            "phase", "final_answer", "content", List.of(Map.of("type", "output_text", "text", answer))));
                }
                var sse = new StringBuilder();
                String id = "resp_" + posts.size();
                event(sse, Map.of("type", "response.created", "response", Map.of("id", id, "status", "in_progress")));
                if (posts.size() == interruptAt) {
                    if (interruptAt == 1) {
                        // Unconfirmed search material can guide recovery but cannot count as journal evidence.
                        event(sse, Map.of("type", "response.output_item.done", "output_index", 0, "item",
                                Map.of("type", "web_search_call", "id", "ws_hint", "status", "completed",
                                        "action", Map.of("type", "open_page", "url", UNSOURCED))));
                        event(sse, Map.of("type", "response.output_item.done", "output_index", 1, "item", output.getLast()));
                    } else {
                        event(sse, Map.of("type", "response.output_text.delta", "delta", "半份选刊"));
                    }
                    CodexRoundProbeTest.stream(exchange, sse.toString());
                    return;
                }
                for (int i = 0; i < output.size(); i++) {
                    event(sse, Map.of("type", "response.output_item.done", "output_index", i, "item", output.get(i)));
                }
                event(sse, Map.of("type", "response.completed", "response", Map.of("id", id, "status", "completed",
                        "output", output, "usage", Map.of("input_tokens", 11, "output_tokens", 7, "total_tokens", 18))));
                CodexRoundProbeTest.stream(exchange, sse.toString());
            }
        }

        private static void event(StringBuilder stream, Map<String, ?> frame) throws IOException {
            stream.append("data: ").append(JSON.writeValueAsString(frame)).append("\n\n");
        }
    }
}
