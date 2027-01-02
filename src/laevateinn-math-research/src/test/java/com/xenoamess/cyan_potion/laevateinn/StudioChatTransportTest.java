package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.BooleanNode;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexAppServer;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexConversation.Binding;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexRoundProbeTest;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexWebSearchProbeTest;
import com.xenoamess.cyan_potion.laevateinn.inference.ChatTurns.Turn;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.researchagent.SyntheticCodexCheck;
import com.xenoamess.cyan_potion.laevateinn.researchagent.SyntheticDiscussion;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static com.xenoamess.cyan_potion.laevateinn.StudioExecution.Feature.CHAT;
import static com.xenoamess.cyan_potion.laevateinn.StudioExecution.Mode.DIRECT;
import static com.xenoamess.cyan_potion.laevateinn.codex.CodexRoundProbeTest.runLocal;
import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.glfw.GLFW.GLFW_KEY_ENTER;

/** Exercise Codex stdio with synthetic grants and either an in-memory process or a native loopback server. */
@Timeout(30)
final class StudioChatTransportTest {
    private static final Advisor.Choice CHOICE = new Advisor.Choice("chosen", "high");
    private static final String QUESTION = "那正方形呢？";
    private static final String ANSWER = "正方形有四条边。";
    private static final String HISTORY_ACK = "{\"id\":2,\"result\":{}}";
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
        owner = advisor.addAccount("合成甲");
        login();
        room.chat.open(room);
        codex.events = """
                {"method":"item/agentMessage/delta","params":{"threadId":"T","turnId":"A","delta":"临时片段"}}
                {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"m","phase":"final_answer","text":"正方形有四条边。"}}}
                {"method":"turn/completed","params":{"threadId":"T","turn":{"id":"A","status":"completed","items":[]}}}
                """;
    }

    private void login() throws Exception {
        var advisor = room.advisor;
        advisor.login(owner);
        assertTrue(advisor.followPriority());
        advisor.seedModels(advisor.profiles().getFirst(), List.of(
                new Model("gpt-6-astra", "Account default", List.of("xhigh")),
                new Model("gpt-5.4", "Native chat", List.of("high")),
                new Model("chosen", "Chat", List.of("high", "xhigh"))));
    }

    @AfterEach void close() {
        if (room != null) room.close();
        if (direct != null) direct.stop(0);
        assertEquals(0, directCalls.get(), "Never fall back to a direct request");
    }

    private void approve() throws IOException {
        room.chat.approved = new StudioChatTransport.Approval(
                StudioConsent.previewAccount(room.advisor.profiles()), room.execution.mode(CHAT), false);
    }

    private String send(List<Turn> history) throws Exception {
        return send(history, preview::append);
    }

    private String send(List<Turn> history, Consumer<String> listener) throws Exception {
        return send(history, listener, false);
    }

    private String send(List<Turn> history, Consumer<String> listener, boolean expectedSearch) throws Exception {
        return StudioChatTransport.send(room, owner, history, QUESTION, CHOICE, listener, launcher(expectedSearch)).text();
    }

    private StudioChatTransport.Codex launcher(boolean expectedSearch) {
        return (id, state, request, choice, search) -> {
            assertEquals(expectedSearch, search);
            assertEquals(owner, id);
            var accounts = SyntheticAccounts.restore(room.profile, ignored -> SyntheticAccounts.Refresh.OK);
            accounts.select(id);
            return codex.bindRequest(accounts, id, room.profile.resolve("unused"), state.resolve(id.toString()), request,
                    new RuleLoader(room.profile.resolve("no-paper-rules")), choice.slug(), choice.effort(), search,
                    ignored -> {});
        };
    }

    @Test void onlyApprovedCompletePairsAreSentToAFreshToolFreeThread() throws Exception {
        assertTrue(room.execution.codex(CHAT));
        var settings = room.advisor.resolveChoice(null);
        var history = List.of(new Turn("你会数边吗？", "会的。"),
                new Turn("三角形呢？", "三条边。\n例子里有引号 \"question\"。"));
        approve();
        codex.historyReply = HISTORY_ACK;
        assertEquals(ANSWER, send(history));
        assertEquals("临时片段", preview.toString());
        var thread = codex.pipe.sent(0).path("params");
        assertEquals(BooleanNode.FALSE, thread.path("ephemeral"));
        assertEquals("chosen", thread.path("model").asText());
        assertEquals(Advisor.CHAT, thread.path("baseInstructions").asText());
        assertFalse(thread.has("experimentalRawEvents"));
        var injection = codex.pipe.sent(1);
        assertEquals("thread/inject_items", injection.path("method").asText());
        assertEquals("T", injection.at("/params/threadId").asText());
        var items = injection.at("/params/items");
        assertEquals(2 * history.size(), items.size());
        for (int i = 0; i < items.size(); i++) {
            var item = items.get(i);
            var pair = history.get(i / 2);
            boolean user = i % 2 == 0;
            assertEquals("message", item.path("type").asText());
            assertEquals(user ? "user" : "assistant", item.path("role").asText());
            assertEquals(1, item.path("content").size());
            assertEquals(user ? "input_text" : "output_text", item.at("/content/0/type").asText());
            assertEquals(user ? pair.question() : pair.answer(), item.at("/content/0/text").asText());
        }
        assertEquals("turn/start", codex.pipe.sent(2).path("method").asText());
        var turn = codex.pipe.sent(2).path("params");
        assertEquals("high", turn.path("effort").asText());
        assertFalse(turn.at("/sandboxPolicy/networkAccess").asBoolean(true));
        assertEquals(1, turn.path("input").size());
        assertEquals(QUESTION, turn.at("/input/0/text").asText());
        var first = codex.pipe;
        assertTrue(first.isAlive());
        first.send("{\"id\":4,\"result\":{\"turn\":{\"id\":\"B\"}}}\n"
                + codex.events.replace("\"A\"", "\"B\""));
        var continued = new ArrayList<>(history);
        continued.add(new Turn(QUESTION, ANSWER));
        approve();
        assertEquals(ANSWER, send(continued));
        assertSame(first, codex.pipe);
        assertEquals("turn/start", first.sent(3).path("method").asText());
        assertEquals(QUESTION, first.sent(3).at("/params/input/0/text").asText());
        codex.historyReply = null;
        approve();
        assertEquals(ANSWER, send(List.of()));
        assertNotSame(first, codex.pipe);
        assertFalse(first.isAlive());
        assertEquals(QUESTION, codex.pipe.sent(1).at("/params/input/0/text").asText());
        assertEquals(settings, room.advisor.resolveChoice(null));
    }

    @Test void nativeQueueGuardSurvivesThePreviewWrappersAndAnIdleProcessCannotBeBorrowed() throws Exception {
        approve();
        String completed = codex.events;
        codex.events = """
                {"method":"thread/queue/changed","params":{"threadId":"T"}}
                {"id":3,"result":{"data":[{"id":"q","clientUserMessageId":"private","input":[]}],"nextCursor":null}}
                """ + completed;
        var guards = new ArrayList<java.util.function.BooleanSupplier>();
        var labels = new ArrayList<String>();
        assertEquals(ANSWER, send(List.of(), new ResponseActivity() {
            @Override public void activity(Phase phase) { }
            @Override public void accept(String text) { }
            @Override public void nativeQueue(java.util.function.BooleanSupplier clear) { guards.add(clear); }
            @Override public void chatActivity(String action, String detail) { labels.add(detail); }
        }));
        assertEquals(1, guards.size());
        assertFalse(guards.getFirst().getAsBoolean());
        var first = codex.pipe;
        assertFalse(first.isAlive());
        assertTrue(labels.contains("原生队列有待发消息，请核对草稿"));
        assertFalse(labels.toString().contains("private"));
        assertTrue(room.language.texts().setLanguage("en"));
        assertEquals("Native messages pending. Review your draft.",
                room.language.caption("原生队列有待发消息，请核对草稿"));
        assertTrue(room.language.texts().setLanguage("zh-CN"));
        assertEquals("原生队列有待发消息，请核对草稿", room.language.caption("原生队列有待发消息，请核对草稿"));

        // A new explicit approval uses only the completed user/assistant text.
        approve();
        codex.events = completed;
        codex.historyReply = HISTORY_ACK;
        assertEquals(ANSWER, send(List.of(new Turn(QUESTION, ANSWER))));
        assertNotSame(first, codex.pipe);
        assertRestored(QUESTION, ANSWER);
        assertFalse(guards.getFirst().getAsBoolean());
    }

    @Test void anotherQuestionUsesOneNativeThreadWithoutReplayingTheHistoryAsJson() throws Exception {
        approve();
        assertEquals(ANSWER, send(List.of()));
        var first = codex.pipe;
        first.send("{\"id\":3,\"result\":{\"turn\":{\"id\":\"B\"}}}\n"
                + codex.events.replace("\"A\"", "\"B\""));
        approve();
        assertEquals(ANSWER, send(List.of(new Turn(QUESTION, ANSWER))));
        assertSame(first, codex.pipe);
        assertEquals("turn/start", first.sent(2).path("method").asText());
        assertEquals("T", first.sent(2).at("/params/threadId").asText());
        assertEquals(QUESTION, first.sent(2).at("/params/input/0/text").asText());
        room.chat.clear();
        assertFalse(first.isAlive());
    }

    @Test void onlySettingsInEffectAtSendDecideWhetherToReuseOrRestoreTheConversation() throws Exception {
        var chat = room.chat;
        var dialogue = chat.dialogue;
        dialogue.choice(CHOICE);
        chat.press(room, "chat_search");
        assertFalse(dialogue.autoSearch());
        followUp("第一问");
        var original = codex.pipe;

        // Changing a selection and reverting it before sending should cost no thread restart.
        chat.press(room, "chat_search");
        chat.press(room, "chat_search");
        dialogue.choice(new Advisor.Choice("gpt-5.4", "high"), true);
        dialogue.choice(CHOICE, true);
        original.send("{\"id\":3,\"result\":{\"turn\":{\"id\":\"B\"}}}\n"
                + codex.events.replace("\"A\"", "\"B\""));
        followUp("第二问");
        assertSame(original, codex.pipe);
        assertEquals("turn/start", original.sent(2).path("method").asText());

        chat.press(room, "chat_search");
        assertTrue(dialogue.autoSearch());
        followUp("重新检索");
        assertFalse(original.isAlive());
        var searching = codex.pipe;
        assertEquals(Advisor.CHAT_SEARCH, searching.sent(0).at("/params/baseInstructions").asText());
        assertRestored("第一问", ANSWER, "第二问", ANSWER);

        dialogue.choice(new Advisor.Choice("chosen", "xhigh"), true);
        followUp("换个强度");
        assertFalse(searching.isAlive());
        assertEquals("xhigh", codex.pipe.sent(2).at("/params/effort").asText());
        assertRestored("第一问", ANSWER, "第二问", ANSWER, "重新检索", ANSWER);

        assertTrue(dialogue.completed(room, dialogue.begin(room, "隔离本轮"), "password: hidden"));
        assertTrue(dialogue.context().isEmpty());
        chat.press(room, "chat_search");
        followUp("缺口后的新问题");
        assertEquals("turn/start", codex.pipe.sent(1).path("method").asText());
        assertEquals("缺口后的新问题", codex.pipe.sent(1).at("/params/input/0/text").asText());
        assertEquals(1, dialogue.context().size());
    }

    private void followUp(String question) throws Exception {
        var dialogue = room.chat.dialogue;
        assertFalse(dialogue.needsConsent(room));
        var ticket = dialogue.begin(room, question);
        room.chat.approved = new StudioChatTransport.Approval(StudioConsent.previewAccount(room.advisor.profiles()),
                room.execution.mode(CHAT), dialogue.autoSearch(), dialogue.current());
        codex.historyReply = dialogue.context().isEmpty() ? null : HISTORY_ACK;
        var result = StudioChatTransport.send(room, owner, dialogue.context(), question, dialogue.choice(),
                preview::append, launcher(dialogue.autoSearch()));
        assertTrue(dialogue.completed(room, ticket, result.text(), result.searchSources()));
        room.chat.approved = null;
    }

    private void assertRestored(String... expected) throws IOException {
        var injection = codex.pipe.sent(1);
        assertEquals("thread/inject_items", injection.path("method").asText());
        var items = injection.at("/params/items");
        assertEquals(expected.length, items.size());
        for (int i = 0; i < expected.length; i++) {
            assertEquals(i % 2 == 0 ? "user" : "assistant", items.get(i).path("role").asText());
            assertEquals(expected[i], items.get(i).at("/content/0/text").asText());
        }
    }

    @Test void anotherConversationCannotBorrowAThreadWithIdenticalText() throws Exception {
        approve();
        assertEquals(ANSWER, send(List.of()));
        var first = codex.pipe;
        room.chat.approved = new StudioChatTransport.Approval(
                StudioConsent.previewAccount(room.advisor.profiles()), room.execution.mode(CHAT), false, 45);
        codex.historyReply = HISTORY_ACK;
        assertEquals(ANSWER, send(List.of(new Turn(QUESTION, ANSWER))));
        assertNotSame(first, codex.pipe);
        assertFalse(first.isAlive());
    }

    @Test void explicitRestoreIsBoundToTheOriginalConversationHistoryAndRoute() throws Exception {
        approve();
        var grant = room.chat.approved;
        var history = List.of(new Turn(QUESTION, ANSWER));
        var settings = StudioThreadBackend.settings(room, grant.account(), CHOICE, false, grant.startedAt());
        var binding = new Binding(UUID.randomUUID(), UUID.randomUUID(), "a".repeat(64), settings);
        var conversation = room.chat.conversation;
        conversation.restore(binding, grant.thread(), history);
        assertThrows(StudioChatTransport.Unavailable.class, () -> send(List.of()));
        conversation.restore(binding, grant.thread() + 1, history);
        assertThrows(StudioChatTransport.Unavailable.class, () -> send(history));
        conversation.restore(binding, grant.thread(), history);
        room.chat.approved = new StudioChatTransport.Approval(grant.account(), grant.mode(), false, grant.thread(),
                List.of(), null, grant.startedAt().plusSeconds(1), grant.capabilities());
        assertThrows(StudioChatTransport.Unavailable.class, () -> send(history));
        conversation.restore(binding, grant.thread(), history);
        room.execution.save(CHAT, DIRECT);
        approve();
        assertDoesNotThrow(() -> room.chat.approved.verify(room, owner, CHOICE));
        assertThrows(StudioChatTransport.Unavailable.class, () -> send(history));
        assertNull(codex.pipe);
        assertTrue(preview.isEmpty());
    }

    @Test void enablingAnExtensionRequiresAFreshApprovalAndAFreshProcess() throws Exception {
        approve();
        assertEquals(ANSWER, send(List.of()));
        var first = codex.pipe;
        approve();
        var grant = room.chat.approved;
        var history = List.of(new Turn(QUESTION, ANSWER));
        try (var scope = new StudioExtensionScope(room)) {
            field(room.extensions, "scope", scope);
            scope.authorize(true, grant.capabilities().addons());
            assertTrue(room.extensions.capabilities().multiAgent());
            assertThrows(StudioChatTransport.Unavailable.class, () -> send(history));
            room.chat.approved = new StudioChatTransport.Approval(grant.account(), grant.mode(), false, grant.thread(),
                    List.of(), null, grant.startedAt(), room.extensions.capabilities());
            codex.historyReply = HISTORY_ACK;
            assertEquals(ANSWER, send(history));
            assertNotSame(first, codex.pipe);
            assertFalse(first.isAlive());
            assertRestored(QUESTION, ANSWER);
            assertNull(room.chat.conversation.binding(room.chat.approved));
        }
    }

    @Test void anExplicitGrantCannotBeReplacedByAnEqualGrantAtDispatch() throws Exception {
        approve();
        var captured = room.chat.approved;
        approve();
        assertEquals(captured, room.chat.approved);
        assertNotSame(captured, room.chat.approved);
        var unavailable = assertThrows(StudioChatTransport.Unavailable.class, () ->
                StudioChatTransport.send(room, owner, List.of(), QUESTION, CHOICE, preview::append,
                        captured, new StudioChatTransport.Conversation()));
        assertTrue(unavailable.getMessage().contains("请重新核对后发送"));
        assertTrue(preview.isEmpty());
    }

    @Test void explicitConversationsKeepSeparateProcessesAndReuseOnlyTheirOwnHistory() throws Exception {
        var other = new StudioChatTransport.Conversation();
        var requests = new ArrayList<UUID>();
        StudioChatTransport.Codex launch = (id, state, request, choice, search) -> {
            requests.add(request);
            return launcher(false).open(id, state, request, choice, search);
        };
        try {
            approve();
            assertEquals(ANSWER, StudioChatTransport.send(room, owner, List.of(), QUESTION, CHOICE,
                    preview::append, launch).text());
            var first = codex.pipe;
            room.chat.approved = new StudioChatTransport.Approval(
                    StudioConsent.previewAccount(room.advisor.profiles()), room.execution.mode(CHAT), false, 45);
            assertEquals(ANSWER, StudioChatTransport.send(room, owner, List.of(), QUESTION, CHOICE,
                    preview::append, room.chat.approved, other, launch).text());
            var second = codex.pipe;
            assertNotSame(first, second);
            assertTrue(first.isAlive());
            assertTrue(second.isAlive());
            assertEquals(2, requests.size());
            assertNotEquals(requests.getFirst(), requests.getLast());
            for (var request : requests) {
                assertTrue(Files.isDirectory(room.profile.resolve("chat").resolve(owner.toString()).resolve(request.toString())));
            }
            other.close();
            assertFalse(second.isAlive());
            assertTrue(first.isAlive());
            first.send("{\"id\":3,\"result\":{\"turn\":{\"id\":\"B\"}}}\n"
                    + codex.events.replace("\"A\"", "\"B\""));
            approve();
            assertEquals(ANSWER, StudioChatTransport.send(room, owner, List.of(new Turn(QUESTION, ANSWER)),
                    QUESTION, CHOICE, preview::append, launch).text());
            assertEquals(2, requests.size());
            assertEquals("turn/start", first.sent(2).path("method").asText());
        } finally {
            other.close();
        }
    }

    @Test void rejectedSteerRestoresTheDraftAndNeverEntersTheNextQuestion() throws Exception {
        var chat = room.chat;
        chat.dialogue.choice(CHOICE);
        chat.press(room, "chat_search");
        assertFalse(chat.dialogue.autoSearch());
        var ticket = chat.dialogue.begin(room, QUESTION);
        chat.question = QUESTION;
        chat.approved = new StudioChatTransport.Approval(StudioConsent.previewAccount(room.advisor.profiles()),
                room.execution.mode(CHAT), false, chat.dialogue.current(), List.of(), null,
                chat.dialogue.startedAt(), room.extensions.capabilities());
        // Bind the same UI ticket as submit(), with an in-memory app-server instead of a live account.
        field(chat, "ticket", ticket);
        var stream = StudioChat.class.getDeclaredMethod("stream", Object.class);
        stream.setAccessible(true);
        var active = stream.invoke(chat, ticket);
        field(active, "model", CHOICE);
        field(active, "route", room.network.setting());
        var started = new CountDownLatch(1);
        String reply = codex.events;
        codex.events = reply.lines().findFirst().orElseThrow() + "\n";
        var answer = new FutureTask<>(() -> send(List.of(), ignored -> started.countDown()));
        var reader = Thread.startVirtualThread(answer);
        try {
            assertTrue(started.await(5, TimeUnit.SECONDS));
            chat.type(room, "只讲一个例子。");
            chat.key(room, GLFW_KEY_ENTER, 0);
            assertEquals("turn/steer", codex.pipe.pendingControl().path("method").textValue());
            codex.pipe.send("""
                    {"id":3,"error":{"code":-32600,"message":"private","data":{"codexErrorInfo":{"activeTurnNotSteerable":{"turnKind":"compact"}}}}}
                    """);
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (!chat.hint.contains("压缩") && System.nanoTime() < deadline) {
                chat.sync(room);
                Thread.sleep(5);
            }
            assertTrue(chat.hint.contains("压缩"), chat.hint);
            assertEquals(0, chat.queued());
            assertFalse(answer.isDone());
            chat.type(room, "正在编辑。");
            codex.pipe.send(reply);
            assertTrue(chat.complete(room, ticket, answer.get(5, TimeUnit.SECONDS), List.of()));
            assertEquals(List.of(new Turn(QUESTION, ANSWER)), chat.dialogue.turns());
            assertEquals("只讲一个例子。\n\n正在编辑。", chat.input.text());
            assertEquals(chat.input.text(), chat.dialogue.draft());
            assertFalse(chat.busy());
            assertFalse(chat.hint.contains("private"));
            assertTrue(chat.hint.contains("压缩"));
            assertTrue(room.language.texts().setLanguage("en"));
            assertTrue(room.language.caption(chat.hint).contains("compaction"));
            assertThrows(IndexOutOfBoundsException.class, () -> codex.pipe.sent(3));
        } finally {
            reader.interrupt();
        }
    }

    private static void field(Object target, String name, Object value) throws ReflectiveOperationException {
        var field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    @Test void interruptingAnExplicitTurnLeavesTheOtherIdleThreadAlive() throws Exception {
        approve();
        assertEquals(ANSWER, send(List.of()));
        var first = codex.pipe;
        var other = new StudioChatTransport.Conversation();
        var started = new CountDownLatch(1);
        codex.events = codex.events.lines().findFirst().orElseThrow() + "\n";
        var captured = new StudioChatTransport.Approval(StudioConsent.previewAccount(room.advisor.profiles()),
                room.execution.mode(CHAT), false, 45);
        room.chat.approved = captured;
        var request = new FutureTask<>(() -> StudioChatTransport.send(room, owner, List.of(), QUESTION, CHOICE,
                ignored -> started.countDown(), captured, other, launcher(false)));
        var worker = Thread.startVirtualThread(request);
        try {
            assertTrue(started.await(10, TimeUnit.SECONDS));
            worker.interrupt();
            assertInstanceOf(InterruptedException.class, assertThrows(ExecutionException.class, request::get).getCause());
            assertNotSame(first, codex.pipe);
            assertFalse(codex.pipe.isAlive());
            assertTrue(first.isAlive());
        } finally {
            worker.interrupt();
            other.close();
        }
    }

    @Test void withdrawnApprovalWithholdsHistoryAndTheNewQuestion() throws Exception {
        approve();
        codex.historyReply = HISTORY_ACK;
        codex.beforeHistory = () -> room.chat.approved = null;
        assertThrows(StudioChatTransport.Unavailable.class, () -> send(List.of(new Turn("旧问题", "旧回答"))));
        assertEquals("thread/start", codex.pipe.sent(0).path("method").asText());
        assertThrows(IndexOutOfBoundsException.class, () -> codex.pipe.sent(1));
        assertFalse(codex.pipe.isAlive());
    }

    @Test void approvalIsRecheckedBetweenRestoringHistoryAndSendingTheQuestion() throws Exception {
        approve();
        codex.historyReply = HISTORY_ACK;
        codex.beforeTurn = () -> room.chat.approved = null;
        assertHistoryStopped();
    }

    @Test void rejectedHistoryDoesNotRetryOrSendTheQuestionAlone() throws Exception {
        approve();
        codex.historyReply = "{\"id\":2,\"error\":{\"code\":-32600,\"message\":\"rejected\"}}";
        assertHistoryStopped();
    }

    @Test void unexpectedHistoryAcknowledgementStopsBeforeTheQuestion() throws Exception {
        approve();
        codex.historyReply = "{\"id\":2,\"result\":{\"turn\":{\"id\":\"A\"}}}";
        assertHistoryStopped();
    }

    private void assertHistoryStopped() throws Exception {
        assertThrows(StudioChatTransport.Unavailable.class, () -> send(List.of(new Turn("旧问题", "旧回答"))));
        assertEquals("thread/inject_items", codex.pipe.sent(1).path("method").asText());
        assertThrows(IndexOutOfBoundsException.class, () -> codex.pipe.sent(2));
        assertFalse(codex.pipe.isAlive());
        assertTrue(preview.isEmpty());
    }

    @Test void codexRetryReachesThePreviewBetweenDeltasWithoutASecondTurn() throws Exception {
        approve();
        codex.events = """
                {"method":"item/agentMessage/delta","params":{"threadId":"T","turnId":"A","delta":"旧前缀"}}
                {"method":"error","params":{"threadId":"T","turnId":"A","willRetry":true}}
                """ + codex.events;
        var events = new ArrayList<String>();
        String answer = send(List.of(), new ResponseActivity() {
            @Override public void accept(String text) { events.add(text); }
            @Override public void activity(Phase phase) {
                if (phase == Phase.RETRYING) events.add("重试");
            }
        });
        assertEquals(List.of("旧前缀", "重试", "临时片段"), events);
        assertEquals(ANSWER, answer);
        assertEquals("turn/start", codex.pipe.sent(1).path("method").asText());
        assertThrows(IndexOutOfBoundsException.class, () -> codex.pipe.sent(2));
    }

    @Test void autoSearchUsesTheSameEvidenceInstructionsAsDirectChatWithoutForcingAPageOpen() throws Exception {
        room.chat.approved = new StudioChatTransport.Approval(
                StudioConsent.previewAccount(room.advisor.profiles()), room.execution.mode(CHAT), true);
        assertEquals(ANSWER, send(List.of(), preview::append, true));
        String instructions = codex.pipe.sent(0).at("/params/baseInstructions").asText();
        assertEquals(Advisor.CHAT_SEARCH, instructions);
        assertTrue(instructions.contains("说明尚未核对原文"));
        assertFalse(instructions.contains("答复前须用"));
    }

    @Test
    @EnabledIfSystemProperty(named = "laevateinn.codex.executable", matches = ".+")
    void nativeRestoreContinuesInANewProcessWithoutDuplicatingTheFirstTurn(@TempDir Path root) throws Exception {
        var accounts = SyntheticAccounts.restore(room.profile, ignored -> SyntheticAccounts.Refresh.OK);
        accounts.select(owner);
        var posts = new CopyOnWriteArrayList<JsonNode>();
        HttpHandler responses = exchange -> {
            try (exchange) {
                posts.add(JSON.readTree(exchange.getRequestBody()));
                CodexRoundProbeTest.stream(exchange, CodexWebSearchProbeTest.chatResponse(
                        "Synthetic answer " + posts.size(), null, null));
            }
        };
        var dialogue = room.chat.dialogue;
        dialogue.toggleSearch();
        var conversation = room.chat.conversation;
        Binding original = null;
        for (int n : List.of(1, 2)) {
            var requestId = UUID.randomUUID();
            runLocal(root.resolve(requestId.toString()), accounts.accessToken(owner), false, responses, server ->
                    nativeTurn(root, (id, state, request, model, search) ->
                            SyntheticDiscussion.bind(accounts, id, state.resolve(id.toString()), request,
                                    new RuleLoader(root.resolve("unused")), server, search), posts, n, false));
            var binding = conversation.binding(room.chat.approved);
            assertNotNull(binding);
            assertEquals(requestId, binding.request());
            conversation.close();
            if (original == null) {
                original = binding;
                conversation.restore(binding, dialogue.current(), dialogue.context());
            } else assertEquals(original.thread(), binding.thread());
        }
        assertEquals(2, posts.size());
    }

    @Test
    @EnabledIfSystemProperty(named = "laevateinn.codex.executable", matches = ".+")
    void nativeChatReplacesTheThreadWhenSearchChangesAndRestoresOnlyText(@TempDir Path root) throws Exception {
        var accounts = SyntheticAccounts.restore(room.profile, ignored -> SyntheticAccounts.Refresh.OK);
        accounts.select(owner);
        var token = accounts.accessToken(owner);
        var posts = new CopyOnWriteArrayList<JsonNode>();
        HttpHandler responses = exchange -> {
            try (exchange) {
                posts.add(JSON.readTree(exchange.getRequestBody()));
                int n = posts.size();
                boolean search = n == 1 || n == 4;
                CodexRoundProbeTest.stream(exchange, CodexWebSearchProbeTest.chatResponse("Synthetic answer " + n,
                        search ? "https://example.test/opened-" + n : null,
                        search ? "https://example.test/cited-" + n : null));
            }
        };
        var servers = new ArrayDeque<CodexAppServer>();
        StudioChatTransport.Codex launch = (id, state, request, choice, search) -> {
            assertEquals(owner, id);
            assertEquals(room.chat.dialogue.autoSearch(), search);
            return SyntheticDiscussion.bind(accounts, id, state.resolve(id.toString()), request,
                    new RuleLoader(root.resolve("unused")), servers.remove(), search);
        };
        runLocal(root.resolve("first"), token, true, responses, first ->
                runLocal(root.resolve("disabled"), token, false, responses, disabled ->
                        runLocal(root.resolve("enabled"), token, true, responses, enabled -> {
                            servers.addAll(List.of(first, disabled, enabled));
                            var dialogue = room.chat.dialogue;
                            nativeTurn(root, launch, posts, 1, true);
                            assertTrue(first.connected());

                            // Leave the parked process in place so the transport must enforce the change.
                            dialogue.toggleSearch();
                            nativeTurn(root, launch, posts, 2, false);
                            assertFalse(first.connected());
                            assertTrue(disabled.connected());
                            assertThrows(IllegalStateException.class, () -> disabled.injectChatHistory(dialogue.context()));
                            nativeTurn(root, launch, posts, 3, false);
                            assertTrue(disabled.connected());

                            dialogue.toggleSearch();
                            nativeTurn(root, launch, posts, 4, true);
                            assertFalse(disabled.connected());
                            assertTrue(enabled.connected());
                            assertTrue(servers.isEmpty());
                            assertEquals("https://example.test/opened-1", dialogue.sources(0).getFirst());
                        })));
    }

    private void nativeTurn(Path root, StudioChatTransport.Codex launch, List<JsonNode> posts, int n, boolean search)
            throws Exception {
        var dialogue = room.chat.dialogue;
        assertEquals(search, dialogue.autoSearch());
        room.chat.approved = new StudioChatTransport.Approval(StudioConsent.previewAccount(room.advisor.profiles()),
                room.execution.mode(CHAT), dialogue.autoSearch(), dialogue.current(), List.of(), null,
                dialogue.startedAt(), room.extensions.capabilities());
        var question = "Question " + n;
        var history = List.copyOf(dialogue.context());
        assertEquals(n - 1, history.size());
        var ticket = dialogue.begin(room, question);
        var opened = new ArrayList<String>();
        var result = StudioChatTransport.send(room, owner, history, question, new Advisor.Choice("gpt-5.4", "high"),
                new ResponseActivity() {
                    @Override public void activity(Phase phase) {
                        if (phase == Phase.SEARCHING || phase == Phase.SEARCHED) assertTrue(search);
                    }
                    @Override public void chatOpenedPages(List<String> pages) { opened.addAll(pages); }
                    @Override public void accept(String text) { }
                }, launch);
        assertEquals("Synthetic answer " + n, result.text());
        assertEquals(search ? List.of("https://example.test/opened-" + n) : List.of(), opened);
        assertEquals(search ? List.of("https://example.test/opened-" + n, "https://example.test/cited-" + n)
                : List.of(), result.searchSources());
        dialogue.openedPages(ticket, opened);
        assertTrue(dialogue.completed(room, ticket, result.text(), result.searchSources()));
        assertEquals(result.searchSources(), dialogue.sources(n - 1));
        assertEquals(n, posts.size());
        var request = posts.getLast();
        assertFalse(request.toString().contains("example.test"));
        assertFalse(request.hasNonNull("previous_response_id") || request.hasNonNull("conversation"));
        CodexRoundProbeTest.checkRestoredChatRequest(root, request, search, history,
                new Message(search ? Advisor.CHAT_SEARCH : Advisor.CHAT, question));
    }

    @Test void failedTurnsExplainTheServiceStatusInBothLanguagesWithoutLeakingTheDiagnostic() throws Exception {
        for (String language : List.of("zh-CN", "en")) {
            assertTrue(room.language.texts().setLanguage(language));
            approve();
            codex.events = """
                    {"method":"turn/completed","params":{"threadId":"T","turn":{"id":"A","status":"failed","items":[],\
                    "error":{"message":"private","codexErrorInfo":{"httpConnectionFailed":{"httpStatusCode":402}}}}}}
                    """;
            var failure = assertThrows(StudioChatTransport.Unavailable.class, () -> send(List.of()));
            assertEquals(language.equals("en") ? "The service rejected this request. · HTTP 402"
                    : "服务拒绝了本次请求。 · HTTP 402", failure.getMessage());
            assertEquals(language.equals("en") ? "The service switched models · gpt-5.4 → gpt-6-astra"
                            : "服务已改用其他模型 · gpt-5.4 → gpt-6-astra",
                    StudioActivityStyle.codexDetail(room.language, "服务已改用其他模型 · gpt-5.4 → gpt-6-astra"));
            assertTrue(room.chat.dialogue.turns().isEmpty());
        }
    }

    @Test void aSearchEventStopsTheChatWithoutAdoptingTheRestOfTheReply() throws Exception {
        approve();
        codex.events = """
                {"method":"item/started","params":{"threadId":"T","turnId":"A","item":{"id":"ws","type":"webSearch"}}}
                """ + codex.events;
        var failure = assertThrows(StudioChatTransport.Unavailable.class, () -> send(List.of()));
        assertTrue(failure.getMessage().contains("游戏未另起一轮"));
        assertFalse(codex.pipe.isAlive());
        assertTrue(preview.isEmpty());
    }

    @Test void changingTheRouteInAnotherWindowDuringStartupWithholdsTheTurn() throws Exception {
        approve();
        codex.beforeTurn = () -> assertDoesNotThrow(() -> new StudioExecution(room.profile).save(CHAT, DIRECT));
        assertThrows(StudioChatTransport.Unavailable.class, () -> send(List.of()));
        assertEquals("thread/start", codex.pipe.sent(0).path("method").asText());
        assertThrows(IndexOutOfBoundsException.class, () -> codex.pipe.sent(1));
        assertTrue(preview.isEmpty());
    }

    @Test void aNewGrantForTheSameRegistrationCannotInheritApproval() throws Exception {
        approve();
        room.advisor.logout(owner);
        login();
        assertThrows(IOException.class, () -> send(List.of()));
        assertNull(codex.pipe);
    }

    @Test void paperContentAndStaleRoutesAreBlockedBeforeStartingTheWorkerRequest() throws Exception {
        approve();
        assertThrows(StudioChatTransport.Unavailable.class,
                () -> send(List.of(new Turn("旧问题", "<<<DRAFT>>>"))));
        room.execution.save(CHAT, DIRECT);
        assertThrows(StudioChatTransport.Unavailable.class, () -> send(List.of()));
        assertNull(codex.pipe);
    }

    @Test void aDirectApprovalCannotOverrideTheSelectedCodexRoute() throws Exception {
        assertTrue(room.execution.codex(CHAT));
        room.chat.approved = new StudioChatTransport.Approval(
                StudioConsent.previewAccount(room.advisor.profiles()), DIRECT, false);
        assertThrows(StudioChatTransport.Unavailable.class, () -> send(List.of()));
        assertNull(codex.pipe);
    }

    @Test void anExternalRouteChangeKeepsTheDraftOnScreenBeforeDispatch() throws Exception {
        room.chatText(QUESTION);
        new StudioExecution(room.profile).save(CHAT, DIRECT);
        room.chatKey(GLFW_KEY_ENTER, 0);
        assertFalse(room.chat.busy());
        assertTrue(room.chat.hint.contains("推理设置"));
        assertEquals(QUESTION, room.chat.input.text());
        assertTrue(room.chat.dialogue.turns().isEmpty());
    }

    @Test void anUnavailableBinaryKeepsTheDraftWithoutSendingToTheOtherRoute() throws Exception {
        StudioUsageNotice.remember(room.profile);
        room.chatText(QUESTION);
        room.chatKey(GLFW_KEY_ENTER, 0);
        while (room.chat.busy()) {
            room.tick();
            Thread.sleep(5);
        }
        assertTrue(room.chat.hint.contains("检查 Codex"), () -> room.chat.hint);
        assertFalse(room.chat.hint.contains("直连"));
        assertEquals(QUESTION, room.chat.input.text());
        assertTrue(room.chat.dialogue.turns().isEmpty());
        assertNull(room.chat.approved);
    }
}
