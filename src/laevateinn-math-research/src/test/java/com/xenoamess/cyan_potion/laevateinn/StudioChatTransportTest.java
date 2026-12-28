package com.xenoamess.cyan_potion.laevateinn;

import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.inference.ChatTurns.Turn;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.researchagent.SyntheticCodexCheck;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static com.xenoamess.cyan_potion.laevateinn.StudioExecution.Feature.CHAT;
import static com.xenoamess.cyan_potion.laevateinn.StudioExecution.Mode.DIRECT;
import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.glfw.GLFW.GLFW_KEY_ENTER;

/** Exercise the actual Codex stdio protocol with an in-memory process and synthetic grant. */
@Timeout(30)
final class StudioChatTransportTest {
    private static final Advisor.Choice CHOICE = new Advisor.Choice("chosen", "high");
    private static final String QUESTION = "那正方形呢？";
    private static final String ANSWER = "正方形有四条边。";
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
        return StudioChatTransport.send(room, owner, history, QUESTION, CHOICE, listener,
                (id, state, request, choice, search) -> {
                    assertEquals(expectedSearch, search);
                    assertEquals(owner, id);
                    var accounts = SyntheticAccounts.restore(room.profile, ignored -> SyntheticAccounts.Refresh.OK);
                    accounts.select(id);
                    return codex.bindRequest(accounts, id, room.profile.resolve("unused"), state.resolve(id.toString()), request,
                            new RuleLoader(room.profile.resolve("no-paper-rules")), choice.slug(), choice.effort(), search,
                            ignored -> {});
                }).text();
    }

    @Test void onlyApprovedCompletePairsAreSentToAFreshToolFreeThread() throws Exception {
        assertTrue(room.execution.codex(CHAT));
        var settings = room.advisor.resolveChoice(null);
        var history = List.of(new Turn("你会数边吗？", "会的。"),
                new Turn("三角形呢？", "三条边。\n例子里有引号 \"question\"。"));
        approve();
        assertEquals(ANSWER, send(history));
        assertEquals("临时片段", preview.toString());
        var thread = codex.pipe.sent(0).path("params");
        assertTrue(thread.path("ephemeral").asBoolean());
        assertEquals("chosen", thread.path("model").asText());
        assertTrue(thread.path("baseInstructions").asText().startsWith(Advisor.CHAT));
        assertFalse(thread.has("experimentalRawEvents"));
        var turn = codex.pipe.sent(1).path("params");
        assertEquals("high", turn.path("effort").asText());
        assertFalse(turn.at("/sandboxPolicy/networkAccess").asBoolean(true));
        assertEquals(1, turn.path("input").size());
        var input = JSON.readTree(turn.at("/input/0/text").asText());
        assertEquals(2, input.size());
        assertEquals(QUESTION, input.path("question").asText());
        assertEquals(history.size(), input.path("history").size());
        for (int i = 0; i < history.size(); i++) {
            var pair = input.path("history").get(i);
            assertEquals(2, pair.size());
            assertEquals(history.get(i).question(), pair.path("user").asText());
            assertEquals(history.get(i).answer(), pair.path("assistant").asText());
        }
        var first = codex.pipe;
        assertTrue(first.isAlive());
        approve();
        assertEquals(ANSWER, send(List.of()));
        assertNotSame(first, codex.pipe);
        assertFalse(first.isAlive());
        assertEquals(QUESTION, codex.pipe.sent(1).at("/params/input/0/text").asText());
        assertEquals(settings, room.advisor.resolveChoice(null));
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

    @Test void anotherConversationCannotBorrowAThreadWithIdenticalText() throws Exception {
        approve();
        assertEquals(ANSWER, send(List.of()));
        var first = codex.pipe;
        room.chat.approved = new StudioChatTransport.Approval(
                StudioConsent.previewAccount(room.advisor.profiles()), room.execution.mode(CHAT), false, 45);
        assertEquals(ANSWER, send(List.of(new Turn(QUESTION, ANSWER))));
        assertNotSame(first, codex.pipe);
        assertFalse(first.isAlive());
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

    @Test void anExternalRouteChangeKeepsTheDraftOnScreenBeforeDispatch() throws Exception {
        room.chatText(QUESTION);
        new StudioExecution(room.profile).save(CHAT, DIRECT);
        room.chatKey(GLFW_KEY_ENTER, 0);
        assertFalse(room.chat.busy());
        assertTrue(room.chat.hint.contains("推理通道"));
        assertEquals(QUESTION, room.chat.input.text());
        assertTrue(room.chat.dialogue.turns().isEmpty());
    }

    @Test void anUnavailableBinaryKeepsTheDraftWithoutSendingToTheOtherRoute() throws Exception {
        room.chatText(QUESTION);
        room.chatKey(GLFW_KEY_ENTER, 0);
        while (room.chat.busy()) {
            room.tick();
            Thread.sleep(5);
        }
        assertTrue(room.chat.hint.contains("Codex"), () -> room.chat.hint);
        assertEquals(QUESTION, room.chat.input.text());
        assertTrue(room.chat.dialogue.turns().isEmpty());
        assertNull(room.chat.approved);
    }
}
