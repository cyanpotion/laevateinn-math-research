package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.node.BooleanNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.xenoamess.cyan_potion.laevateinn.accounts.ChatGptAccounts;
import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot.Delivery;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot.Unavailable;
import com.xenoamess.cyan_potion.laevateinn.budget.BudgetLog;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Outcome;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexAppServer;
import com.xenoamess.cyan_potion.laevateinn.codex.SyntheticCodexPipe;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.network.NetworkProxy;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchProvider.Capability;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchProvider.Control;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchProvider.Request;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchProvider.Result;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchProvider.WebSearch;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchRoutes;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchTools;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.PaperWorkspace;
import com.xenoamess.cyan_potion.laevateinn.researchagent.IdleWriterProbe;
import com.xenoamess.cyan_potion.laevateinn.researchagent.ResearchAgent;
import com.xenoamess.cyan_potion.laevateinn.researchagent.SyntheticCodexCheck;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(30)
class CodexResearchProviderTest {
    @TempDir Path home;
    private final SyntheticCodexCheck server = new SyntheticCodexCheck();
    private final CountDownLatch running = new CountDownLatch(1);
    private final Control control = new Control(() -> true, () -> Duration.ofMinutes(1));
    private CodexResearchProvider.Binding binding;
    private CodexResearchProvider provider;
    private ChatGptAccounts accounts;
    private int bindings;

    @BeforeEach void open() throws Exception {
        accounts = SyntheticAccounts.open(home);
        var owner = accounts.add("甲");
        accounts.login(owner);
        accounts.select(owner);
        binding = request -> {
            bindings++;
            var agent = server.bindRequest(accounts, owner, home.resolve("unused"), home.resolve("state"), request.id(),
                    new RuleLoader(home), request.model(), request.effort(), request.search(), ignored -> {});
            agent.observeWindows(windows -> running.countDown());
            return agent;
        };
        provider = new CodexResearchProvider(binding, new NetworkProxy(home));
    }

    private static Request request(boolean search, boolean independent) {
        return new Request(UUID.randomUUID(), new Message("role", "approved"), "chosen", "high", search, independent);
    }

    private static ResearchTools tools(AtomicInteger calls) {
        return tools((name, arguments) -> {
            calls.incrementAndGet();
            return "checked " + arguments.path("section").asInt();
        });
    }

    private static ResearchTools tools(ResearchTools.Handler handler) {
        var schema = JsonNodeFactory.instance.objectNode().put("type", "object");
        var definition = new ResearchTools.Definition("check_draft", "Check approved draft", schema);
        return new ResearchTools(List.of(definition), handler);
    }

    private static Request coordinator(String input) {
        return new Request(UUID.randomUUID(), new Message("rules-" + input, input), "chosen", "high",
                false, false, tools(new AtomicInteger()), true);
    }

    private static String secondTurn(String answer) {
        return """
                {"id":3,"result":{"turn":{"id":"B"}}}
                """ + completed(answer, "B", 2);
    }

    @Test void researchDeskReceivesPublicWriterEventsAndOnlyWebCountsForTheBlindReview() throws Exception {
        server.events = """
                {"method":"item/completed","params":{"threadId":"T","turnId":"B","item":{"type":"agentMessage","phase":"commentary","text":"foreign"}}}
                {"method":"item/agentMessage/delta","params":{"threadId":"T","turnId":"A","delta":"private fragment"}}
                {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","phase":"commentary","text":"先查树的边数。"}}}
                {"method":"item/started","params":{"threadId":"T","turnId":"A","item":{"type":"webSearch","id":"s","action":{"type":"search","query":"tree edges"}}}}
                {"method":"rawResponseItem/completed","params":{"threadId":"T","turnId":"A","item":{"type":"web_search_call","id":"s","status":"completed","action":{"type":"search","query":"private raw query"}}}}
                {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"webSearch","id":"s","action":{"type":"search","queries":["tree edges","me@example.org"]}}}}
                {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"reasoning","id":"r","summary":["检查边界条件"],"content":["private reasoning"]}}}
                {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","phase":"commentary","text":"草稿 {\\"draft\\":\\"private manuscript\\"}"}}}
                {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","phase":"commentary","text":"api_key=secret_credential"}}}
                {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","phase":"commentary","text":"\\\\author{Someone}"}}}
                {"method":"item/started","params":{"threadId":"T","turnId":"A","item":{"type":"webSearch","id":"p"}}}
                {"method":"rawResponseItem/completed","params":{"threadId":"T","turnId":"A","item":{"type":"web_search_call","id":"p","status":"completed","action":{"type":"open_page","url":"https://example.org/page"}}}}
                {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"webSearch","id":"p","action":{"type":"openPage","url":"https://example.org/page"}}}}
                """;
        var advisor = SyntheticAdvisor.remembered(home, home, 0);
        try (var room = new ResearchSession(home, home, false, advisor)) {
            room.accounts.refresh.close();
            assertTrue(advisor.followPriority());
            advisor.seedModels(advisor.profiles().getFirst(), List.of(new Model("chosen", "Test", List.of("high"))));
            advisor.select("chosen", "high");
            var routes = new ResearchRoutes(List.of(new CodexResearchProvider(binding, room.network, true)));
            try (var channel = new StudioChannel(room, "trees", home, 70, 5, routes)) {
                assertEquals(advisor.profiles().getFirst().id(), channel.ownerId());
                var events = new ArrayList<String>();
                var opened = new CountDownLatch(1);
                channel.onDeskActivity((step, event) -> {
                    events.add(step + " " + event);
                    if (event.startsWith("打开网页")) opened.countDown();
                });
                var message = new Message("Check the proof", "private manuscript");
                var pending = new FutureTask<>(() -> channel.sendObserved(UUID.randomUUID(), message, true, false, 6));
                Thread.startVirtualThread(pending);
                assertTrue(opened.await(10, TimeUnit.SECONDS));
                assertFalse(pending.isDone());
                server.pipe.send(completed("private proposal"));
                var reply = pending.get(10, TimeUnit.SECONDS);
                assertEquals("private proposal", reply.text());
                assertEquals(List.of("https://example.org/page"), reply.searchSources());
                server.events = server.events.replace("tree edges", "reviewer query")
                        .replace("先查树的边数。", "reviewer message") + completed("blind opinion");
                assertEquals("blind opinion", channel.sendObserved(UUID.randomUUID(), message, true, true, 6).text());
                assertEquals(List.of("6 进度说明 · 先查树的边数。", "6 检索 · tree edges", "6 网页工具 · 等待结果",
                        "6 网页工具 · 已返回", "6 公开摘要 · 检查边界条件", "6 进度说明 · 已隐藏稿件或结构化数据。",
                        "6 进度说明 · 已隐藏可能含有私人信息的内容。", "6 进度说明 · 已隐藏可能含有私人信息的内容。",
                        "6 网页工具 · 等待结果", "6 打开网页 · https://example.org/page", "6 网页工具 · 已返回",
                        "6 独立复核 · 已完成 1 次网页操作", "6 独立复核 · 已完成 2 次网页操作"),
                        withoutDurations(events, 2));
            }
        }
    }

    @ParameterizedTest @ValueSource(ints = {10, 21})
    void blindProgressCombinesWebCallsWithoutPublishingTheSearches(int count) throws Exception {
        var stream = new StringBuilder();
        for (int i = 0; i < count; i++) {
            stream.append("""
                    {"method":"item/started","params":{"threadId":"T","turnId":"A","item":{"type":"webSearch","id":"s%1$d","action":{"type":"search","query":"tree edges"}}}}
                    {"method":"rawResponseItem/completed","params":{"threadId":"T","turnId":"A","item":{"type":"web_search_call","id":"s%1$d","status":"completed","action":{"type":"search","query":"private raw query"}}}}
                    {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"webSearch","id":"s%1$d","action":{"type":"search","queries":["tree edges","me@example.org"]}}}}
                    """.formatted(i));
        }
        server.events = stream + completed("blind result");
        var events = new ArrayList<String>();
        var review = new Request(UUID.randomUUID(), new Message("role", "approved"), "chosen", "high",
                true, true, null, true);
        try (var search = new CodexResearchProvider(binding, new NetworkProxy(home), true);
             var session = search.open(review)) {
            assertEquals("blind result", session.execute(control, events::add).text());
        }
        var totals = count == 10 ? List.of(1, 10) : List.of(1, 10, 20, 21);
        assertEquals(totals.stream().map(n -> "独立复核 · 已完成 " + n + " 次网页操作").toList(), events);
    }

    @Test void writerCombinesPublicStreamsWithTheFinalSnapshotOnlyOnce() throws Exception {
        server.events = """
                {"method":"item/reasoning/summaryTextDelta","params":{"threadId":"T","turnId":"A","itemId":"r","summaryIndex":0,"delta":"核对"}}
                {"method":"item/reasoning/summaryTextDelta","params":{"threadId":"T","turnId":"A","itemId":"r","summaryIndex":0,"delta":"定义。"}}
                {"method":"item/reasoning/summaryPartAdded","params":{"threadId":"T","turnId":"A","itemId":"r","summaryIndex":1}}
                {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"reasoning","id":"r","summary":["核对定义。","列出例子。"],"content":["private reasoning"]}}}
                {"method":"item/started","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"c","phase":"commentary"}}}
                {"method":"item/agentMessage/delta","params":{"threadId":"T","turnId":"A","itemId":"c","delta":"排除"}}
                {"method":"item/agentMessage/delta","params":{"threadId":"T","turnId":"A","itemId":"c","delta":"重边。"}}
                {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"c"}}}
                {"method":"item/started","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"p","phase":"partial_answer"}}}
                {"method":"item/agentMessage/delta","params":{"threadId":"T","turnId":"A","itemId":"p","delta":"unconfirmed"}}
                {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"p","text":"找到一个反例。"}}}
                {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"p","phase":"partial_answer","text":"duplicate"}}}
                {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"u","phase":null,"text":"检查最后一步。"}}}
                """ + completed("private proposal").replace("\"items\":[]", """
                "items":[{"type":"reasoning","id":"r","summary":["duplicate"]},
                {"type":"agentMessage","id":"c","phase":"commentary","text":"duplicate"},
                {"type":"agentMessage","id":"s","phase":"commentary","text":"确认边界。"},
                {"type":"reasoning","id":"rs","summary":["核对完毕。"],"content":["private"]}]""".replace("\n", ""));
        var events = new ArrayList<String>();
        try (var session = provider.open(coordinator("work"))) {
            assertEquals("private proposal", session.execute(control, events::add).text());
        }
        assertEquals(List.of("公开摘要 · 核对定义。", "公开摘要 · 列出例子。", "进度说明 · 排除重边。",
                "进度说明 · 找到一个反例。", "进度说明 · 检查最后一步。", "进度说明 · 确认边界。", "公开摘要 · 核对完毕。"), events);
    }

    @Test void writerDoesNotPublishStaleModeratedOrStructuredFragments() throws Exception {
        server.events = """
                {"method":"item/started","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"old","phase":"commentary"}}}
                {"method":"item/agentMessage/delta","params":{"threadId":"T","turnId":"A","itemId":"old","delta":"unfinished"}}
                {"method":"item/reasoning/summaryTextDelta","params":{"threadId":"T","turnId":"A","itemId":"r","summaryIndex":0,"delta":"stale"}}
                {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"draft","text":"previous proposal"}}}
                {"method":"error","params":{"threadId":"T","turnId":"A","willRetry":true,"error":{"message":"private"}}}
                {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"old","phase":"commentary","text":"stale"}}}
                {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"reasoning","id":"r","summary":["old"]}}}
                {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"reasoning","id":"h1","summary":["hidden summary"],"moderation":{"display":{"mode":"hide"}}}}}
                {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"h","phase":"commentary","text":"hidden","moderation":{"display":{"mode":"hide"}}}}}
                {"method":"item/started","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"b","phase":"partial_answer","moderation":{"display":{"mode":"block"}}}}}
                {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"b","phase":"partial_answer","text":"blocked"}}}
                {"method":"item/started","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"a","phase":"final_answer"}}}
                {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"a","phase":"commentary","text":"conflict"}}}
                {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"x","phase":"partial_answer","text":"invalid","status":"incomplete"}}}
                {"method":"item/started","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"p","phase":"partial_answer"}}}
                {"method":"item/agentMessage/delta","params":{"threadId":"T","turnId":"A","itemId":"p","delta":"{\\"draft\\":"}}
                {"method":"item/agentMessage/delta","params":{"threadId":"T","turnId":"A","itemId":"p","delta":"\\"secret manuscript\\"}"}}
                {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"p"}}}
                {"method":"item/reasoning/textDelta","params":{"threadId":"T","turnId":"A","itemId":"rr","delta":"private reasoning"}}
                {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"reasoning","id":"rr","summary":[],"content":["private"]}}}
                """ + completed("private proposal");
        var events = new ArrayList<String>();
        try (var session = provider.open(coordinator("work"))) {
            assertEquals("private proposal", session.execute(control, events::add).text());
        }
        assertEquals(List.of("原版 Codex 正在同轮接续。", "进度说明 · 已隐藏稿件或结构化数据。"), events);
    }

    @Test void theLastUnphasedProposalStaysPrivateEvenWhenRepeatedInTheTurnSummary() throws Exception {
        server.events = completed("private proposal").replace("\"phase\":\"final_answer\",", "")
                .replace("\"items\":[]", "\"items\":[{\"type\":\"agentMessage\",\"id\":\"m\",\"text\":\"private proposal\"}]");
        var events = new ArrayList<String>();
        try (var session = provider.open(coordinator("work"))) {
            assertEquals("private proposal", session.execute(control, events::add).text());
        }
        assertTrue(events.isEmpty());
    }

    private static List<String> withoutDurations(List<String> events, int expected) {
        var cleaned = events.stream().map(text -> text.replaceFirst(" · 耗时 [0-9]+ 毫秒$", "")).toList();
        assertEquals(expected, events.stream().filter(text -> text.contains(" · 耗时 ")).count());
        return cleaned;
    }

    @Test void coordinatorReportsToolOutcomesInOrderWithoutArgumentsOutputOrPreviousListener() throws Exception {
        var schema = JsonNodeFactory.instance.objectNode().put("type", "object");
        var definitions = List.of(new ResearchTools.Definition("run_shell", "Run", schema),
                new ResearchTools.Definition("read_file", "Read", schema));
        var calls = new AtomicInteger();
        var tools = new ResearchTools(definitions, (name, args) -> {
            calls.incrementAndGet();
            return name.equals("run_shell") ? "exit=2\nprivate diagnostics" : "private file";
        });
        var message = new Message("role", "private manuscript");
        var first = new Request(UUID.randomUUID(), message, "chosen", "high", false, false, tools, true);
        var next = new Request(UUID.randomUUID(), message, "chosen", "high", false, false, tools, true);
        server.events = """
                {"id":20,"method":"item/tool/call","params":{"threadId":"T","turnId":"A","callId":"r1","namespace":"research_tools","tool":"read_file","arguments":{"path":"manuscript/main.tex"}}}
                {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","phase":"commentary","text":"正在验证。"}}}
                {"id":21,"method":"item/tool/call","params":{"threadId":"T","turnId":"A","callId":"r2","namespace":"research_tools","tool":"run_shell","arguments":{"command":"private command"}}}
                {"id":22,"method":"item/tool/call","params":{"threadId":"T","turnId":"A","callId":"r3","namespace":"research_tools","tool":"read_file","arguments":{"path":"private-file.txt"}}}
                """ + completed("private reply");
        var events = new ArrayList<String>();
        try (var paper = new CodexResearchProvider(binding, new NetworkProxy(home), false, true);
             var session = paper.open(first)) {
            assertEquals(new Result("private reply", List.of(), 4, 2), session.execute(control, event -> {
                events.add(event);
                if (events.size() == 1) throw new IllegalStateException("display unavailable");
            }));
            assertEquals(3, calls.get());
            server.pipe.send("""
                    {"id":3,"result":{"turn":{"id":"B"}}}
                    {"method":"item/completed","params":{"threadId":"T","turnId":"B","item":{"type":"agentMessage","phase":"commentary","text":"第二轮。"}}}
                    """ + completed("next reply", "B", 2));
            try (var followUp = paper.open(next)) {
                var separate = new ArrayList<String>();
                assertEquals("next reply", followUp.execute(control, separate::add).text());
                assertEquals(List.of("进度说明 · 第二轮。"), separate);
            }
            assertEquals(1, bindings);
            String read = "工作区 · 读取文件 manuscript/main.tex · ";
            String run = "工作区 · 运行命令 · 输入 15 字符（工作内容已隐藏） · ";
            String other = "工作区 · 读取文件（自定义路径已隐藏） · ";
            assertEquals(List.of(read + "等待结果", read + "已返回 12 字符", "进度说明 · 正在验证。",
                    run + "等待结果", run + "退出码 2", other + "等待结果", other + "已返回 12 字符"),
                    withoutDurations(events, 3));
        }
    }

    @Test void acknowledgedFollowUpUsesTheCurrentRequestNotTheFirstWriterOrAnUnsentClaim() throws Exception {
        var thread = UUID.randomUUID();
        var turn = UUID.randomUUID();
        var processTurn = UUID.randomUUID().toString();
        var process = new SyntheticCodexCheck(thread.toString(), processTurn);
        var first = coordinator("first");
        var next = coordinator("next");
        var mapped = new ArrayList<List<UUID>>();
        var state = new CodexResearchProvider.State() {
            @Override public Path directory() { return home.resolve("state"); }
            @Override public void followUp(UUID start, UUID request, UUID nativeThread, UUID nativeTurn) {
                mapped.add(List.of(start, request, nativeThread, nativeTurn));
            }
        };
        var owner = accounts.add("续写");
        accounts.login(owner);
        accounts.select(owner);
        var paper = new CodexResearchProvider(request -> process.bindRequest(accounts, owner, home.resolve("unused"),
                state.directory(), request.id(), new RuleLoader(home), request.model(), request.effort(),
                request.search(), ignored -> {}), new NetworkProxy(home), true, true, state);
        process.events = completed("first answer", processTurn, 1).replace("\"T\"", "\"" + thread + "\"");
        try (paper; var initial = paper.open(first)) {
            assertEquals("first answer", initial.execute(control).text());
            assertTrue(mapped.isEmpty());
            process.pipe.send(secondTurn("second answer").replace("\"T\"", "\"" + thread + "\"")
                    .replace("\"B\"", "\"" + turn + "\""));
            try (var session = paper.open(next)) {
                assertEquals("second answer", session.execute(control).text());
            }
            try (var refused = paper.open(coordinator("not sent"))) {
                assertThrows(Unavailable.class, () -> refused.execute(new Control(() -> false, control.remaining())));
            }
            assertEquals(List.of(List.of(first.id(), next.id(), thread, turn)), mapped);
        }
    }

    @Test void onlyThePaperCoordinatorRetainsItsThreadAcrossABlindReview() throws Exception {
        var archived = new ArrayList<UUID>();
        var blind = request(false, true);
        var paper = new CodexResearchProvider(binding, new NetworkProxy(home), true, true,
                new CodexResearchProvider.State() {
                    @Override public Path directory() { return home.resolve("state"); }
                    @Override public void archive(UUID firstRequest) { archived.add(firstRequest); }
                });
        var routes = new ResearchRoutes(List.of(paper));
        var first = coordinator("first");
        var next = coordinator("next");
        server.events = completed("first answer");
        try (routes; var session = routes.open(first)) {
            assertEquals(new Result("first answer", List.of(), 4, 2), session.session().execute(control));
            var original = server.pipe;
            assertTrue(original.isAlive());
            assertEquals(BooleanNode.FALSE, original.sent(0).at("/params/ephemeral"));
            assertTrue(original.sent(0).at("/params/dynamicTools").isArray());
            server.events = completed("blind opinion");
            try (var review = routes.open(blind)) {
                assertFalse(review.steerable());
                assertEquals("blind opinion", review.session().execute(control).text());
                assertNotSame(original, server.pipe);
                assertFalse(server.pipe.sent(0).path("params").has("dynamicTools"));
                assertFalse(server.pipe.sent(1).path("params").has("collaborationMode"));
                assertEquals("approved", server.pipe.sent(1).at("/params/input/0/text").asText());
            }
            assertFalse(server.pipe.isAlive());
            assertTrue(original.isAlive());
            original.send(secondTurn("second answer"));
            var budgetChecks = new AtomicInteger();
            try (var followUp = routes.open(next)) {
                var refreshed = new Control(() -> budgetChecks.incrementAndGet() > 0, control.remaining());
                assertEquals(new Result("second answer", List.of(), 4, 2), followUp.session().execute(refreshed));
            }
            assertTrue(budgetChecks.get() >= 2);
            assertEquals(List.of(first.id(), blind.id(), first.id()), archived);
            assertEquals(2, bindings);
            assertEquals("turn/start", original.sent(2).path("method").textValue());
            assertEquals("T", original.sent(2).at("/params/threadId").textValue());
            assertEquals("rules-next", original.sent(2).at("/params/collaborationMode/settings/developer_instructions").textValue());
            assertEquals("next", original.sent(2).at("/params/input/0/text").textValue());
            assertTrue(Files.isDirectory(home.resolve("state").resolve(first.id().toString())));
            assertTrue(Files.isDirectory(home.resolve("state").resolve(next.id().toString())));
            assertTrue(original.isAlive());
            routes.close();
            assertFalse(original.isAlive());
            assertThrows(Unavailable.class, () -> routes.open(coordinator("late")));
            assertThrows(Unavailable.class, () -> paper.open(coordinator("late")));
        }
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void onlyAnExpiredIdleWriterNeedsAFreshProcessForTheNextApprovedTurn(boolean expired) throws Exception {
        var owner = accounts.profiles().getFirst().id();
        long grant = accounts.selectedGrantRevision();
        var approval = new Control(() -> accounts.selectedGrantRevision() == grant, control.remaining());
        var first = coordinator("Draft lemma 3");
        var next = coordinator("Current draft: lemma 3\nReview: prove the missing implication");
        var originalToken = new AtomicBoolean(true);
        var pipes = new ArrayList<SyntheticCodexPipe>();
        try (var paper = new CodexResearchProvider(request -> {
            boolean initial = pipes.isEmpty();
            assertEquals(initial ? first.id() : next.id(), request.id());
            if (!initial) assertFalse(pipes.getFirst().isAlive());
            var pipe = new SyntheticCodexPipe();
            pipes.add(pipe);
            return IdleWriterProbe.bind(home, accounts, owner, request, pipe, completed(initial ? "draft" : "revision"),
                    initial ? originalToken::get : () -> true);
        }, new NetworkProxy(home), true, true)) {
            try (var turn = paper.open(first)) {
                assertEquals("draft", turn.execute(approval).text());
            }
            var original = pipes.getFirst();
            assertTrue(original.isAlive());
            assertEquals(first.message().input(), original.sent(1).at("/params/input/0/text").textValue());
            originalToken.set(!expired);
            original.send(secondTurn(expired ? "stale" : "revision"));
            try (var turn = paper.open(next)) {
                assertEquals(new Result("revision", List.of(), 4, 2), turn.execute(approval));
            }
            assertEquals(!expired, original.isAlive());
            if (expired) assertThrows(IndexOutOfBoundsException.class, () -> original.sent(2));
            var current = pipes.getLast();
            assertTrue(current.isAlive());
            assertEquals("thread/start", current.sent(0).path("method").textValue());
            int index = expired ? 1 : 2;
            var frame = current.sent(index);
            assertEquals("turn/start", frame.path("method").textValue());
            assertEquals(next.message().instructions(),
                    frame.at("/params/collaborationMode/settings/developer_instructions").textValue());
            assertEquals(next.message().input(), frame.at("/params/input/0/text").textValue());
            // The first request's claim must survive even a change of native process.
            try (var replay = paper.open(first)) {
                var refusal = assertThrows(Unavailable.class, () -> replay.execute(approval));
                assertEquals(Delivery.UNKNOWN, refusal.delivery());
            }
            assertEquals(expired ? 2 : 1, pipes.size());
            assertThrows(IndexOutOfBoundsException.class, () -> current.sent(index + 1));
        }
        assertFalse(pipes.getLast().isAlive());
    }

    @Test void paperDelegationsWithMatchingNativeIdsKeepTheirOwnThreads() throws Exception {
        var network = new NetworkProxy(home);
        try (var first = new CodexResearchProvider(binding, network, true, true);
             var other = new CodexResearchProvider(binding, network, true, true)) {
            server.events = completed("one");
            try (var session = first.open(coordinator("first paper"))) {
                assertEquals("one", session.execute(control).text());
            }
            var original = server.pipe;
            server.events = completed("two");
            try (var session = other.open(coordinator("second paper"))) {
                assertEquals("two", session.execute(control).text());
            }
            assertNotSame(original, server.pipe);
            assertEquals("thread/start", server.pipe.sent(0).path("method").textValue());
            assertFalse(server.pipe.sent(1).toString().contains("first paper"));
            original.send(secondTurn("one again"));
            try (var session = first.open(coordinator("resume first"))) {
                assertEquals("one again", session.execute(control).text());
            }
            assertEquals("resume first", original.sent(2).at("/params/input/0/text").textValue());
            assertThrows(IndexOutOfBoundsException.class, () -> server.pipe.sent(2));
            assertEquals(2, bindings);
        }
    }

    @Test void repeatedNativeTurnIdCannotActivateTheNextWorkspace() throws Exception {
        server.events = completed("first") + secondTurn("second") + """
                {"id":4,"result":{"turn":{"id":"A"}}}
                {"id":20,"method":"item/tool/call","params":{"threadId":"T","turnId":"A","callId":"late",\
                "namespace":"research_tools","tool":"check_draft","arguments":{"section":2}}}
                """ + completed("stale");
        var calls = new AtomicInteger();
        var request = new Request(UUID.randomUUID(), new Message("rules", "third"), "chosen", "high",
                false, false, tools(calls), true);
        try (var paper = new CodexResearchProvider(binding, new NetworkProxy(home), true, true)) {
            for (var input : List.of("first", "second")) {
                try (var turn = paper.open(coordinator(input))) {
                    assertEquals(input, turn.execute(control).text());
                }
            }
            try (var turn = paper.open(request)) {
                var failure = assertThrows(Unavailable.class, () -> turn.execute(control));
                assertEquals(Delivery.UNKNOWN, failure.delivery());
                assertEquals(Unavailable.Issue.PROTOCOL, failure.issue());
            }
            assertEquals(0, calls.get());
            assertEquals(1, bindings);
            assertFalse(server.pipe.isAlive());
            assertThrows(IndexOutOfBoundsException.class, () -> server.pipe.sent(4));
        }
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void reportCoordinatorFailureExactlyOnceEvenAfterAnEarlierSuccess(boolean retained) throws Exception {
        var observations = new java.util.ArrayList<ResearchAgent.FailureDiagnostic>();
        var event = """
                {"method":"turn/completed","params":{"threadId":"T","turn":{"id":"%s","status":"failed","items":[],\
                "error":{"message":"private material","codexErrorInfo":"internalServerError"}}}}
                """.formatted(retained ? "B" : "A");
        server.events = retained ? completed("accepted") : event;
        try (var paper = new CodexResearchProvider(request -> {
            var agent = binding.bind(request);
            agent.observeFailures((delivery, diagnostic) -> {
                assertEquals(ResearchAgent.Delivery.UNKNOWN, delivery);
                observations.add(diagnostic);
                throw new IllegalStateException("private observer error");
            });
            return agent;
        }, new NetworkProxy(home), true, true)) {
            if (retained) {
                try (var first = paper.open(coordinator("initial"))) {
                    first.execute(control);
                    assertTrue(observations.isEmpty());
                }
                server.pipe.send("""
                        {"id":3,"result":{"turn":{"id":"B"}}}
                        """ + event);
            }
            try (var session = paper.open(coordinator("final"))) {
                var failure = assertThrows(Unavailable.class, () -> session.execute(control));
                assertEquals(Delivery.UNKNOWN, failure.delivery());
                assertEquals(Unavailable.Issue.SERVICE, failure.issue());
                assertFalse(failure.getMessage().contains("private"));
            }
        }
        assertEquals(1, bindings);
        assertEquals(1, observations.size());
        var info = assertInstanceOf(ResearchAgent.FailureDiagnostic.Turn.class, observations.getFirst());
        assertEquals("TEMPORARY", info.kind().name());
        assertFalse(info.toString().contains("private"));
    }

    @ParameterizedTest @ValueSource(strings = {"revoke", "budget", "network", "duplicate", "failed"})
    void theNextPaperTurnCannotBypassItsOwnGrantOrClaim(String stop) throws Exception {
        var network = new NetworkProxy(home);
        var first = coordinator("first");
        server.events = completed("accepted");
        try (var paper = new CodexResearchProvider(binding, network, true, true);
             var session = paper.open(first)) {
            session.execute(control);
            var original = server.pipe;
            if (stop.equals("network")) network.save("直连");
            if (stop.equals("failed")) original.send("""
                    {"id":3,"result":{"turn":{"id":"B"}}}
                    {"method":"turn/completed","params":{"threadId":"T","turn":{"id":"B","status":"failed","items":[]}}}
                    """);
            var approval = new Control(() -> !stop.equals("revoke"),
                    () -> stop.equals("budget") ? Duration.ZERO : Duration.ofMinutes(1));
            try (var followUp = paper.open(stop.equals("duplicate") ? first : coordinator("next"))) {
                var failure = assertThrows(Unavailable.class, () -> followUp.execute(approval));
                assertEquals(stop.equals("duplicate") || stop.equals("failed") ? Delivery.UNKNOWN : Delivery.REJECTED,
                        failure.delivery());
                assertEquals(stop.equals("budget"), failure.budgetLimited());
            }
            assertFalse(original.isAlive());
            assertThrows(IndexOutOfBoundsException.class, () -> original.sent(stop.equals("failed") ? 3 : 2));
            assertEquals(1, bindings);
        }
    }

    @Test void lateSteerFromThePreviousRequestCannotReachTheCurrentWorkspace() throws Exception {
        var current = new AtomicReference<ResearchAgent>();
        var first = coordinator("first");
        var next = coordinator("second");
        server.events = completed("accepted");
        try (var paper = new CodexResearchProvider(request -> {
            var agent = binding.bind(request);
            current.set(agent);
            return agent;
        }, new NetworkProxy(home), true, true);
             var prior = paper.open(first); var active = paper.open(next)) {
            prior.execute(control);
            server.pipe.send("""
                    {"id":3,"result":{"turn":{"id":"B"}}}
                    {"method":"item/started","params":{"threadId":"T","turnId":"B","item":{"type":"agentMessage","id":"c","phase":"commentary"}}}
                    {"method":"item/agentMessage/delta","params":{"threadId":"T","turnId":"B","itemId":"c","delta":"old fragment"}}
                    {"method":"item/started","params":{"threadId":"T","turnId":"B","item":{"type":"reasoning","id":"r"}}}
                    {"method":"item/reasoning/summaryTextDelta","params":{"threadId":"T","turnId":"B","itemId":"r","summaryIndex":0,"delta":"old summary"}}
                    {"method":"account/rateLimits/updated","params":{"rateLimits":{"limitId":"codex","primary":{"usedPercent":20,"windowDurationMins":300}}}}
                    """);
            var events = new ArrayList<String>();
            var pending = new FutureTask<>(() -> active.execute(control, events::add));
            Thread.startVirtualThread(pending);
            assertTrue(running.await(5, TimeUnit.SECONDS));
            assertFalse(prior.steerConfirmed("stale"));
            assertThrows(IOException.class, () -> current.get().steer(first.id(), "stale"));
            assertThrows(IOException.class, () -> current.get().steer("untargeted"));
            assertThrows(IndexOutOfBoundsException.class, () -> server.pipe.sent(3));
            server.pipe.send("{\"id\":4,\"result\":{\"turnId\":\"B\"}}\n");
            assertTrue(active.steerConfirmed("current"));
            assertEquals("B", server.pipe.sent(3).at("/params/expectedTurnId").asText());
            assertEquals("current", server.pipe.sent(3).at("/params/input/0/text").asText());
            server.pipe.send("""
                    {"method":"item/completed","params":{"threadId":"T","turnId":"B","item":{"type":"agentMessage","id":"c","phase":"commentary","text":"late"}}}
                    {"method":"item/completed","params":{"threadId":"T","turnId":"B","item":{"type":"reasoning","id":"r","summary":["late"]}}}
                    {"method":"item/completed","params":{"threadId":"T","turnId":"B","item":{"type":"agentMessage","id":"fresh","phase":"commentary","text":"正在复核新条件。"}}}
                    """ + completed("after steer", "B", 2));
            assertEquals(new Result("after steer", List.of(), 4, 2), pending.get(5, TimeUnit.SECONDS));
            assertEquals(List.of("进度说明 · 正在复核新条件。"), events);
            assertEquals(1, bindings);
        }
    }

    @Test void revokedDelegationWithholdsAnAcceptedCoordinatorReplyAndPreservesMetering() throws Exception {
        var valid = new AtomicBoolean(true);
        server.events = """
                {"method":"account/rateLimits/updated","params":{"rateLimits":{"limitId":"codex","primary":{"usedPercent":20,"windowDurationMins":300}}}}
                """;
        try (var paper = new CodexResearchProvider(binding, new NetworkProxy(home), true, true);
             var session = paper.open(coordinator("first"))) {
            var pending = new FutureTask<>(() -> session.execute(new Control(valid::get, control.remaining())));
            Thread.startVirtualThread(pending);
            assertTrue(running.await(5, TimeUnit.SECONDS));
            valid.set(false);
            server.pipe.send(completed("withheld"));
            var failure = assertThrows(ExecutionException.class, () -> pending.get(5, TimeUnit.SECONDS));
            var rejected = assertInstanceOf(Unavailable.class, failure.getCause());
            assertEquals(Delivery.ACCEPTED, rejected.delivery());
            assertEquals(4, rejected.inputTokens());
            assertEquals(2, rejected.outputTokens());
            assertFalse(server.pipe.isAlive());
        }
    }

    private static String toolCall(int id) {
        return """
                {"id":%d,"method":"item/tool/call","params":{"threadId":"T","turnId":"A","callId":"r%d",\
                "namespace":"research_tools","tool":"check_draft","arguments":{"section":%d}}}
                """.formatted(id, id, id);
    }

    @ParameterizedTest @ValueSource(strings = {"before", "success", "error"})
    void pausedTurnCannotRunAnotherToolOrReplyEvenWithAnError(String pause) throws Exception {
        var continuing = new AtomicBoolean(true);
        var consent = new Control(control.valid(), control.remaining(), null, continuing::get);
        var recorded = new ArrayList<Integer>();
        var grant = tools((_, args) -> {
            int section = args.path("section").asInt();
            recorded.add(section);
            if (section == 21) {
                continuing.set(false);
                if (pause.equals("error")) throw new IOException("local failure");
            }
            return "recorded " + section;
        });
        var request = new Request(UUID.randomUUID(), new Message("role", "approved"), "chosen", "high",
                false, false, grant, true);
        server.events = """
                {"method":"account/rateLimits/updated","params":{"rateLimits":{"limitId":"codex","primary":{"usedPercent":20,"windowDurationMins":300}}}}
                """ + toolCall(20);
        try (var paper = new CodexResearchProvider(binding, new NetworkProxy(home), false, true);
             var session = paper.open(request)) {
            var pending = new FutureTask<>(() -> session.execute(consent));
            Thread.startVirtualThread(pending);
            assertTrue(running.await(5, TimeUnit.SECONDS));
            var first = server.pipe.pendingControl();
            assertEquals("recorded 20", first.at("/result/contentItems/0/text").asText());
            if (pause.equals("before")) continuing.set(false);
            server.pipe.send(toolCall(21) + toolCall(22) + completed("late"));
            var stopped = assertThrows(ExecutionException.class, () -> pending.get(5, TimeUnit.SECONDS));
            var failure = assertInstanceOf(Unavailable.class, stopped.getCause());
            assertEquals(Delivery.ACCEPTED, failure.delivery());
            assertEquals(Unavailable.Issue.CODEX_INTERRUPTED, failure.issue());
            assertFalse(server.pipe.isAlive());
            assertThrows(IndexOutOfBoundsException.class, () -> server.pipe.sent(3));
            assertEquals(pause.equals("before") ? List.of(20) : List.of(20, 21), recorded);
            assertThrows(IOException.class, () -> grant.call("r20", "check_draft", JsonNodeFactory.instance.objectNode()));
            assertEquals(1, bindings);
        }
    }

    @Test void aCommandCompletedAtPauseIsArchivedOnceForTheNextAuthor() throws Exception {
        var shelf = Files.createDirectory(home.resolve("researches"));
        var id = UUID.randomUUID().toString();
        var turn = UUID.randomUUID();
        var continuing = new AtomicBoolean(true);
        var consent = new Control(control.valid(), control.remaining(), null, continuing::get);
        try (var work = PaperWorkspace.author(home, shelf, id, "v1", "Compute.", "", () -> true, null);
             var paper = new CodexResearchProvider(binding, new NetworkProxy(home), false, true)) {
            var instructions = work.commandHistory(4, turn);
            var workspace = work.tools(true, true);
            var grant = new ResearchTools(workspace.definitions(), (name, args) -> {
                String result = workspace.call(UUID.randomUUID().toString(), name, args);
                continuing.set(false);
                return result;
            });
            var request = new Request(turn, new Message(instructions, "Compute."), "chosen", "high",
                    false, false, grant, true);
            server.events = """
                    {"id":20,"method":"item/tool/call","params":{"threadId":"T","turnId":"A","callId":"r1",\
                    "namespace":"research_tools","tool":"run_shell","arguments":{"command":"echo proof-174"}}}
                    {"id":21,"method":"item/tool/call","params":{"threadId":"T","turnId":"A","callId":"r2",\
                    "namespace":"research_tools","tool":"run_shell","arguments":{"command":"echo proof-175"}}}
                    """ + completed("late");
            try (var session = paper.open(request)) {
                var failure = assertThrows(Unavailable.class, () -> session.execute(consent));
                assertEquals(Delivery.ACCEPTED, failure.delivery());
                assertEquals(Unavailable.Issue.CODEX_INTERRUPTED, failure.issue());
                assertThrows(IndexOutOfBoundsException.class, () -> server.pipe.sent(2));
            }
        }
        try (var work = PaperWorkspace.author(home, shelf, id, "v1", "Review.", "", () -> true, null)) {
            work.commandHistory(4, UUID.randomUUID());
            var workspace = work.tools(true, true);
            var history = workspace.call("list", "list_files", JsonNodeFactory.instance.objectNode()).lines()
                    .filter(path -> path.startsWith("history/commands/step-4/" + turn + "/")).toList();
            assertEquals(1, history.size());
            var args = JsonNodeFactory.instance.objectNode().put("path", history.getFirst());
            assertEquals("exit=0\nproof-174", workspace.call("read", "read_file", args).strip());
        }
    }

    @Test void pausingStopsSteeringButKeepsTheCompletedAnswerAndItsMetering() throws Exception {
        var continuing = new AtomicBoolean(true);
        var consent = new Control(control.valid(), control.remaining(), null, continuing::get);
        server.events = """
                {"method":"account/rateLimits/updated","params":{"rateLimits":{"limitId":"codex","primary":{"usedPercent":20,"windowDurationMins":300}}}}
                """;
        try (var paper = new CodexResearchProvider(binding, new NetworkProxy(home), false, true);
             var session = paper.open(coordinator("first"))) {
            var pending = new FutureTask<>(() -> session.execute(consent));
            Thread.startVirtualThread(pending);
            assertTrue(running.await(5, TimeUnit.SECONDS));
            continuing.set(false);
            assertFalse(session.steerConfirmed("late"));
            server.pipe.send(completed("finished"));
            assertEquals(new Result("finished", List.of(), 4, 2), pending.get(5, TimeUnit.SECONDS));
            assertThrows(IndexOutOfBoundsException.class, () -> server.pipe.sent(2));
            // A new authorization on the same paper must not use the paused turn's callback.
            server.pipe.send(secondTurn("fresh"));
            try (var next = paper.open(coordinator("next"))) {
                assertEquals("fresh", next.execute(control).text());
                assertEquals(1, bindings);
            }
        }
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void pausingDuringStartupBlocksBothCoordinatorAndIndependentTurns(boolean coordinator) throws Exception {
        var continuing = new AtomicBoolean(true);
        var consent = new Control(control.valid(), control.remaining(), null, continuing::get);
        server.beforeTurn = () -> continuing.set(false);
        server.events = completed("late");
        try (var paper = new CodexResearchProvider(binding, new NetworkProxy(home), false, true);
             var session = paper.open(coordinator ? coordinator("first") : request(false, true))) {
            assertEquals(Delivery.REJECTED, assertThrows(Unavailable.class, () -> session.execute(consent)).delivery());
            assertEquals("thread/start", server.pipe.sent(0).path("method").textValue());
            assertThrows(IndexOutOfBoundsException.class, () -> server.pipe.sent(1));
        }
    }

    @Test void optionalReviewCanReturnWithoutSearchingButNeverSwitchToAnotherAdapter() throws Exception {
        var request = new Request(UUID.randomUUID(), new Message("review", "approved"), "chosen", "high",
                WebSearch.OPTIONAL, false, tools(new AtomicInteger()), true);
        assertTrue(request.search());
        assertThrows(IllegalArgumentException.class, () -> new Request(request.id(), request.message(), "chosen",
                "high", WebSearch.OPTIONAL, true, null, true));
        server.events = completed("reviewed");
        try (var paper = new CodexResearchProvider(binding, new NetworkProxy(home), true, true);
             var turn = paper.open(request)) {
            assertEquals(new Result("reviewed", List.of(), 4, 2), turn.execute(control));
            assertTrue(server.pipe.isAlive());
        }
        assertFalse(server.pipe.isAlive());
        try (var routes = new ResearchRoutes(List.of(provider))) {
            assertFalse(routes.coordinatorCanSearch());
            assertThrows(Unavailable.class, () -> routes.open(request));
            assertEquals(1, bindings);
        }
    }

    @ParameterizedTest @ValueSource(strings = {"effort", "search", "schema", "proof"})
    void coordinatorScopeChangesRequireAFreshProcess(String change) throws Exception {
        server.events = completed("accepted");
        try (var paper = new CodexResearchProvider(binding, new NetworkProxy(home), true, true);
             var first = paper.open(coordinator("first"))) {
            first.execute(control);
            var old = server.pipe;
            var tools = tools(new AtomicInteger());
            if (change.equals("proof")) tools = new ResearchTools(tools.definitions(), (_, _) -> fail(), true);
            if (change.equals("schema")) tools = new ResearchTools(List.of(new ResearchTools.Definition(
                    "different", "other", tools.definitions().getFirst().inputSchema())), (_, _) -> fail());
            var request = new Request(UUID.randomUUID(), new Message("new", "input"), "chosen",
                    change.equals("effort") ? "medium" : "high", change.equals("search"), false, tools, true);
            try (var next = paper.open(request)) {
                assertEquals("accepted", next.execute(control).text());
            }
            assertFalse(old.isAlive());
            assertNotSame(old, server.pipe);
            assertEquals(2, bindings);
            assertEquals("thread/start", server.pipe.sent(0).path("method").textValue());
            if (request.search()) assertFalse(server.pipe.isAlive(), "unverified search must retire its thread");
        }
        assertFalse(server.pipe.isAlive());
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void onlyTheApprovedCoordinatorThreadCanCallTheTool(boolean search) throws Exception {
        var enabled = new CodexResearchProvider(binding, new NetworkProxy(home), true);
        var calls = new AtomicInteger();
        var request = new Request(UUID.randomUUID(), new Message("role", "approved"), "chosen", "high",
                search, false, tools(calls));
        server.events = """
                {"method":"account/rateLimits/updated","params":{"rateLimits":{"limitId":"codex","primary":{"usedPercent":20,"windowDurationMins":300}}}}
                """;
        try (var session = enabled.open(request)) {
            assertNull(server.pipe);
            var pending = new FutureTask<>(() -> session.execute(control));
            Thread.startVirtualThread(pending);
            assertTrue(running.await(10, TimeUnit.SECONDS));
            var start = server.pipe.sent(0);
            assertEquals("thread/start", start.path("method").asText());
            assertEquals("research_tools", start.at("/params/dynamicTools/0/name").asText());
            assertEquals("check_draft", start.at("/params/dynamicTools/0/tools/0/name").asText());
            assertEquals("read-only", start.at("/params/sandbox").asText());
            assertFalse(server.pipe.sent(1).at("/params/sandboxPolicy/networkAccess").asBoolean(true));
            assertEquals(0, calls.get());
            server.pipe.send("""
                    {"id":20,"method":"item/tool/call","params":{"threadId":"T","turnId":"A","callId":"r1",\
                    "namespace":"research_tools","tool":"check_draft","arguments":{"section":2}}}
                    """);
            var reply = server.pipe.pendingControl();
            assertEquals(20, reply.path("id").asInt());
            assertTrue(reply.at("/result/success").asBoolean());
            assertEquals("checked 2", reply.at("/result/contentItems/0/text").asText());
            server.pipe.send(completed("proposal"));
            assertEquals(new Result("proposal", List.of(), 4, 2), pending.get(10, TimeUnit.SECONDS));
        }
        server.events = completed("fresh");
        for (boolean independent : List.of(false, true)) {
            var legacy = request(search, independent);
            assertNull(legacy.tools());
            try (var session = enabled.open(legacy)) {
                assertEquals("fresh", session.execute(control).text());
                assertTrue(server.pipe.sent(0).at("/params/dynamicTools").isMissingNode());
            }
        }
        assertEquals(1, calls.get());
    }

    @Test void blindReviewAndChatCannotReceiveWorkspaceAccess() throws Exception {
        var calls = new AtomicInteger();
        var grant = tools(calls);
        var message = new Message("role", "approved");
        assertThrows(IllegalArgumentException.class,
                () -> new Request(UUID.randomUUID(), message, "chosen", "high", true, true, grant));
        var chat = new CodexResearchProvider(request -> {
            var agent = binding.bind(request);
            agent.enableChatCitations();
            return agent;
        }, new NetworkProxy(home), true);
        var request = new Request(UUID.randomUUID(), message, "chosen", "high", true, false, grant);
        try (var session = chat.open(request)) {
            assertEquals(Delivery.REJECTED, assertThrows(Unavailable.class, () -> session.execute(control)).delivery());
        }
        assertNull(server.pipe);
        server.events = completed("chat");
        try (var session = chat.open(request(true, false))) {
            assertEquals("chat", session.execute(control).text());
            assertTrue(server.pipe.sent(0).at("/params/dynamicTools").isMissingNode());
        }
        assertEquals(0, calls.get());
    }

    @Test void noBindingOnOpenSearchOrRevokedApproval() throws Exception {
        assertEquals("openai.codex", provider.id());
        assertEquals("原版 Codex " + CodexAppServer.REQUIRED_VERSION, provider.label());
        assertEquals(Set.of(Capability.LIVE_STEER), provider.capabilities());
        assertEquals(Delivery.REJECTED, assertThrows(Unavailable.class, () -> provider.open(request(true, false))).delivery());
        var unused = provider.open(request(false, false));
        unused.close();
        assertThrows(Unavailable.class, () -> unused.execute(control));
        try (var session = provider.open(request(false, false))) {
            assertThrows(Unavailable.class, () -> session.execute(new Control(() -> false, () -> fail())));
        }
        assertEquals(0, bindings);
    }

    @Test void aLargeIndependentReplyUsesTheStageReaderWithoutRequestingAnyTools() throws Exception {
        int size = Math.min(20_000_001, ResearchTools.REPLY_BUFFER);
        String text = "a".repeat(size - 1) + "z";
        // The leading space routes the large notification past the synthetic pipe's own JSON parser.
        server.events = completed(text).replace("\n{\"method\":\"item/completed\"", "\n {\"method\":\"item/completed\"");
        var request = new Request(UUID.randomUUID(), new Message("role", "approved"), "chosen", "high",
                false, true, null, true);
        try (var session = provider.open(request)) {
            assertTrue(text.equals(session.execute(control).text()));
            assertFalse(server.pipe.sent(0).path("params").has("dynamicTools"));
        }
    }

    private static String completed(String answer) {
        return completed(answer, "A", 1);
    }

    private static String completed(String answer, String turn, int turns) {
        String counts = """
                {"inputTokens":%d,"outputTokens":%d,"cachedInputTokens":0,"reasoningOutputTokens":%d,"totalTokens":%d}""";
        return """
                {"method":"thread/tokenUsage/updated","params":{"threadId":"T","turnId":"%1$s","tokenUsage":{"total":%2$s,"last":%3$s}}}
                {"method":"item/completed","params":{"threadId":"T","turnId":"%1$s","item":{"type":"agentMessage","id":"m","phase":"final_answer","text":"%4$s"}}}
                {"method":"turn/completed","params":{"threadId":"T","turn":{"id":"%1$s","status":"completed","items":[]}}}
                """.formatted(turn, counts.formatted(4 * turns, 2 * turns, turns, 6 * turns),
                counts.formatted(4, 2, 1, 6), answer);
    }

    @ParameterizedTest
    @CsvSource({"-32602,'',INPUT_TOO_LONG,REJECTED", "-32602,private,CODEX_BAD_REQUEST,REJECTED",
            "-32601,'',CODEX_METHOD_NOT_FOUND,REJECTED", "-32600,'',CODEX_INVALID_REQUEST,REJECTED",
            "-32001,'',CODEX_OVERLOADED,REJECTED", "-32603,'',CODEX_INTERNAL_ERROR,UNKNOWN",
            "4294934694,'',CODEX_RPC_UNKNOWN,UNKNOWN"})
    void onlyKnownErrorsReachThePilotWithoutReplayingTheRequest(String code, String suffix, Unavailable.Issue expected,
                                                               Delivery delivery) throws Exception {
        server.events = completed("ready") + """
                {"id":3,"error":{"code":%s,"message":"Input exceeds the maximum length of 1048576 characters.%s"}}
                """.formatted(code, suffix);
        try (var paper = new CodexResearchProvider(binding, new NetworkProxy(home), true, true);
             var first = paper.open(coordinator("first"))) {
            first.execute(control);
            try (var session = paper.open(coordinator("private"))) {
                var failure = assertThrows(Unavailable.class, () -> session.execute(control));
                assertEquals(delivery, failure.delivery());
                assertEquals(expected, failure.issue());
                assertEquals(-1, failure.inputTokens());
                assertEquals(-1, failure.outputTokens());
                assertNull(failure.getCause());
                assertFalse(failure.getMessage().contains("private"));
                assertEquals(1, bindings);
                assertEquals("turn/start", server.pipe.sent(2).path("method").textValue());
                assertThrows(IndexOutOfBoundsException.class, () -> server.pipe.sent(3));
            }
        }
    }

    @ParameterizedTest
    @CsvSource({"responseStreamDisconnected,DISCONNECTED", "httpConnectionFailed,CONNECTION",
            "responseStreamConnectionFailed,CONNECTION", "responseTooManyFailedAttempts,SERVICE"})
    void onlyAWhitelistedCauseSurvivesAnUnconfirmedFailure(String type, Unavailable.Issue expected)
            throws Exception {
        server.events = """
                {"method":"turn/completed","params":{"threadId":"T","turn":{"id":"A","status":"failed","items":[],\
                "error":{"message":"private","codexErrorInfo":{"%s":{"httpStatusCode":null}}}}}}
                """.formatted(type);
        try (var session = provider.open(request(false, false))) {
            var failure = assertThrows(Unavailable.class, () -> session.execute(control));
            assertEquals(Delivery.UNKNOWN, failure.delivery());
            assertEquals(expected, failure.issue());
            assertEquals(-1, failure.inputTokens());
            assertFalse(failure.getMessage().contains("private"));
        }
    }

    @ParameterizedTest
    @CsvSource({"responseStreamDisconnected,null,DISCONNECTED,false", "httpConnectionFailed,null,CONNECTION,false",
            "responseTooManyFailedAttempts,null,SERVICE,false", "unrecognized,null,CODEX_TURN_FAILED,false",
            "responseStreamDisconnected,429,UNKNOWN,true"})
    void acceptedSearchKeepsTheSafeFailureUnlessThrottled(String type, String status, Unavailable.Issue expected,
                                                         boolean throttled) throws Exception {
        var enabled = new CodexResearchProvider(binding, new NetworkProxy(home), true);
        server.events = """
                {"method":"item/started","params":{"threadId":"T","turnId":"A","item":{"type":"webSearch","id":"ws_1"}}}
                {"method":"turn/completed","params":{"threadId":"T","turn":{"id":"A","status":"failed","items":[],\
                "error":{"message":"private error","codexErrorInfo":{"%s":{"httpStatusCode":%s}}}}}}
                """.formatted(type, status);
        try (var session = enabled.open(request(true, false))) {
            var failure = assertThrows(Unavailable.class, () -> session.execute(control));
            assertEquals(Delivery.ACCEPTED, failure.delivery());
            assertEquals(expected, failure.issue());
            assertEquals(throttled, failure.rateLimited());
            assertEquals(-1, failure.inputTokens());
            assertEquals(-1, failure.outputTokens());
            assertFalse(accounts.profiles().getFirst().usageLimited());
            assertNull(failure.getCause());
            assertFalse(failure.getMessage().contains("private"));
            assertEquals(1, bindings);
        }
    }

    @ParameterizedTest
    @CsvSource({
            "sessionBudgetExceeded,CODEX_SESSION_BUDGET",
            "apiKeySpendLimitExceeded,CODEX_API_KEY_SPEND_LIMIT",
            "projectSpendLimitExceeded,CODEX_PROJECT_SPEND_LIMIT",
            "organizationSpendLimitExceeded,CODEX_ORGANIZATION_SPEND_LIMIT",
            "gatewaySpendLimitExceeded,CODEX_GATEWAY_SPEND_LIMIT",
            "badRequest,CODEX_BAD_REQUEST",
            "threadRollbackFailed,CODEX_ROLLBACK_FAILED",
            "sandboxError,CODEX_SANDBOX_ERROR",
            "activeTurnNotSteerable,CODEX_NOT_STEERABLE"
    })
    void nativeDiagnosticsExplainFailedWorkWithoutChangingAccountOrDelivery(String category,
                                                                          Unavailable.Issue expected) throws Exception {
        var enabled = new CodexResearchProvider(binding, new NetworkProxy(home), true);
        var info = category.equals("activeTurnNotSteerable")
                ? "{\"activeTurnNotSteerable\":{\"turnKind\":\"review\"}}" : "\"" + category + "\"";
        server.events = """
                {"method":"item/started","params":{"threadId":"T","turnId":"A","item":{"type":"webSearch","id":"ws_1"}}}
                {"method":"turn/completed","params":{"threadId":"T","turn":{"id":"A","status":"failed","items":[],\
                "error":{"message":"private error","codexErrorInfo":%s,"additionalDetails":"private data"}}}}
                """.formatted(info);
        try (var session = enabled.open(request(true, false))) {
            var failure = assertThrows(Unavailable.class, () -> session.execute(control));
            assertEquals(Delivery.ACCEPTED, failure.delivery());
            assertEquals(expected, failure.issue());
            assertFalse(failure.rateLimited());
            assertFalse(accounts.profiles().getFirst().usageLimited());
            assertFalse(failure.issue().acceptedGap().contains("private"));
            assertFalse(failure.getMessage().contains("private"));
            assertNull(failure.getCause());
            assertEquals(1, bindings);
        }
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void contextErrorRetainsAnyEarlierSearchReceipt(boolean searched) throws Exception {
        var enabled = new CodexResearchProvider(binding, new NetworkProxy(home), true);
        server.events = (searched ? """
                {"method":"item/started","params":{"threadId":"T","turnId":"A","item":{"type":"webSearch","id":"ws_1"}}}
                """ : "") + """
                {"method":"turn/completed","params":{"threadId":"T","turn":{"id":"A","status":"failed","items":[],\
                "error":{"message":"private error","codexErrorInfo":"contextWindowExceeded"}}}}
                """;
        try (var session = enabled.open(request(true, false))) {
            var failure = assertThrows(Unavailable.class, () -> session.execute(control));
            assertEquals(searched ? Delivery.ACCEPTED : Delivery.REJECTED, failure.delivery());
            assertEquals(Unavailable.Issue.CONTEXT_WINDOW_EXCEEDED, failure.issue());
            assertFalse(failure.rateLimited());
            assertEquals(-1, failure.inputTokens());
            assertEquals(-1, failure.outputTokens());
            assertFalse(failure.getMessage().contains("private"));
            assertEquals(1, bindings);
        }
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void distinguishLocalToolRejectionFromExplicitServiceRestrictions(boolean local) throws Exception {
        server.events = local ? """
                {"method":"item/started","params":{"threadId":"T","turnId":"A","item":{"type":"commandExecution","id":"private"}}}
                """ : """
                {"method":"turn/completed","params":{"threadId":"T","turn":{"id":"A","status":"failed","items":[],\
                "error":{"message":"private","codexErrorInfo":"inferenceHookDenied"}}}}
                """;
        try (var session = provider.open(request(false, false))) {
            var failure = assertThrows(Unavailable.class, () -> session.execute(control));
            assertEquals(Delivery.ACCEPTED, failure.delivery());
            assertEquals(local ? Unavailable.Issue.CODEX_TOOL_EVENT : Unavailable.Issue.CODEX_RESTRICTED, failure.issue());
            assertFalse(failure.rateLimited());
            assertFalse(failure.getMessage().contains("private"));
            assertFalse(accounts.profiles().getFirst().usageLimited());
        }
    }

    @ParameterizedTest
    @CsvSource({"interrupted,UNKNOWN,CODEX_INTERRUPTED", "completed,ACCEPTED,CODEX_NO_ANSWER",
            "failed,UNKNOWN,CODEX_TURN_FAILED"})
    void terminalStatusDoesNotInferDeliveryOrEchoServiceText(String status, Delivery delivery,
                                                              Unavailable.Issue issue) throws Exception {
        server.events = """
                {"method":"turn/completed","params":{"threadId":"T","turn":{"id":"A","status":"%s","items":[]%s}}}
                """.formatted(status, status.equals("failed")
                ? ",\"error\":{\"message\":\"private: Codex process exited, connection failed\"}" : "");
        try (var session = provider.open(request(false, false))) {
            var failure = assertThrows(Unavailable.class, () -> session.execute(control));
            assertEquals(delivery, failure.delivery());
            assertEquals(issue, failure.issue());
            assertEquals(-1, failure.inputTokens());
            assertEquals(-1, failure.outputTokens());
            assertNull(failure.getCause());
            assertFalse(failure.getMessage().contains("private"));
            assertEquals(1, bindings);
        }
    }

    @Test void nativeExitAfterStartReachesTheGameButCannotReleaseOrReplayTheRequest() throws Exception {
        server.events = """
                {"method":"account/rateLimits/updated","params":{"rateLimits":{"limitId":"codex","primary":{"usedPercent":20,"windowDurationMins":300}}}}
                """;
        var advisor = SyntheticAdvisor.remembered(home, home, 0);
        try (var room = new ResearchSession(home, home, false, advisor)) {
            room.accounts.refresh.close();
            assertTrue(advisor.followPriority());
            advisor.seedModels(advisor.profiles().getFirst(), List.of(new Model("chosen", "Test", List.of("high"))));
            advisor.select("chosen", "high");
            var routes = new ResearchRoutes(List.of(new CodexResearchProvider(binding, room.network, true)));
            try (var channel = new StudioChannel(room, "trees", home, 70, 5, routes)) {
                assertEquals(StudioExecution.Mode.CODEX, channel.mode());
                var request = UUID.randomUUID();
                var message = new Message("Independent review", "private paper");
                var pending = new FutureTask<>(() -> channel.sendObserved(request, message, true, true, 5));
                Thread.startVirtualThread(pending);
                assertTrue(running.await(10, TimeUnit.SECONDS));
                server.pipe.destroy();
                var stopped = assertThrows(ExecutionException.class, () -> pending.get(10, TimeUnit.SECONDS));
                var failure = assertInstanceOf(Unavailable.class, stopped.getCause());
                assertEquals(Delivery.UNKNOWN, failure.delivery());
                assertEquals(Unavailable.Issue.CODEX_PROCESS_EXITED, failure.issue());
                assertEquals("本机 Codex 进程已退出，请求状态不明，未自动重发，请核对。", channel.unconfirmedNotice());
                assertEquals(Delivery.REJECTED, assertThrows(Unavailable.class,
                        () -> channel.sendObserved(request, message, true, true, 5)).delivery());
                assertEquals(1, bindings);
                var log = BudgetLog.load(home).receipts();
                assertEquals(1, log.size());
                assertEquals(Outcome.UNKNOWN, log.getFirst().usage().outcome());
            }
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void malformedCompletionAfterAPreviewRetainsAcceptanceAndProtocolFailure(boolean desk) throws Exception {
        server.events = """
                {"method":"item/agentMessage/delta","params":{"threadId":"T","turnId":"A","delta":"private preview"}}
                {"method":"turn/completed","params":{"threadId":"T","turn":{"id":"A","status":"invalid","items":[]}}}
                """;
        var request = new Request(UUID.randomUUID(), new Message("role", "approved"), "chosen", "high",
                false, false, null, desk);
        var events = new ArrayList<String>();
        try (var session = provider.open(request)) {
            var failure = assertThrows(Unavailable.class, () -> {
                if (desk) session.execute(control, events::add);
                else session.execute(control);
            });
            assertTrue(events.isEmpty());
            assertEquals(Delivery.ACCEPTED, failure.delivery());
            assertEquals(Unavailable.Issue.PROTOCOL, failure.issue());
            assertEquals(-1, failure.inputTokens());
            assertEquals(-1, failure.outputTokens());
            assertNull(failure.getCause());
            assertFalse(failure.getMessage().contains("private"));
        }
    }

    @Test void cancellationDuringReleaseRetainsVerifiedUsageAndTheSafeCause() throws Exception {
        server.events = completed("private proposal");
        try (var session = provider.open(request(false, false))) {
            // The native reply and its receipt arrived before the local cancellation.
            server.released = session::close;
            var pending = new FutureTask<>(() -> session.execute(control));
            Thread.startVirtualThread(pending);
            var stopped = assertThrows(ExecutionException.class, () -> pending.get(10, TimeUnit.SECONDS));
            var failure = assertInstanceOf(Unavailable.class, stopped.getCause());
            assertEquals(Delivery.ACCEPTED, failure.delivery());
            assertEquals(Unavailable.Issue.CANCELLED, failure.issue());
            assertEquals(4, failure.inputTokens());
            assertEquals(2, failure.outputTokens());
            assertNull(failure.getCause());
            assertFalse(failure.getMessage().contains("private"));
        }
    }

    @Test void searchIsScopedToOneRequestAndUsesOnlyConfirmedSources() throws Exception {
        var enabled = new CodexResearchProvider(binding, new NetworkProxy(home), true);
        assertEquals(Set.of(Capability.WEB_SEARCH, Capability.LIVE_STEER), enabled.capabilities());
        String answer = "See https://example.org/text-only";
        server.events = """
                {"method":"item/started","params":{"threadId":"T","turnId":"A","item":{"type":"webSearch","id":"ws_1"}}}
                {"method":"rawResponseItem/completed","params":{"threadId":"T","turnId":"A","item":{"type":"web_search_call","id":"ws_1","status":"completed","action":{"type":"open_page","url":"https://example.org/page"}}}}
                {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"webSearch","id":"ws_1","action":{"type":"openPage","url":"https://example.org/page"}}}}
                """ + completed(answer);
        try (var session = enabled.open(request(true, false))) {
            assertEquals(new Result(answer, List.of("https://example.org/page"), 4, 2), session.execute(control));
            assertTrue(server.pipe.sent(0).at("/params/experimentalRawEvents").booleanValue());
        }
        server.events = completed(answer);
        try (var session = enabled.open(request(false, true))) {
            assertEquals(new Result(answer, List.of(), 4, 2), session.execute(control));
            assertTrue(server.pipe.sent(0).at("/params/experimentalRawEvents").isMissingNode());
        }
    }

    @Test void searchWithoutEvidenceLeavesVerificationAndMeteringToTheChannel() throws Exception {
        var enabled = new CodexResearchProvider(binding, new NetworkProxy(home), true);
        String answer = "See https://example.org/text-only";
        server.events = completed(answer);
        try (var session = enabled.open(request(true, true))) {
            assertEquals(new Result(answer, List.of(), 4, 2), session.execute(control));
        }
    }

    @Test void convertsOneCappedTurnToAMeteredResultWithoutSearchSources() throws Exception {
        server.events = completed("proposal");
        try (var session = provider.open(request(false, true))) {
            // An uncapped allowance would overflow the agent's nanosecond clock.
            var large = new Control(() -> true, () -> Duration.ofDays(1_000_000));
            assertEquals(new Result("proposal", List.of(), 4, 2), session.execute(large));
            assertThrows(Unavailable.class, () -> session.execute(control));
            assertEquals(1, bindings);
        }
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void losingApprovalDuringStartupPreventsTurnStart(boolean search) throws Exception {
        server.events = "";
        var valid = new AtomicBoolean(true);
        server.beforeTurn = () -> valid.set(false);
        var enabled = new CodexResearchProvider(binding, new NetworkProxy(home), true);
        try (var session = enabled.open(request(search, false))) {
            var revoked = new Control(valid::get, control.remaining());
            assertEquals(Delivery.REJECTED, assertThrows(Unavailable.class, () -> session.execute(revoked)).delivery());
            assertEquals("thread/start", server.pipe.sent(0).path("method").textValue());
            assertThrows(IndexOutOfBoundsException.class, () -> server.pipe.sent(1));
            assertFalse(server.pipe.isAlive());
        }
    }

    @Test void closingDuringLocalSetupDiscardsALateGrantAndReleasesTheUnstartedAgent() throws Exception {
        var checking = new CountDownLatch(1);
        var released = new CountDownLatch(1);
        server.released = released::countDown;
        var delayed = new Control(() -> {
            if (bindings > 0) {
                checking.countDown();
                try {
                    new CountDownLatch(1).await(10, TimeUnit.SECONDS);
                    fail("Session close did not interrupt the pending local check");
                } catch (InterruptedException ignored) {
                    // Simulate a local check that consumed the interrupt and returned normally.
                }
            }
            return true;
        }, control.remaining());
        var session = provider.open(request(false, false));
        var pending = new FutureTask<>(() -> session.execute(delayed));
        try (session) {
            Thread.startVirtualThread(pending);
            assertTrue(checking.await(10, TimeUnit.SECONDS));
        }
        var stopped = assertThrows(ExecutionException.class, () -> pending.get(10, TimeUnit.SECONDS));
        assertEquals(Delivery.REJECTED, assertInstanceOf(Unavailable.class, stopped.getCause()).delivery());
        assertEquals(0, released.getCount());
        assertNull(server.pipe);
    }

    @ParameterizedTest @CsvSource({"rateLimitExceeded,REJECTED,false", "usageLimitExceeded,REJECTED,true",
            "internalServerError,UNKNOWN,false"})
    void mapsDeliveryWithoutTreatingThrottlingAsQuotaExhaustion(String reason, Delivery delivery, boolean paused)
            throws Exception {
        server.events = """
                {"method":"turn/completed","params":{"threadId":"T","turn":{"id":"A","status":"failed","items":[],"error":{"message":"private","codexErrorInfo":"%s"}}}}
                """.formatted(reason);
        try (var session = provider.open(request(false, false))) {
            var failure = assertThrows(Unavailable.class, () -> session.execute(control));
            assertEquals(delivery, failure.delivery());
            assertEquals(paused, accounts.profiles().getFirst().usageLimited());
            assertNull(failure.getCause());
            assertFalse(failure.getMessage().contains("private"));
        }
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void onlyTheCoordinatorCanBeSteeredAndClosingEitherRetainsAcceptance(boolean independent) throws Exception {
        server.events = """
                {"method":"item/agentMessage/delta","params":{"threadId":"T","turnId":"A","delta":"preview"}}
                {"method":"account/rateLimits/updated","params":{"rateLimits":{"limitId":"codex","primary":{"usedPercent":20,"windowDurationMins":300}}}}
                """;
        var session = provider.open(request(false, independent));
        var pending = new FutureTask<>(() -> session.execute(control));
        try (session) {
            Thread.startVirtualThread(pending);
            assertTrue(running.await(10, TimeUnit.SECONDS));
            server.pipe.send("{\"id\":3,\"result\":{\"turnId\":\"A\"}}\n");
            assertEquals(!independent, session.steerConfirmed("extra"));
            if (independent) assertThrows(IndexOutOfBoundsException.class, () -> server.pipe.sent(2));
            else assertEquals("extra", server.pipe.sent(2).at("/params/input/0/text").textValue());
        }
        session.close();
        assertFalse(session.steerConfirmed("late"));
        var stopped = assertThrows(ExecutionException.class, () -> pending.get(10, TimeUnit.SECONDS));
        assertEquals(Delivery.ACCEPTED, assertInstanceOf(Unavailable.class, stopped.getCause()).delivery());
        assertFalse(server.pipe.isAlive());
    }
}
