package com.xenoamess.cyan_potion.laevateinn.codex;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexAppServerTest.FakeProcess;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexExchangeException.Reason;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexExchangeException.Stage;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchTools;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(10)
class CodexStdioProgressTest {
    private static final Duration RPC = Duration.ofSeconds(2);
    private static final long STEP = Duration.ofMinutes(20).toNanos();
    private static final String DELTA = """
            {"method":"item/agentMessage/delta","params":{"threadId":"T","turnId":"A","delta":"private draft"}}
            """;
    private static final String ITEM = """
            {"method":"item/started","params":{"threadId":"T","turnId":"A","item":{"type":"reasoning","id":"r"}}}
            """;
    private static final String STARTED = """
            {"method":"turn/started","params":{"threadId":"T","turn":{"id":"A","status":"inProgress"}}}
            """;
    private static final String USAGE = """
            {"method":"thread/tokenUsage/updated","params":{"threadId":"T","turnId":"A","tokenUsage":{"total":{"outputTokens":7}}}}
            """;
    private static final String DONE = """
            {"method":"turn/completed","params":{"threadId":"T","turn":{"id":"A","status":"completed","items":[]}}}
            """;

    private static void start(FakeProcess wire, CodexStdio rpc) throws IOException {
        wire.send("""
                {"id":1,"result":{"turn":{"id":"A"}}}
                """);
        rpc.request("turn/start", Map.of("threadId", "T"));
    }

    private static void expectIdleStop(FakeProcess wire, CodexStdio rpc) {
        var lost = assertThrows(CodexExchangeException.class, () -> rpc.event(Long.MAX_VALUE));
        assertEquals(Stage.COMPLETION, lost.stage());
        assertEquals(Reason.DEADLINE, lost.reason());
        assertFalse(lost.getMessage().contains("private"));
        assertFalse(wire.isAlive());
        assertThrows(IndexOutOfBoundsException.class, () -> wire.sent(1));
    }

    @Test void waitingForTheWriterDoesNotConsumeTheReceiptInterval() throws Exception {
        var wire = new FakeProcess();
        try (var rpc = new CodexStdio(wire, Duration.ofMillis(500))) {
            var request = new FutureTask<>(() -> { start(wire, rpc); return null; });
            synchronized (rpc) {
                var sender = Thread.startVirtualThread(request);
                while (sender.getState() != Thread.State.BLOCKED && !request.isDone()) Thread.sleep(5);
                Thread.sleep(600);
            }
            request.get(2, TimeUnit.SECONDS);
            assertTrue(rpc.connected());
        }
    }

    @Test void noAcknowledgementRemainsAmbiguousEvenWithAnEarlyDelta() throws Exception {
        var wire = new FakeProcess();
        try (var rpc = new CodexStdio(wire, Duration.ofMillis(500))) {
            wire.send(DELTA);
            var failure = assertThrows(CodexExchangeException.class,
                    () -> rpc.request("turn/start", Map.of("threadId", "T")));
            assertEquals(Stage.REPLY, failure.stage());
            assertEquals(Reason.DEADLINE, failure.reason());
            assertThrows(IndexOutOfBoundsException.class, () -> wire.sent(1));
        }
    }

    @Test void aChildHoldingStdoutCannotHideTheServerExit() throws Exception {
        var wire = new FakeProcess() {
            boolean exited;
            @Override public boolean isAlive() { return !exited && super.isAlive(); }
        };
        try (var rpc = new CodexStdio(wire, Duration.ofMillis(500))) {
            start(wire, rpc);
            wire.exited = true;
            var failure = assertThrows(CodexExchangeException.class, () -> rpc.event(Long.MAX_VALUE));
            assertEquals(Stage.COMPLETION, failure.stage());
            assertEquals(Reason.PROCESS_EXITED, failure.reason());
        } finally {
            wire.destroy();
        }
    }

    @Test void heartbeatsOldTurnsAndRepeatedSnapshotsCannotKeepAnAcknowledgedTurnAlive() throws Exception {
        var now = new AtomicLong();
        var wire = new FakeProcess();
        try (var rpc = new CodexStdio(wire, RPC, now::get)) {
            rpc.enableRateLimits();
            wire.send(DELTA);
            start(wire, rpc);
            now.addAndGet(STEP);
            rpc.event(RPC.toNanos()); // Already queued before the matching acknowledgement.
            wire.send(STARTED + ITEM + USAGE);
            rpc.event(RPC.toNanos());
            rpc.event(RPC.toNanos());
            rpc.event(RPC.toNanos());
            now.addAndGet(STEP);
            for (String noise : List.of(STARTED, ITEM, USAGE, DELTA.replace("\"A\"", "\"old\""),
                    DELTA.replace("\"T\"", "\"other\""), DELTA.replace("private draft", " "), """
                    {"method":"account/rateLimits/updated","params":{"rateLimits":{}}}
                    """, """
                    {"method":"error","params":{"threadId":"T","turnId":"A","willRetry":true}}
                    """)) {
                wire.send(noise);
                rpc.event(RPC.toNanos());
            }
            now.addAndGet(STEP);
            expectIdleStop(wire, rpc);
        }
    }

    @Test void matchingTextSummariesAndNewItemsKeepTheSameTurnAlive() throws Exception {
        var now = new AtomicLong();
        var wire = new FakeProcess();
        try (var rpc = new CodexStdio(wire, RPC, now::get)) {
            start(wire, rpc);
            for (String update : List.of(STARTED, ITEM, DELTA.replace("item/agentMessage/delta", CodexDrawSummaries.DELTA),
                    DELTA, USAGE, USAGE.replace(":7", ":8"), DONE)) {
                now.addAndGet(STEP);
                // Wait on an empty pipe first. A pre-buffered terminal could also survive a late wakeup.
                var next = new FutureTask<>(() -> rpc.event(Long.MAX_VALUE));
                Thread.startVirtualThread(next);
                assertThrows(TimeoutException.class, () -> next.get(50, TimeUnit.MILLISECONDS));
                wire.send(update);
                next.get(2, TimeUnit.SECONDS);
            }
            assertTrue(rpc.connected());
            assertThrows(IndexOutOfBoundsException.class, () -> wire.sent(1));
        }
    }

    @Test void anAlreadyBufferedTerminalWinsOverIdleExpiryButNotAnExplicitDeadline() throws Exception {
        for (boolean expired : List.of(false, true)) {
            var now = new AtomicLong();
            var wire = new FakeProcess();
            try (var rpc = new CodexStdio(wire, RPC, now::get)) {
                start(wire, rpc);
                wire.send(DELTA.replace("\"A\"", "\"old\"") + DONE + """
                        {"id":2,"result":{}}
                        """);
                rpc.request("barrier", Map.of()); // Both notifications have passed the reader.
                now.addAndGet(2 * STEP);
                if (expired) {
                    var stop = assertThrows(CodexExchangeException.class, () -> rpc.event(0));
                    assertEquals(Reason.DEADLINE, stop.reason());
                } else {
                    rpc.event(Long.MAX_VALUE);
                    assertEquals("turn/completed", rpc.event(Long.MAX_VALUE).body().path("method").asText());
                }
            }
        }
    }

    @Test void timeSpentInALocalToolDoesNotExpireTheRemoteWait(@TempDir Path root) throws Exception {
        var now = new AtomicLong();
        var wire = new FakeProcess();
        var json = new ObjectMapper();
        var definition = new ResearchTools.Definition("fixture", "Local work", json.createObjectNode().put("type", "object"));
        try (var rpc = new CodexStdio(wire, RPC, now::get); var server = new CodexAppServer(rpc, root)) {
            server.enableResearchTools(new ResearchTools(List.of(definition), (_, _) -> {
                now.addAndGet(2 * STEP);
                return "done";
            }));
            wire.send(json.writeValueAsString(Map.of("id", 1, "result", Map.of(
                    "thread", Map.of("id", "T", "ephemeral", false), "model", "chosen",
                    "modelProvider", CodexProcess.PROVIDER, "cwd", root.toString(),
                    "approvalPolicy", "never", "sandbox", Map.of("type", "readOnly")))) + "\n" + """
                    {"id":2,"result":{"turn":{"id":"A"}}}
                    {"method":"item/tool/call","id":7,"params":{"threadId":"T","turnId":"A","namespace":"research_tools","callId":"c","tool":"fixture","arguments":{}}}
                    """);
            server.startRoundThread("chosen", "Synthetic instructions");
            server.startTurn("Question", "high");
            var answer = new FutureTask<>(() -> server.awaitCompletion(Duration.ofNanos(Long.MAX_VALUE), _ -> {}));
            Thread.startVirtualThread(answer);
            while (now.get() == 0 && !answer.isDone()) Thread.sleep(5);
            assertThrows(TimeoutException.class, () -> answer.get(100, TimeUnit.MILLISECONDS));
            wire.send("""
                    {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"m","text":"finished"}}}
                    """ + DONE);
            assertEquals("finished", answer.get(2, TimeUnit.SECONDS).text());
            assertEquals("done", wire.sent(2).at("/result/contentItems/0/text").textValue());
        }
    }
}
