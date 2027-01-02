package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexApprovals;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexQuestions;
import com.xenoamess.cyan_potion.laevateinn.codex.SyntheticCodexPipe;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.researchagent.SyntheticCodexCheck;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

/** Exercises local-only controls, real chat dispatch and the writer inbox over synthetic JSONL. */
@Timeout(30)
class StudioToolApprovalTest {
    private static final String COMMAND = """
            {"id":11,"method":"item/commandExecution/requestApproval","params":{"threadId":"T","turnId":"A","itemId":"C","startedAtMs":1,"cwd":"work","command":"echo local-fixture"}}
            """;
    private static final String PATCH = """
            {"id":12,"method":"applyPatchApproval","params":{"conversationId":"T","callId":"P","fileChanges":{"new.txt":{"type":"add","content":"local-fixture"}}}}
            """;
    private static final String ACCESS = """
            {"id":13,"method":"item/permissions/requestApproval","params":{"threadId":"T","turnId":"A","itemId":"X","startedAtMs":1,"cwd":"work","permissions":{"network":{"enabled":true}}}}
            """;
    private static final String FINISH = """
            {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"m","phase":"final_answer","text":"done"}}}
            {"method":"turn/completed","params":{"threadId":"T","turn":{"id":"A","status":"completed","items":[]}}}
            """;

    @Test void aRevokedListenerCannotJoinTheNextGrant() throws Exception {
        var tools = new StudioApprovalAccess();
        var disabled = tools.display(card -> fail());
        assertFalse(disabled.enabled());
        tools.set(true);
        assertFalse(disabled.enabled());
        var first = tools.display(card -> fail());
        var stopped = new CountDownLatch(2);
        first.watch(stopped::countDown);
        var retired = new CountDownLatch(1);
        Runnable stop = retired::countDown;
        first.watch(stop);
        first.unwatch(stop);
        tools.set(false);
        tools.set(true);
        first.watch(stopped::countDown);
        assertTrue(stopped.await(5, TimeUnit.SECONDS));
        assertEquals(1, retired.getCount());
        assertFalse(first.enabled());
        assertTrue(tools.display(card -> fail()).enabled());
    }

    @Test void onlyTheDesktopMayEnableToolsAndOnlyUntilThisRoomCloses(@TempDir Path home) throws Exception {
        var profile = home.resolve("profile");
        try (var room = new ResearchSession(home, profile, false)) {
            room.execute("press", JSON.createObjectNode().put("id", "settings"));
            click(room, "capabilities");
            assertFalse(room.questions.approvalsEnabled());
            click(room, "tool_approvals");
            assertTrue(room.questions.approvalsEnabled());
            click(room, "capabilities_back");
            assertTrue(room.questions.approvalsEnabled());
        }
        try (var reopened = new ResearchSession(home, profile, false)) {
            assertFalse(reopened.questions.approvalsEnabled());
        }
    }

    @ParameterizedTest @ValueSource(strings = {"en", "zh-CN"})
    void ordinaryChatRequiresAnExplicitLocalChoiceForThisRequest(String language, @TempDir Path home) throws Exception {
        var profile = home.resolve("profile");
        var advisor = SyntheticAdvisor.open(home, profile, 0);
        try (var room = new ResearchSession(home, profile, false, advisor)) {
            room.accounts.refresh.close();
            var owner = advisor.addAccount("Synthetic");
            advisor.login(owner);
            assertTrue(advisor.followPriority());
            advisor.seedModels(advisor.profiles().getFirst(), List.of(new Model("chosen", "Chat", List.of("high"))));
            room.bindLanguage(StudioLanguage.chinese());
            assertTrue(room.language.texts().setLanguage(language));
            assertFalse(room.questions.approvalsEnabled());
            room.questions.setApprovals(room, true);
            room.chat.open(room);
            room.chat.approved = new StudioChatTransport.Approval(StudioConsent.previewAccount(advisor.profiles()),
                    StudioExecution.Mode.CODEX, false, room.chat.dialogue.current());
            var check = new SyntheticCodexCheck();
            check.approvals = true;
            String request = COMMAND.replace("local-fixture", "local-fixture ".repeat(105));
            check.events = request + request;
            var turn = new FutureTask<>(() -> StudioChatTransport.send(room, owner, List.of(), "test",
                    new Advisor.Choice("chosen", "high"), ignored -> {}, (id, state, ticket, choice, search) -> {
                        var accounts = SyntheticAccounts.restore(profile, ignored -> SyntheticAccounts.Refresh.OK);
                        accounts.select(id);
                        return check.bindRequest(accounts, id, profile.resolve("unused"), state.resolve(id.toString()),
                                ticket, new RuleLoader(profile.resolve("no-paper-rules")), choice.slug(), choice.effort(),
                                search, ignored -> {});
                    }));
            Thread.startVirtualThread(turn);
            await(room, () -> room.questions.count() != 0 || turn.isDone());
            if (turn.isDone()) fail("Approval was skipped: " + turn.get().text());
            assertEquals(1, room.questions.count());
            assertEquals("untrusted", check.pipe.sent(0).at("/params/approvalPolicy").textValue());
            click(room, "questions_open");
            assertFalse(room.state().toString().contains("local-fixture"));
            byte[] masked = room.screenshot();
            assertFalse(visible(room, "questions_tool_allow"));
            assertTrue(visible(room, "questions_next"));
            while (visible(room, "questions_next")) click(room, "questions_next");
            assertArrayEquals(masked, room.screenshot(), "Approval pages must not reach automation screenshots");
            click(room, "questions_tool_allow");
            var reply = check.pipe.pendingControl();
            assertEquals(11, reply.path("id").intValue());
            assertEquals("accept", reply.at("/result/decision").textValue());
            assertFalse(visible(room, "questions_tool_allow"));
            await(room, () -> visible(room, "questions_close"));
            click(room, "questions_close");
            assertEquals(0, room.questions.count());
            check.pipe.send(FINISH);
            assertEquals("done", turn.get(5, TimeUnit.SECONDS).text());
            assertThrows(IndexOutOfBoundsException.class, () -> check.pipe.sent(3));
            room.questions.setApprovals(room, false);
            await(room, () -> !check.pipe.isAlive());
            assertTrue(room.language.texts().missing().isEmpty());
        }
    }

    @Test void disablingApprovalsClosesALiveRequestWithoutAnswering(@TempDir Path home) throws Exception {
        var profile = home.resolve("profile");
        var advisor = SyntheticAdvisor.open(home, profile, 0);
        try (var room = new ResearchSession(home, profile, false, advisor);
             var pipe = new SyntheticCodexPipe();
             var server = pipe.open(home, "", false, "T", "A", null, true)) {
            room.accounts.refresh.close();
            var owner = advisor.addAccount("Synthetic");
            advisor.login(owner);
            assertTrue(advisor.followPriority());
            room.questions.setApprovals(room, true);
            server.questions(room.questions.receive(room, owner, "Paper"), CodexQuestions.Send::run);
            server.startRoundThread("chosen", "Writer");
            server.startTurn("Test", "high");
            var turn = new FutureTask<>(() -> {
                try {
                    return server.awaitCompletion(Duration.ofSeconds(20), ignored -> {}).status();
                } catch (java.io.IOException disconnected) {
                    return "disconnected";
                }
            });
            Thread.startVirtualThread(turn);
            pipe.send(COMMAND);
            await(room, () -> room.questions.count() == 1 || turn.isDone());
            click(room, "questions_open");
            assertTrue(visible(room, "questions_tool_allow"));
            click(room, "questions_later");
            room.execute("press", JSON.createObjectNode().put("id", "settings"));
            click(room, "capabilities");
            click(room, "tool_approvals");
            assertNotEquals("completed", turn.get(5, TimeUnit.SECONDS));
            await(room, () -> !pipe.isAlive());
            click(room, "capabilities_back");
            click(room, "questions_open");
            assertFalse(visible(room, "questions_tool_allow"));
            click(room, "questions_close");
            assertThrows(IndexOutOfBoundsException.class, () -> pipe.sent(2));
        }
    }

    @Test void writerSeparatesFileRefusalTurnAccessAndHiddenCommands(@TempDir Path home) throws Exception {
        var profile = home.resolve("profile");
        var advisor = SyntheticAdvisor.open(home, profile, 0);
        try (var room = new ResearchSession(home, profile, false, advisor);
             var pipe = new SyntheticCodexPipe();
             var server = pipe.open(home, "", false, "T", "A", null, true)) {
            room.accounts.refresh.close();
            var owner = advisor.addAccount("Synthetic");
            advisor.login(owner);
            assertTrue(advisor.followPriority());
            room.questions.setApprovals(room, true);
            assertFalse(room.questions.submission(room, owner, "Paper", room.notebook.store())
                    instanceof CodexApprovals.Display);
            server.questions(room.questions.receive(room, owner, "Paper"), CodexQuestions.Send::run);
            server.startRoundThread("chosen", "Writer");
            server.startTurn("Test", "high");
            var turn = new FutureTask<>(() -> server.awaitCompletion(Duration.ofSeconds(20), ignored -> {}));
            Thread.startVirtualThread(turn);
            pipe.send(PATCH + ACCESS + COMMAND.replace("local-fixture", "password=hidden-value"));
            await(room, () -> room.questions.count() == 3 || turn.isDone());
            assertEquals(3, room.questions.count());
            click(room, "questions_open");
            assertTrue(visible(room, "questions_tool_allow"));
            click(room, "questions_tool_decline");
            await(room, () -> visible(room, "questions_close"));
            assertEquals("denied", pipe.sent(2).at("/result/decision/denied/rejection").textValue());
            click(room, "questions_more");
            click(room, "questions_tool_allow");
            await(room, () -> visible(room, "questions_close"));
            assertEquals("turn", pipe.sent(3).at("/result/scope").textValue());
            assertTrue(pipe.sent(3).at("/result/permissions/network/enabled").booleanValue());
            click(room, "questions_more");
            assertFalse(room.state().toString().contains("hidden-value"));
            assertFalse(visible(room, "questions_tool_allow"));
            click(room, "questions_tool_cancel");
            await(room, () -> visible(room, "questions_close"));
            assertEquals("cancel", pipe.sent(4).at("/result/decision").textValue());
            pipe.send(ACCESS.replace("\"id\":13", "\"id\":14").replace("\"X\"", "\"Y\"") + FINISH);
            assertEquals("done", turn.get(5, TimeUnit.SECONDS).text());
            await(room, () -> room.questions.count() == 4);
            click(room, "questions_more");
            assertFalse(visible(room, "questions_tool_allow"));
            assertFalse(visible(room, "questions_tool_decline"));
            click(room, "questions_close");
            assertThrows(IndexOutOfBoundsException.class, () -> pipe.sent(5));
        }
    }

    private static void await(ResearchSession room, BooleanSupplier done) {
        while (!done.getAsBoolean()) {
            if (Thread.currentThread().isInterrupted()) fail();
            room.tick();
            LockSupport.parkNanos(1_000_000);
        }
    }

    private static boolean visible(ResearchSession room, String id) {
        return room.state().path("controls").valueStream().anyMatch(c -> id.equals(c.path("id").textValue()));
    }

    private static void click(ResearchSession room, String id) {
        var button = room.state().path("controls").valueStream().filter(c -> id.equals(c.path("id").textValue()))
                .findFirst().orElseThrow(() -> new AssertionError(id));
        assertTrue(button.path("nativeOnly").asBoolean());
        int x = button.path("x").intValue(), y = button.path("y").intValue();
        var point = JSON.createObjectNode().put("x", x).put("y", y);
        assertThrows(RuntimeException.class, () -> room.execute("ui_click", point));
        assertTrue(room.input("ui_click", point).path("ok").asBoolean());
        room.nativeRelease(x, y);
    }
}
