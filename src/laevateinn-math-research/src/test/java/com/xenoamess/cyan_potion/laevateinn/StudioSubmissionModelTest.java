package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.BooleanNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexNetwork;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexRoundProbeTest;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexWebSearchProbeTest;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.network.NetworkProxy;
import com.xenoamess.cyan_potion.laevateinn.researchagent.SyntheticCodexCheck;
import com.xenoamess.cyan_potion.laevateinn.researchagent.SyntheticDiscussion;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static com.xenoamess.cyan_potion.laevateinn.StudioExecution.Feature.CHAT;
import static com.xenoamess.cyan_potion.laevateinn.StudioExecution.Mode.DIRECT;
import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(30)
class StudioSubmissionModelTest {
    private static final String RULES = "请根据本篇获准的投稿对话拟一封附信。";
    private static final String PROMPT = """
            第 1 版
            作者：李明
            单位：合成大学
            通讯邮箱：author@example.test
            ORCID: 0000-0000-0000-0000
            稿号：J-123
            第 2 版
            请根据上次的讨论补充英文亮点。
            """;
    private static final String ANSWER = "这是完整回复。";
    private static final String CORRECTION = "  请更正通讯作者邮箱为 new@example.test。\n";
    private static final String ACK = """
            {"id":3,"result":{"turnId":"A"}}
            """;
    private static final String STREAM = """
            {"method":"item/reasoning/textDelta","params":{"threadId":"T","turnId":"A","delta":"private"}}
            {"method":"item/agentMessage/delta","params":{"threadId":"T","turnId":"A","delta":"正在起草。"}}
            """;
    private static final String COMPLETED = """
            {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"m","phase":"final_answer","text":"这是完整回复。"}}}
            {"method":"turn/completed","params":{"threadId":"T","turn":{"id":"A","status":"completed","items":[]}}}
            """;

    private final SyntheticCodexCheck codex = new SyntheticCodexCheck();
    private final AtomicInteger directCalls = new AtomicInteger();
    private final StringBuilder preview = new StringBuilder();
    private HttpServer direct;
    private ResearchSession room;
    private UUID owner;

    @BeforeEach void open(@TempDir Path home) throws Exception {
        direct = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        direct.createContext("/", exchange -> {
            try (exchange) {
                directCalls.incrementAndGet();
                exchange.sendResponseHeaders(400, -1);
            }
        });
        direct.start();
        var profile = home.resolve("profile");
        var advisor = SyntheticAdvisor.open(home, profile, direct.getAddress().getPort());
        room = new ResearchSession(home, profile, false, advisor);
        room.accounts.refresh.close();
        room.network.save("直连");
        room.execution.save(CHAT, DIRECT);
        owner = advisor.addAccount("合成甲");
        login();
        codex.events = STREAM + COMPLETED;
    }

    private void login() throws Exception {
        room.advisor.login(owner);
        assertTrue(room.advisor.followPriority());
        room.advisor.seedModels(room.advisor.profiles().getFirst(), List.of(
                new Model("chosen", "Synthetic", List.of("high", "xhigh"), 400000, 300000),
                new Model("gpt-5.4", "Native", List.of("high"))));
        room.advisor.select("chosen", "high");
    }

    @AfterEach void close() {
        if (room != null) room.close();
        if (direct != null) direct.stop(0);
        assertEquals(0, directCalls.get());
    }

    private StudioChatTransport.Codex launch() {
        return (id, state, request, choice, search) -> {
            assertEquals(owner, id);
            assertEquals(room.paper == null ? room.profile.resolve("submission-codex")
                    : room.paper.directory().resolve(".local/threads"), state);
            assertFalse(search);
            var accounts = SyntheticAccounts.restore(room.profile, ignored -> SyntheticAccounts.Refresh.OK);
            accounts.select(id);
            return codex.bind(accounts, id, state.resolve("unused"), state.resolve(id.toString()), request,
                    new RuleLoader(state.resolve("no-rules")), choice.slug(), choice.effort(), ignored -> {});
        };
    }

    private String send(StudioSubmissionModel model) throws IOException, InterruptedException {
        return model.send(RULES, PROMPT, preview::append, launch());
    }

    private FutureTask<String> streaming(StudioSubmissionModel model) throws Exception {
        codex.events = STREAM;
        var ready = new CountDownLatch(1);
        var task = new FutureTask<>(() -> model.send(RULES, PROMPT, part -> ready.countDown(), launch()));
        Thread.startVirtualThread(task);
        assertTrue(ready.await(5, TimeUnit.SECONDS));
        assertTrue(model.canSteer());
        return task;
    }

    private FutureTask<Void> pendingSteer(StudioSubmissionModel model) throws Exception {
        var steer = new FutureTask<Void>(() -> {
            model.steer(CORRECTION);
            return null;
        });
        Thread.startVirtualThread(steer);
        var frame = codex.pipe.pendingControl();
        assertEquals("turn/steer", frame.path("method").textValue());
        assertEquals("T", frame.at("/params/threadId").textValue());
        assertEquals("A", frame.at("/params/expectedTurnId").textValue());
        assertEquals(1, frame.at("/params/input").size());
        assertEquals(CORRECTION, frame.at("/params/input/0/text").textValue());
        assertFalse(model.canSteer());
        return steer;
    }

    @Test void onlyOneApprovedSteerAtATimeCanReachThisTurn() throws Exception {
        var model = StudioSubmissionModel.prepare(room);
        assertFalse(model.canSteer());
        assertThrows(IOException.class, () -> model.steer("尚未开始"));
        codex.beforeTurn = () -> assertFalse(model.canSteer());
        var task = streaming(model);
        try {
            for (String text : List.of(" ", "password=private", "C:\\Users\\me", "<<<DRAFT>>>"))
                assertThrows(IOException.class, () -> model.steer(text));
            var steer = pendingSteer(model);
            assertThrows(IOException.class, () -> model.steer("重复点击"));
            codex.pipe.send(ACK + COMPLETED);
            steer.get();
            assertEquals(ANSWER, task.get());
            assertFalse(model.canSteer());
            assertThrows(IOException.class, () -> model.steer("本轮已结束"));
            assertThrows(IndexOutOfBoundsException.class, () -> codex.pipe.sent(3));
            assertFalse(codex.pipe.isAlive());
        } finally {
            task.cancel(true);
        }
    }

    @ParameterizedTest @ValueSource(strings = {"grant", "usage", "model", "route", "pending-ack"})
    void changedApprovalBeforeDispatchOrDuringAcknowledgementCannotApproveASteer(String change) throws Exception {
        var model = StudioSubmissionModel.prepare(room);
        var task = streaming(model);
        try {
            var steer = change.equals("pending-ack") ? pendingSteer(model) : null;
            switch (change) {
                case "grant" -> {
                    room.advisor.logout(owner);
                    login();
                }
                case "usage" -> SyntheticAccounts.open(room.profile).markUsageLimited(owner);
                case "route" -> new NetworkProxy(room.profile).save("127.0.0.1:5432");
                default -> room.advisor.select("chosen", "xhigh");
            }
            if (steer != null) {
                codex.pipe.send(ACK + COMPLETED);
                assertInstanceOf(IOException.class, assertThrows(ExecutionException.class, steer::get).getCause());
            } else {
                assertThrows(IOException.class, () -> model.steer(CORRECTION));
                assertThrows(IndexOutOfBoundsException.class, () -> codex.pipe.sent(2));
            }
            assertThrows(ExecutionException.class, task::get);
            assertFalse(model.canSteer());
            assertFalse(codex.pipe.isAlive());
        } finally {
            task.cancel(true);
        }
    }

    @Test void wrongTurnReceiptStopsTheExchangeWithoutStartingAnotherTurn() throws Exception {
        var model = StudioSubmissionModel.prepare(room);
        var task = streaming(model);
        try {
            var steer = pendingSteer(model);
            codex.pipe.send(ACK.replace("\"A\"", "\"B\"") + COMPLETED);
            assertInstanceOf(IOException.class, assertThrows(ExecutionException.class, steer::get).getCause());
            assertThrows(ExecutionException.class, task::get);
            assertFalse(model.canSteer());
            assertFalse(codex.pipe.isAlive());
            assertThrows(IndexOutOfBoundsException.class, () -> codex.pipe.sent(3));
        } finally {
            task.cancel(true);
        }
    }

    @ParameterizedTest @ValueSource(strings = {"before-first-delta", "partial", "terminal-only"})
    void steeringReplacesThePreviewAndDropsIncompletePhrasesOnTheCollector(String timing) throws Exception {
        var model = StudioSubmissionModel.prepare(room);
        boolean early = timing.equals("before-first-delta");
        boolean terminalOnly = timing.equals("terminal-only");
        codex.events = early ? "" : STREAM.replace("正在起草。", "正在起草。旧片段");
        var ready = new CountDownLatch(1);
        var events = new CopyOnWriteArrayList<String>();
        var task = new FutureTask<>(() -> model.send(RULES, PROMPT, new ResponseActivity() {
            @Override public void accept(String part) {
                events.add(part);
                ready.countDown();
            }
            @Override public void activity(Phase phase) {
                if (phase == Phase.CONNECTED && early) ready.countDown();
                if (phase == Phase.RETRYING) events.add("reset");
            }
        }, launch()));
        Thread.startVirtualThread(task);
        try {
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            var steer = pendingSteer(model);
            codex.pipe.send(ACK + (terminalOnly ? "" : STREAM.replace("正在起草。", "已改写。")) + COMPLETED);
            steer.get();
            assertEquals(ANSWER, task.get());
            assertEquals(early ? List.of("reset", "已改写。") : terminalOnly ? List.of("正在起草。", "reset")
                    : List.of("正在起草。", "reset", "已改写。"), events);
        } finally {
            task.cancel(true);
        }
    }

    @Test void isolatedOneShotUsesTheSelectedModelAndWindowAndKeepsChatUntouched() throws Exception {
        var model = StudioSubmissionModel.prepare(room);
        assertEquals("账号「合成甲」 · chosen · high · 原版 Codex", model.label());
        assertEquals(ANSWER, send(model));
        assertEquals("正在起草。", preview.toString());
        assertNotSame(CodexNetwork.SYSTEM, codex.route);
        var thread = codex.pipe.sent(0).path("params");
        assertEquals(RULES, thread.path("baseInstructions").textValue());
        assertEquals(BooleanNode.FALSE, thread.path("ephemeral"));
        assertEquals(400000, thread.at("/config/model_context_window").intValue());
        assertEquals(300000, thread.at("/config/model_auto_compact_token_limit").intValue());
        assertFalse(thread.has("dynamicTools") || thread.has("experimentalRawEvents"));
        var turn = codex.pipe.sent(1).path("params");
        assertEquals("high", turn.path("effort").textValue());
        assertFalse(turn.at("/sandboxPolicy/networkAccess").asBoolean(true));
        assertEquals(1, turn.path("input").size());
        assertEquals(PROMPT, turn.at("/input/0/text").textValue());
        assertFalse(codex.pipe.isAlive());
        var first = codex.pipe;
        assertThrows(IOException.class, () -> send(model));
        assertSame(first, codex.pipe);
        assertThrows(IndexOutOfBoundsException.class, () -> first.sent(2));
        assertEquals(ANSWER, send(StudioSubmissionModel.prepare(room)));
        assertNotSame(first, codex.pipe);
        assertTrue(room.chat.dialogue.turns().isEmpty());
        assertNull(room.chat.approved);
        assertEquals(DIRECT, room.execution.mode(CHAT));
    }

    @Test void missingBundledCodexCannotFallBackToDirect() throws Exception {
        var model = StudioSubmissionModel.prepare(room);
        var error = assertThrows(IOException.class, () -> model.send(RULES, PROMPT, preview::append));
        assertTrue(error.getMessage().contains("Codex"));
        assertNull(error.getCause());
        assertTrue(preview.isEmpty());
    }

    @Test void renewedGrantAndAStopFromAnotherWindowInvalidateThePreview() throws Exception {
        var original = StudioSubmissionModel.prepare(room);
        room.advisor.logout(owner);
        assertThrows(IOException.class, () -> StudioSubmissionModel.prepare(room));
        login();
        assertThrows(IOException.class, () -> send(original));
        var next = StudioSubmissionModel.prepare(room);
        SyntheticAccounts.open(room.profile).markUsageLimited(owner);
        assertThrows(IOException.class, () -> send(next));
        assertNull(codex.pipe);
    }

    @Test void changedOrDamagedRouteStopsBeforeStartingCodex() throws Exception {
        var model = StudioSubmissionModel.prepare(room);
        new NetworkProxy(room.profile).save("127.0.0.1:5432");
        assertThrows(IOException.class, () -> send(model));
        Files.writeString(room.profile.resolve("network/proxy.tsv"), "private");
        assertThrows(IOException.class, () -> StudioSubmissionModel.prepare(room));
        assertNull(codex.pipe);
    }

    @Test void aNewPreferredAccountCannotInheritTheReviewedPrompt() throws Exception {
        UUID other = room.advisor.addAccount("合成乙");
        room.advisor.login(other);
        var model = StudioSubmissionModel.prepare(room);
        room.advisor.moveAccount(other, 0);
        assertThrows(IOException.class, () -> StudioSubmissionModel.prepare(room));
        assertTrue(room.advisor.followPriority());
        room.advisor.seedModels(room.advisor.profiles().getFirst(), List.of(
                new Model("chosen", "Synthetic", List.of("high"), 400000, 300000)));
        room.advisor.select("chosen", "high");
        assertTrue(StudioSubmissionModel.prepare(room).label().contains("合成乙"));
        assertThrows(IOException.class, () -> send(model));
        assertNull(codex.pipe);
    }

    @Test void changedPreferenceDuringStartupWithholdsThePrompt() throws Exception {
        var model = StudioSubmissionModel.prepare(room);
        codex.beforeTurn = () -> room.advisor.select("chosen", "xhigh");
        assertThrows(IOException.class, () -> send(model));
        assertEquals("thread/start", codex.pipe.sent(0).path("method").textValue());
        assertThrows(IndexOutOfBoundsException.class, () -> codex.pipe.sent(1));
        assertFalse(codex.pipe.isAlive());
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void aNewEditionOrJournalBetweenThreadStartAndTurnStartWithholdsThePrompt(boolean edition) throws Exception {
        var book = room.notebook;
        String id = book.start(book.topics().add("Stars", "How many leaves?").id(), "stable").id();
        book.saveDraft(id, "Stars", "First edition.");
        for (String button : List.of("library", "book_0", "research_record"))
            assertTrue(room.execute("press", JSON.createObjectNode().put("id", button)).path("ok").asBoolean());
        assertEquals(id, room.paper.id());
        var model = StudioSubmissionModel.prepare(room);
        codex.beforeTurn = () -> assertDoesNotThrow(() -> {
            if (edition) {
                book.saveDraft(id, "Stars", "New edition.");
            } else {
                var form = StudioSubmissions.template(room.profile, id).replace("\n事件=", "\n事件=计划")
                        .replace("\n期刊=", "\n期刊=Test Journal").replace("\n版本=", "\n版本=1");
                assertTrue(StudioSubmissions.record(room.profile, id, form).startsWith("已在本机登记"));
            }
        });
        assertThrows(IOException.class, () -> send(model));
        assertThrows(IndexOutOfBoundsException.class, () -> codex.pipe.sent(1));
        assertTrue(preview.isEmpty());
        assertFalse(codex.pipe.isAlive());
    }

    @Test void rechecksTheRouteEvenAfterProcessCleanup() throws Exception {
        var model = StudioSubmissionModel.prepare(room);
        codex.released = () -> assertDoesNotThrow(() -> room.network.save("系统"));
        assertThrows(IOException.class, () -> send(model));
        assertFalse(codex.pipe.isAlive());
    }

    @Test void approvedAuthorDetailsAreAllowedWhileCredentialsLocalPathsAndInternalMarkersStayLocal() throws Exception {
        assertTrue(StudioSubmissionModel.safe(PROMPT));
        String longText = "普通文字\n".repeat(20000);
        for (String privateText : List.of("密码：private", "session_id=private", "sk-private123",
                "Bearer private", "{\"api_key\":\"private\"}", "ghp_private", "to\u200bken=private",
                "https://user:private@example.test", "https://example.test/?sig=private",
                "C:\\Users\\me", "/home/me", "file:///private", "\\\\host\\secret", "<<<DRAFT>>>", "冻结原始材料：private")) {
            assertFalse(StudioSubmissionModel.safe(longText + privateText), privateText);
            assertThrows(IOException.class, () -> StudioSubmissionModel.prepare(room)
                    .send(RULES, PROMPT + privateText, preview::append, launch()));
        }
        assertThrows(IOException.class, () -> StudioSubmissionModel.prepare(room)
                .send("password=private", PROMPT, preview::append, launch()));
        assertNull(codex.pipe);
    }

    @ParameterizedTest @ValueSource(strings = {"webSearch", "commandExecution", "dynamicToolCall"})
    void unexpectedToolStopsWithoutAdoptingLaterText(String tool) {
        codex.events = """
                {"method":"item/started","params":{"threadId":"T","turnId":"A","item":{"id":"x","type":"%s"}}}
                """.formatted(tool) + STREAM + COMPLETED;
        assertThrows(IOException.class, () -> send(StudioSubmissionModel.prepare(room)));
        assertTrue(preview.isEmpty());
        assertFalse(codex.pipe.isAlive());
    }

    @ParameterizedTest @ValueSource(strings = {"", "。"})
    void neitherSplitCredentialsNorUnsafeCompletionsReachTheCaller(String ending) {
        codex.events = """
                {"method":"item/agentMessage/delta","params":{"threadId":"T","turnId":"A","delta":"pass"}}
                {"method":"item/agentMessage/delta","params":{"threadId":"T","turnId":"A","delta":"word=private%s"}}
                """.formatted(ending) + COMPLETED;
        assertThrows(IOException.class, () -> send(StudioSubmissionModel.prepare(room)));
        assertTrue(preview.isEmpty());
        codex.events = COMPLETED.replace(ANSWER, "token=private");
        var error = assertThrows(IOException.class, () -> send(StudioSubmissionModel.prepare(room)));
        assertFalse(error.getMessage().contains("private"));
        assertTrue(preview.isEmpty());
    }

    @Test void escapedMathStreamsButAPathInAnyDecodedFieldFails() throws Exception {
        var json = com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
        String math = "附信可写 \\(x\\in\\mathbb{R}\\)。";
        String response = json.writeValueAsString(java.util.Map.of("reply", math));
        String encoded = json.writeValueAsString(response);
        codex.events = STREAM.replace("\"正在起草。\"", encoded) + COMPLETED.replace("\"" + ANSWER + "\"", encoded);
        assertEquals(response, send(StudioSubmissionModel.prepare(room)));
        assertEquals(math, StudioPublicationTimeline.streamingReply(preview.toString()));
        for (String secret : java.util.List.of("\\\\server\\private", "token=private", "C:\\Users\\private")) {
            String unsafe = json.writeValueAsString(java.util.Map.of("reply", math, "extra", secret))
                    .replace("private", "pri\\u0076ate").replace("token", "\\u0074oken");
            codex.events = COMPLETED.replace("\"" + ANSWER + "\"", json.writeValueAsString(unsafe));
            assertThrows(IOException.class, () -> send(StudioSubmissionModel.prepare(room)));
        }
    }

    @Test void nativeRetryReplacesTheOldPreviewWithoutStartingAnotherTurn() throws Exception {
        codex.events = """
                {"method":"item/agentMessage/delta","params":{"threadId":"T","turnId":"A","delta":"First. unfinished"}}
                {"method":"error","params":{"threadId":"T","turnId":"A","willRetry":true}}
                """ + STREAM + COMPLETED;
        String answer = StudioSubmissionModel.prepare(room).send(RULES, PROMPT, new ResponseActivity() {
            @Override public void accept(String part) { preview.append(part); }
            @Override public void activity(Phase phase) {
                if (phase == Phase.RETRYING) {
                    assertEquals("First. ", preview.toString());
                    preview.setLength(0);
                }
            }
        }, launch());
        assertEquals(ANSWER, answer);
        assertEquals("正在起草。", preview.toString());
        assertThrows(IndexOutOfBoundsException.class, () -> codex.pipe.sent(2));
    }

    @Test void interruptWhileStreamingStopsTheOnlyRequest() throws Exception {
        codex.events = STREAM;
        var first = new CountDownLatch(1);
        var model = StudioSubmissionModel.prepare(room);
        var task = new FutureTask<>(() -> model.send(RULES, PROMPT, part -> first.countDown(), launch()));
        var worker = Thread.startVirtualThread(task);
        try {
            first.await();
            assertFalse(task.isDone());
        } finally {
            worker.interrupt();
            worker.join();
        }
        assertInstanceOf(InterruptedException.class, assertThrows(ExecutionException.class, task::get).getCause());
        assertFalse(codex.pipe.isAlive());
        assertThrows(IndexOutOfBoundsException.class, () -> codex.pipe.sent(2));
    }

    @Test
    @EnabledIfSystemProperty(named = "laevateinn.codex.executable", matches = ".+")
    void bundledCodexKeepsBothCorrectionsOnTheOpenTurn(@TempDir Path root) throws Exception {
        var accounts = SyntheticAccounts.restore(room.profile, ignored -> SyntheticAccounts.Refresh.OK);
        accounts.select(owner);
        room.advisor.select("gpt-5.4", "high");
        var model = StudioSubmissionModel.prepare(room);
        var posts = new LinkedBlockingQueue<HttpExchange>();
        String reminder = "请保留原始稿号。";
        String partial = """
                data: {"type":"response.created","response":{"id":"resp_old","status":"in_progress"}}

                data: {"type":"response.output_item.added","output_index":0,"item":{"type":"message","id":"msg_old","role":"assistant","phase":"final_answer","content":[]}}

                data: {"type":"response.output_text.delta","item_id":"msg_old","output_index":0,"content_index":0,"delta":"正在起草。"}

                """;
        CodexRoundProbeTest.runLocal(root, accounts.accessToken(owner), posts::add, server -> {
            var deltas = new LinkedBlockingQueue<String>();
            var result = new FutureTask<>(() -> model.send(RULES, PROMPT, deltas::add,
                    (id, state, request, choice, search) -> SyntheticDiscussion.bind(accounts, id,
                            state.resolve(id.toString()), request, new RuleLoader(root.resolve("unused")), server)));
            Thread.startVirtualThread(result);
            try (var first = posts.poll(10, TimeUnit.SECONDS)) {
                assertNotNull(first);
                CodexRoundProbeTest.checkRequest(root, JSON.readTree(first.getRequestBody()), RULES, PROMPT);
                CodexRoundProbeTest.stream(first, partial);
                assertEquals("正在起草。", deltas.poll(10, TimeUnit.SECONDS));
                assertTrue(model.canSteer());
                model.steer(CORRECTION);
                try (var second = posts.poll(10, TimeUnit.SECONDS)) {
                    assertNotNull(second);
                    CodexRoundProbeTest.checkRequest(root, JSON.readTree(second.getRequestBody()), RULES, PROMPT, CORRECTION);
                    CodexRoundProbeTest.stream(second, partial.replace("正在起草", "正在修改"));
                    assertEquals("正在修改。", deltas.poll(10, TimeUnit.SECONDS));
                    assertTrue(model.canSteer());
                    model.steer(reminder);
                    try (var last = posts.poll(10, TimeUnit.SECONDS)) {
                        assertNotNull(last);
                        CodexRoundProbeTest.checkRequest(root, JSON.readTree(last.getRequestBody()),
                                RULES, PROMPT, CORRECTION, reminder);
                        CodexRoundProbeTest.stream(last, CodexWebSearchProbeTest.chatResponse(ANSWER, null, null));
                    }
                }
                assertEquals(ANSWER, result.get(10, TimeUnit.SECONDS));
                assertFalse(model.canSteer());
                assertFalse(server.connected());
                assertTrue(posts.isEmpty());
            } finally {
                result.cancel(true);
            }
        });
    }

    @Test
    @EnabledIfSystemProperty(named = "laevateinn.codex.executable", matches = ".+")
    void bundledCodexSendsOnlyReviewedTextWithNoSearchOrLocalTools(@TempDir Path root) throws Exception {
        var accounts = SyntheticAccounts.restore(room.profile, ignored -> SyntheticAccounts.Refresh.OK);
        accounts.select(owner);
        String token = accounts.accessToken(owner);
        var posts = new CopyOnWriteArrayList<JsonNode>();
        room.advisor.select("gpt-5.4", "high");
        var model = StudioSubmissionModel.prepare(room);
        CodexRoundProbeTest.runLocal(root, token, exchange -> {
            try (exchange) {
                posts.add(JSON.readTree(exchange.getRequestBody()));
                CodexRoundProbeTest.stream(exchange, CodexWebSearchProbeTest.chatResponse(ANSWER, null, null));
            }
        }, server -> {
            String answer = model.send(RULES, PROMPT, preview::append, (id, state, request, choice, search) -> {
                assertEquals(owner, id);
                assertFalse(search);
                return SyntheticDiscussion.bind(accounts, id, state.resolve(id.toString()), request,
                        new RuleLoader(root.resolve("unused")), server);
            });
            assertEquals(ANSWER, answer);
            assertFalse(server.connected());
        });
        assertEquals(ANSWER, preview.toString());
        assertEquals(1, posts.size());
        assertFalse(posts.getFirst().toString().contains(token));
        CodexRoundProbeTest.checkRequest(root, posts.getFirst(), RULES, PROMPT);
    }
}
