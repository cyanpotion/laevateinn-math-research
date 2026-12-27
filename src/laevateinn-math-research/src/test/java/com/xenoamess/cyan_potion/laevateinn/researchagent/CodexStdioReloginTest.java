package com.xenoamess.cyan_potion.laevateinn.researchagent;

import com.xenoamess.cyan_potion.laevateinn.accounts.ChatGptAccounts;
import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.codex.SyntheticCodexPipe;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class CodexStdioReloginTest {
    @TempDir Path home;

    private ResearchAgent bind(ChatGptAccounts accounts, SyntheticCodexPipe pipe) throws IOException {
        var profile = accounts.profiles().getFirst();
        var identity = profile.identity().orElseThrow();
        var grant = ResearchSession.grant(() -> accounts.profiles().getFirst().identity());
        var agent = new ResearchAgent(home, UUID.randomUUID(), new RuleLoader(home), "chosen", "high",
                path -> new ResearchSession.Native(pipe.open(path), () -> accounts.markUsageLimited(profile.id()), grant),
                ignored -> {});
        agent.observeWindows(value -> accounts.observeWindows(profile.id(), identity, value));
        return agent;
    }

    private static String meter(int used) {
        return """
                {"method":"account/rateLimits/updated","params":{"rateLimits":{"limitId":"codex","primary":{"usedPercent":%d,"windowDurationMins":300}}}}
                """.formatted(used);
    }

    @Test @Timeout(60)
    void lateInterruptReplyCannotAcknowledgeSteerAfterRelogin() throws Exception {
        var accounts = SyntheticAccounts.open(home.resolve("profile"));
        var owner = accounts.add("local");
        var first = accounts.login(owner);
        accounts.select(owner);
        var previews = new LinkedBlockingQueue<String>();
        var timeout = Duration.ofSeconds(45);
        try (var workers = Executors.newVirtualThreadPerTaskExecutor();
             var previous = new SyntheticCodexPipe(); var old = bind(accounts, previous)) {
            var stopped = workers.submit(() -> old.executeRound(new Message("role", "old"), timeout, previews::add));
            assertEquals("ready", previews.poll(10, TimeUnit.SECONDS));
            var cancel = workers.submit(() -> { old.cancel(); return null; });
            var interrupt = previous.pendingControl();
            assertEquals("turn/interrupt", interrupt.path("method").textValue());

            var second = accounts.login(owner);
            assertEquals(first, second);
            assertNotSame(first, second);
            accounts.select(owner);
            try (var current = new SyntheticCodexPipe(); var active = bind(accounts, current)) {
                var answer = workers.submit(() -> active.executeRound(new Message("role", "new"), timeout, previews::add));
                assertEquals("ready", previews.poll(10, TimeUnit.SECONDS));
                var steer = workers.submit(() -> { active.steer("new instruction"); return null; });
                var instruction = current.pendingControl();
                assertEquals("turn/steer", instruction.path("method").textValue());
                assertEquals("new instruction", instruction.at("/params/input/0/text").textValue());
                assertEquals(interrupt.get("id"), instruction.get("id"));
                assertEquals(interrupt.at("/params/threadId"), instruction.at("/params/threadId"));
                assertEquals(interrupt.at("/params/turnId"), instruction.at("/params/expectedTurnId"));

                // Both child processes use the same request, thread and turn IDs.
                previous.send(meter(97) + """
                        {"method":"item/agentMessage/delta","params":{"threadId":"T","turnId":"A","delta":"stale"}}
                        {"id":3,"result":{}}
                        """);
                cancel.get(10, TimeUnit.SECONDS);
                var failure = assertThrows(ExecutionException.class, () -> stopped.get(10, TimeUnit.SECONDS));
                assertEquals(ResearchAgent.Delivery.ACCEPTED,
                        assertInstanceOf(ResearchAgent.RoundFailure.class, failure.getCause()).delivery());
                assertFalse(previous.isAlive());
                assertFalse(steer.isDone());
                assertTrue(active.running());
                assertTrue(previews.isEmpty());
                assertTrue(accounts.profiles().getFirst().windows().isEmpty());

                current.send("{\"id\":3,\"result\":{\"turnId\":\"A\"}}\n");
                steer.get(10, TimeUnit.SECONDS);
                current.send(meter(20) + """
                        {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"m","phase":"final_answer","text":"new answer"}}}
                        {"method":"turn/completed","params":{"threadId":"T","turn":{"id":"A","status":"completed","items":[]}}}
                        """);
                assertEquals("new answer", answer.get(10, TimeUnit.SECONDS));
                assertTrue(accounts.profiles().getFirst().usageHint().contains("80%"));
                assertFalse(current.isAlive());
            }
        }
    }
}
