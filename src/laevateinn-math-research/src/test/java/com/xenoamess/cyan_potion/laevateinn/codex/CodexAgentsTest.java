package com.xenoamess.cyan_potion.laevateinn.codex;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.network.NetworkProxy;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import static com.xenoamess.cyan_potion.laevateinn.codex.CodexAgents.State;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(12)
class CodexAgentsTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String FINISH = """
            {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"m","phase":"final_answer","text":"approved answer"}}}
            {"method":"turn/completed","params":{"threadId":"T","turn":{"id":"A","status":"completed","items":[]}}}
            """;
    @TempDir Path root;
    private final UUID owner = UUID.randomUUID(), paper = UUID.randomUUID();
    private final AtomicBoolean active = new AtomicBoolean(true);
    private final List<SyntheticCodexPipe> wires = new ArrayList<>();

    private CodexAgents agents() {
        return new CodexAgents(owner, paper, root, "chosen", "high", active::get, home -> {
            var wire = new SyntheticCodexPipe();
            wires.add(wire);
            return new CodexAgents.Connection(wire.open(home, ""), () -> true);
        }, null);
    }

    @Test void eachDispatchHasItsOwnCollectorHomeAndOpaqueLocalId() throws Exception {
        try (var a = agents(); var b = agents()) {
            var first = a.spawn("Task one");
            var second = a.spawn("Task two");
            assertNotEquals(first, second);
            assertThrows(IllegalArgumentException.class, () -> b.send(first, "foreign"));
            assertEquals(2, wires.size());
            assertNotEquals(wires.getFirst().sent(0).at("/params/cwd"), wires.getLast().sent(0).at("/params/cwd"));
            assertFalse(wires.getLast().sent(1).toString().contains("Task one"));
            assertFalse(wires.getLast().sent(0).path("params").has("dynamicTools"));
            wires.getLast().send(FINISH.replace("approved answer", "second"));
            assertEquals("second", a.await(second).answer());
            assertEquals(State.RUNNING, a.list().getFirst().state());
            var prior = a.list().getFirst();
            wires.getFirst().send(FINISH);
            var ready = a.await(first);
            assertThrows(IOException.class, () -> a.send(prior, "Late steer"));
            assertThrows(IndexOutOfBoundsException.class, () -> wires.getFirst().sent(2));
            assertEquals(State.READY, ready.state());
            assertEquals(owner, ready.registration());
            assertEquals(paper, ready.paper());
            assertEquals("approved answer", ready.answer());
            assertFalse(ready.toString().contains("approved answer"));
            a.close(first);
            assertEquals(State.CLOSED, a.await(first).state());
            assertTrue(a.await(first).answer().isEmpty());
            assertThrows(IOException.class, () -> a.resume(first));
            assertTrue(wires.getLast().isAlive());
        }
        assertTrue(wires.stream().noneMatch(Process::isAlive));
    }

    @Test void steeringWaitAndFollowupKeepTheSameChildAndSeparateTurnIds() throws Exception {
        try (var a = agents(); var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var child = a.spawn("Initial");
            var pipe = wires.getFirst();
            var waiting = pool.submit(() -> a.await(child));
            var steer = pool.submit(() -> { a.send(child, "Further detail"); return true; });
            var message = pipe.pendingControl();
            assertEquals("turn/steer", message.path("method").textValue());
            assertEquals("A", message.at("/params/expectedTurnId").textValue());
            assertFalse(waiting.isDone());
            pipe.send("""
                    {"id":3,"result":{"turnId":"A"}}
                    """ + FINISH);
            assertTrue(steer.get(3, TimeUnit.SECONDS));
            assertEquals(State.READY, waiting.get(3, TimeUnit.SECONDS).state());
            pipe.send("""
                    {"id":4,"result":{"turn":{"id":"B"}}}
                    """ + FINISH.replace("\"A\"", "\"B\"").replace("approved answer", "another answer"));
            a.send(child, "A follow-up");
            assertEquals("another answer", a.await(child).answer());
            assertEquals("turn/start", pipe.sent(3).path("method").textValue());
            assertThrows(IndexOutOfBoundsException.class, () -> pipe.sent(4));
        }
    }

    @Test void interruptionDoesNotAcceptAnAnswerOrReplayTheTaskEvenWhenTerminalArrivesFirst() throws Exception {
        try (var a = agents(); var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var child = a.spawn("Pause this");
            var pipe = wires.getFirst();
            var interruption = pool.submit(() -> { a.interrupt(child); return true; });
            var command = pipe.pendingControl();
            assertEquals("turn/interrupt", command.path("method").textValue());
            assertEquals("A", command.at("/params/turnId").textValue());
            pipe.send(FINISH + """
                    {"id":3,"result":{}}
                    """);
            assertTrue(interruption.get(3, TimeUnit.SECONDS));
            var stopped = a.await(child);
            assertEquals(State.INTERRUPTED, stopped.state());
            assertTrue(stopped.answer().isEmpty());
            assertTrue(stopped.actions().contains(CodexAgents.Action.RESUME));
            assertThrows(IOException.class, () -> a.send(child, "late"));
            assertEquals(1, wires.size());
            assertFalse(pipe.isAlive());
        }
    }

    @Test void revocationWhileWaitingClosesEveryProcessAndHidesCompletedAnswers() throws Exception {
        try (var a = agents()) {
            var ready = a.spawn("First");
            var waiting = a.spawn("Second");
            wires.getFirst().send(FINISH);
            assertEquals("approved answer", a.await(ready).answer());
            active.set(false);
            assertFalse(a.authorized());
            active.set(true);
            assertEquals(State.CLOSED, a.await(waiting).state());
            assertFalse(a.authorized());
            assertTrue(a.list().stream().allMatch(v -> v.answer().isBlank() && v.actions().isEmpty()));
            assertThrows(IOException.class, () -> a.spawn("No more work"));
        }
        assertTrue(wires.stream().noneMatch(Process::isAlive));
    }

    @Test void switchingAwayAndBackRetiresTheOriginalRegistrationWithoutUsingAnyAccount() throws Exception {
        var roster = SyntheticAccounts.open(root);
        var first = roster.add("First");
        var second = roster.add("Second");
        roster.login(first);
        roster.login(second);
        roster.select(first);
        try (var a = new CodexAgents(roster, first, paper, root.resolve("unused"), root,
                new NetworkProxy(root), "chosen", "high", active::get)) {
            assertTrue(a.authorized());
            roster.select(second);
            roster.select(first);
            assertFalse(a.authorized());
            assertThrows(IOException.class, () -> a.spawn("Should never start"));
            assertTrue(a.list().isEmpty());
        } finally {
            roster.disconnect();
        }
    }

    @Test void aChildCannotBeLearnedFromAnotherThreadOrAnUntrustedStatus() throws Exception {
        var grant = new CodexCapabilities(CodexAddons.Selection.NONE, true, null, active::get);
        var scope = new CodexCollaboration();
        List<String> display = new ArrayList<>();
        var first = new CodexExtensions("main", "A", (action, detail) -> display.add(detail), grant, scope);
        var spawn = JSON.readTree("""
                {"type":"collabAgentToolCall","id":"spawn","tool":"spawnAgent","status":"completed","senderThreadId":"main",
                 "receiverThreadIds":["child"],"agentsStates":{"child":{"status":"running","message":"private"}},"prompt":"private"}
                """);
        var follow = JSON.readTree(spawn.toString().replace("spawnAgent", "sendMessage"));
        assertFalse(first.item(follow, "item/completed", true));
        assertFalse(first.item(JSON.readTree(spawn.toString().replace("main", "foreign")), "item/completed", true));
        assertFalse(first.item(follow, "item/completed", true));
        assertTrue(first.item(spawn, "item/completed", true));
        assertTrue(first.item(spawn, "turn/completed", true));
        assertEquals(1, display.size());
        assertFalse(display.toString().contains("private"));
        var next = new CodexExtensions("main", "B", null, grant, scope);
        assertTrue(next.item(follow, "item/completed", true));
        var foreign = new CodexExtensions("main", "B", null, grant, new CodexCollaboration());
        assertFalse(foreign.item(follow, "item/completed", true));
        active.set(false);
        assertFalse(next.item(follow, "item/completed", true));
        assertFalse(CodexExtensions.readOnly(spawn, "main"));
    }

    @Test void anAuthorizedNativeMailboxWaitCanExceedTheStreamIdleInterval() throws Exception {
        var now = new AtomicLong();
        var timeout = Duration.ofSeconds(4);
        String start = """
                {"method":"item/started","params":{"threadId":"T","turnId":"A","item":{"type":"collabAgentToolCall","id":"w","tool":"wait","senderThreadId":"T","status":"inProgress","receiverThreadIds":[],"agentsStates":{}}}}
                """;
        var item = JSON.readTree(start).at("/params/item");
        assertEquals(0, CodexExtensions.waitMillis(item, "T", false));
        assertEquals(0, CodexExtensions.waitMillis(item, "different", true));
        assertEquals(3_600_000, CodexExtensions.waitMillis(item, "T", true));
        try (var pipe = new SyntheticCodexPipe(); var rpc = new CodexStdio(pipe, timeout, now::get)) {
            rpc.agentWait = true;
            pipe.send("""
                    {"id":1,"result":{"turn":{"id":"A"}}}
                    """ + start);
            rpc.request("turn/start", Map.of("threadId", "T"));
            rpc.event(timeout.toNanos());
            now.set(Duration.ofMinutes(45).toNanos());
            var next = new FutureTask<>(() -> rpc.event(timeout.toNanos()));
            Thread.startVirtualThread(next);
            assertThrows(TimeoutException.class, () -> next.get(60, TimeUnit.MILLISECONDS));
            pipe.send(start.replace("item/started", "item/completed").replace("inProgress", "completed"));
            next.get(2, TimeUnit.SECONDS);
            now.addAndGet(Duration.ofMinutes(31).toNanos());
            var timeoutReached = assertThrows(CodexExchangeException.class, () -> rpc.event(Long.MAX_VALUE));
            assertEquals(CodexExchangeException.Reason.DEADLINE, timeoutReached.reason());
        }
    }
}
