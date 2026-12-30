package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.codex.SyntheticCodexPipe;
import com.xenoamess.cyan_potion.laevateinn.inference.ChatTurns.Turn;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.researchagent.IdleChatProbe;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static com.xenoamess.cyan_potion.laevateinn.StudioExecution.Feature.CHAT;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(20)
class StudioIdleChatRenewalTest {
    private static final Advisor.Choice CHOICE = new Advisor.Choice("chosen", "high");
    private static final Turn FIRST = new Turn("正方形有几条边？", "四条边。");
    private static final Turn NEXT = new Turn("那五边形呢？", "五条边。");

    enum Token { VALID, EXPIRED_WHILE_IDLE, EXPIRED_DURING_RETRY }

    private static String reply(String thread, String turn, Turn pair) {
        String retry = pair == NEXT ? """
                {"method":"error","params":{"threadId":"%s","turnId":"%s","willRetry":true}}
                """.formatted(thread, turn) : "";
        return retry + """
                {"method":"item/agentMessage/delta","params":{"threadId":"%1$s","turnId":"%2$s","delta":"%3$s"}}
                {"method":"item/completed","params":{"threadId":"%1$s","turnId":"%2$s","item":{"type":"agentMessage","id":"m%2$s","phase":"final_answer","text":"%3$s"}}}
                {"method":"turn/completed","params":{"threadId":"%1$s","turn":{"id":"%2$s","status":"completed","items":[]}}}
                """.formatted(thread, turn, pair.answer());
    }

    private static void assertRestored(SyntheticCodexPipe pipe, String thread, List<Turn> history) throws IOException {
        assertEquals("thread/start", pipe.sent(0).path("method").textValue());
        var restore = pipe.sent(1);
        assertEquals("thread/inject_items", restore.path("method").textValue());
        assertEquals(thread, restore.at("/params/threadId").textValue());
        var items = restore.at("/params/items");
        assertEquals(2 * history.size(), items.size());
        for (int i = 0; i < items.size(); i++) {
            var pair = history.get(i / 2);
            boolean user = i % 2 == 0;
            var item = items.get(i);
            assertEquals("message", item.path("type").textValue());
            assertEquals(user ? "user" : "assistant", item.path("role").textValue());
            assertEquals(1, item.path("content").size());
            assertEquals(user ? "input_text" : "output_text", item.at("/content/0/type").textValue());
            assertEquals(user ? pair.question() : pair.answer(), item.at("/content/0/text").textValue());
        }
    }

    private static void assertTurn(SyntheticCodexPipe pipe, int index, String thread, Turn turn) throws IOException {
        var request = pipe.sent(index);
        assertEquals("turn/start", request.path("method").textValue());
        assertEquals(thread, request.at("/params/threadId").textValue());
        assertEquals(1, request.at("/params/input").size());
        assertEquals(turn.question(), request.at("/params/input/0/text").textValue());
        assertThrows(IndexOutOfBoundsException.class, () -> pipe.sent(index + 1));
    }

    private static void approve(ResearchSession room) throws IOException {
        room.chat.approved = new StudioChatTransport.Approval(
                StudioConsent.previewAccount(room.advisor.profiles()), room.execution.mode(CHAT), false, 12);
    }

    @ParameterizedTest
    @EnumSource(Token.class)
    void onlyAnIdleChatMayReplaceTheProcess(Token token, @TempDir Path home) throws Exception {
        var profile = home.resolve("profile");
        var advisor = SyntheticAdvisor.open(home, profile, 0);
        var processes = new ArrayList<SyntheticCodexPipe>();
        var valid = new AtomicBoolean(true);
        try (var room = new ResearchSession(home, profile, false, advisor)) {
            room.accounts.refresh.close();
            var owner = advisor.addAccount("合成账号");
            advisor.login(owner);
            assertTrue(advisor.followPriority());
            advisor.seedModels(advisor.profiles().getFirst(), List.of(new Model("chosen", "Chat", List.of("high"))));
            room.chat.open(room);
            assertTrue(room.execution.codex(CHAT));
            StudioChatTransport.Codex start = (id, state, request, choice, search) -> {
                assertEquals(owner, id);
                assertEquals(CHOICE, choice);
                assertFalse(search);
                boolean first = processes.isEmpty();
                if (!first) assertFalse(processes.getFirst().isAlive());
                String thread = first ? "T1" : "T2";
                var pipe = new SyntheticCodexPipe();
                processes.add(pipe);
                return IdleChatProbe.open(state, request, choice.slug(), choice.effort(),
                        () -> advisor.profiles().stream().filter(p -> id.equals(p.id()) && p.selected())
                                .findFirst().flatMap(p -> p.identity()),
                        () -> !first || valid.get(), pipe, thread, reply(thread, "A", first ? FIRST : NEXT));
            };
            var history = new ArrayList<>(List.of(new Turn("边是什么？", "相邻两点之间的线段。"),
                    new Turn("三角形呢？", "三条边。\n英文是 \"triangle\"。")));
            approve(room);
            assertEquals(FIRST.answer(), StudioChatTransport.send(room, owner, history, FIRST.question(),
                    CHOICE, ignored -> {}, start).text());
            assertEquals(1, processes.size());
            var first = processes.getFirst();
            assertTrue(first.isAlive());
            assertRestored(first, "T1", history);
            assertTurn(first, 2, "T1", FIRST);
            history.add(FIRST);

            // Script both paths so that an erroneous reuse fails on the recorded frames, not a timeout.
            first.send("{\"id\":4,\"result\":{\"turn\":{\"id\":\"B\"}}}\n" + reply("T1", "B", NEXT));
            if (token == Token.EXPIRED_WHILE_IDLE) valid.set(false);
            var retries = new AtomicInteger();
            var listener = new ResponseActivity() {
                @Override public void activity(Phase phase) {
                    if (phase == Phase.RETRYING) {
                        retries.incrementAndGet();
                        if (token == Token.EXPIRED_DURING_RETRY) valid.set(false);
                    }
                }
                @Override public void accept(String text) { }
            };
            approve(room);
            assertEquals(NEXT.answer(), StudioChatTransport.send(room, owner, history, NEXT.question(),
                    CHOICE, listener, start).text());
            assertEquals(1, retries.get());
            if (token == Token.EXPIRED_WHILE_IDLE) {
                assertEquals(2, processes.size());
                assertFalse(first.isAlive());
                assertTurn(first, 2, "T1", FIRST);
                assertRestored(processes.getLast(), "T2", history);
                assertTurn(processes.getLast(), 2, "T2", NEXT);
            } else {
                assertEquals(1, processes.size());
                assertTurn(first, 3, "T1", NEXT);
                assertEquals(token == Token.VALID, first.isAlive());
            }
        } finally {
            processes.forEach(SyntheticCodexPipe::close);
        }
    }
}
