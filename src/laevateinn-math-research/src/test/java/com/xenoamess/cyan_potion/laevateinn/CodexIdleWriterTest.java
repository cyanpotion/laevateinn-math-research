package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.xenoamess.cyan_potion.laevateinn.accounts.ChatGptAccounts;
import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot.Delivery;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot.Unavailable;
import com.xenoamess.cyan_potion.laevateinn.codex.SyntheticCodexPipe;
import com.xenoamess.cyan_potion.laevateinn.network.NetworkProxy;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchProvider.Control;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchProvider.Request;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchTools;
import com.xenoamess.cyan_potion.laevateinn.researchagent.ResearchAgent;
import com.xenoamess.cyan_potion.laevateinn.researchagent.SyntheticCodexCheck;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(30)
class CodexIdleWriterTest {
    private static final String COMPLETE = """
            {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"m","phase":"final_answer","text":"done"}}}
            {"method":"turn/completed","params":{"threadId":"T","turn":{"id":"A","status":"completed","items":[]}}}
            """;
    private final SyntheticCodexCheck server = new SyntheticCodexCheck();
    private final CountDownLatch running = new CountDownLatch(1);
    private final Control approved = new Control(() -> true, () -> Duration.ofMinutes(1));
    private final Request first = coordinator("first");
    private final Request next = coordinator("next");
    @TempDir Path home;
    private ChatGptAccounts accounts;
    private UUID owner;
    private NetworkProxy network;
    private CodexResearchProvider paper;
    private ResearchAgent agent;
    private SyntheticCodexPipe previous;
    private int bindings, releases;

    private static Request coordinator(String input) {
        var schema = JsonNodeFactory.instance.objectNode().put("type", "object");
        var definition = new ResearchTools.Definition("read_example", "Read the fixture", schema);
        var tools = new ResearchTools(List.of(definition), (name, args) -> "workspace-" + input);
        return new Request(UUID.randomUUID(), new Message("rules-" + input, input), "chosen", "high",
                false, false, tools, true);
    }

    @BeforeEach void open() throws Exception {
        accounts = SyntheticAccounts.open(home);
        owner = accounts.add("甲");
        accounts.login(owner);
        accounts.select(owner);
        network = new NetworkProxy(home);
        server.events = COMPLETE;
        paper = new CodexResearchProvider(request -> {
            bindings++;
            agent = server.bindRequest(accounts, owner, home.resolve("unused"), home.resolve("claims"), request.id(),
                    new RuleLoader(home), request.model(), request.effort(), request.search(), ignored -> releases++);
            agent.observeWindows(windows -> running.countDown());
            return agent;
        }, network, true, true);
        try (var start = paper.open(first)) {
            assertEquals("done", start.execute(approved).text());
            previous = server.pipe;
            assertTrue(previous.isAlive());
        }
    }

    @AfterEach void close() {
        paper.close();
        assertEquals(1, bindings);
        assertEquals(1, releases);
    }

    // Only the grant check between claiming this request and writing turn/start kills the retained process.
    private Control disconnectOnGrant(BooleanSupplier valid, Supplier<Duration> remaining) {
        var once = new AtomicBoolean();
        return new Control(() -> {
            if (Files.isDirectory(home.resolve("claims").resolve(next.id().toString()))
                    && once.compareAndSet(false, true)) previous.close();
            return valid.getAsBoolean();
        }, remaining);
    }

    @Test void newProcessUsesTheClaimCurrentWorkspaceAndSteerTargetWithoutReleasingTheWriter() throws Exception {
        server.events = """
                {"method":"account/rateLimits/updated","params":{"rateLimits":{"limitId":"codex","primary":{"usedPercent":20,"windowDurationMins":300}}}}
                {"id":20,"method":"item/tool/call","params":{"threadId":"T","turnId":"A","callId":"r1",\
                "namespace":"research_tools","tool":"read_example","arguments":{}}}
                """;
        try (var current = paper.open(next); var competing = paper.open(coordinator("competing"))) {
            var pending = new FutureTask<>(() -> current.execute(disconnectOnGrant(() -> true, approved.remaining())));
            Thread.startVirtualThread(pending);
            assertTrue(running.await(5, TimeUnit.SECONDS));
            var fresh = server.pipe;
            assertNotSame(previous, fresh);
            assertFalse(previous.isAlive());
            assertThrows(IndexOutOfBoundsException.class, () -> previous.sent(2));
            assertEquals(home.resolve("claims").resolve(next.id().toString()).toString(),
                    fresh.sent(0).at("/params/cwd").textValue());
            assertEquals("turn/start", fresh.sent(1).path("method").asText());
            assertEquals("next", fresh.sent(1).at("/params/input/0/text").asText());
            assertEquals("rules-next", fresh.sent(1).at("/params/collaborationMode/settings/developer_instructions").asText());
            assertEquals("workspace-next", fresh.pendingControl().at("/result/contentItems/0/text").asText());
            assertEquals(Delivery.REJECTED, assertThrows(Unavailable.class, () -> competing.execute(approved)).delivery());
            assertEquals(0, releases);
            assertThrows(IOException.class, () -> agent.steer(first.id(), "stale"));
            fresh.send("{\"id\":3,\"result\":{\"turnId\":\"A\"}}\n");
            assertTrue(current.steerConfirmed("current"));
            assertEquals("current", fresh.sent(3).at("/params/input/0/text").asText());
            fresh.send(COMPLETE);
            assertEquals("done", pending.get(5, TimeUnit.SECONDS).text());
            assertThrows(IndexOutOfBoundsException.class, () -> fresh.sent(4));
            assertTrue(agent.canContinueCoordinator());
            try (var duplicate = paper.open(next)) {
                assertEquals(Delivery.UNKNOWN, assertThrows(Unavailable.class, () -> duplicate.execute(approved)).delivery());
                assertThrows(IndexOutOfBoundsException.class, () -> fresh.sent(4));
            }
        }
    }

    @Test void grantRevokedAfterDisconnectPreventsEvenOpeningTheReplacement() throws Exception {
        var checks = new AtomicInteger();
        var control = disconnectOnGrant(() -> previous.isAlive() || checks.incrementAndGet() == 1, approved.remaining());
        try (var current = paper.open(next)) {
            assertEquals(Delivery.REJECTED, assertThrows(Unavailable.class, () -> current.execute(control)).delivery());
            assertEquals(2, checks.get());
            assertSame(previous, server.pipe);
            assertThrows(IndexOutOfBoundsException.class, () -> previous.sent(2));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"grant", "budget", "network", "reselect", "login", "close", "disconnect"})
    void replacementStartupCannotBypassTheOriginalGrantOrTryAnotherProcess(String stop) throws Exception {
        var starts = new AtomicInteger();
        server.beforeTurn = () -> {
            assertEquals(1, starts.incrementAndGet());
            switch (stop) {
                case "network" -> assertDoesNotThrow(() -> network.save("直连"));
                case "login" -> assertDoesNotThrow(() -> {
                    accounts.logout(owner);
                    accounts.login(owner);
                    accounts.select(owner);
                });
                case "reselect" -> {
                    accounts.clearSelection();
                    accounts.select(owner);
                }
                case "close" -> paper.close();
                case "disconnect" -> server.pipe.close();
            }
        };
        var control = disconnectOnGrant(() -> starts.get() == 0 || !stop.equals("grant"),
                () -> starts.get() > 0 && stop.equals("budget") ? Duration.ZERO : Duration.ofMinutes(1));
        try (var current = paper.open(next)) {
            var failure = assertThrows(Unavailable.class, () -> current.execute(control));
            assertEquals(Delivery.REJECTED, failure.delivery());
            assertEquals(stop.equals("budget"), failure.budgetLimited());
            assertEquals(1, starts.get());
            assertThrows(IndexOutOfBoundsException.class, () -> previous.sent(2));
            assertThrows(IndexOutOfBoundsException.class, () -> server.pipe.sent(1));
            assertFalse(server.pipe.isAlive());
        }
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void evenARejectedTurnThatReachedTheWireMustNeverBeSentAgain(boolean rejected) throws Exception {
        previous.send(rejected ? """
                {"id":3,"error":{"code":-32602,"message":"invalid"}}
                """ : """
                {"id":3,"result":{"turn":{"id":"B"}}}
                {"method":"turn/completed","params":{"threadId":"T","turn":{"id":"B","status":"failed","items":[]}}}
                """);
        try (var current = paper.open(next)) {
            var failure = assertThrows(Unavailable.class, () -> current.execute(approved));
            assertEquals(rejected ? Delivery.REJECTED : Delivery.UNKNOWN, failure.delivery());
            assertSame(previous, server.pipe);
            assertEquals("turn/start", previous.sent(2).path("method").asText());
            assertThrows(IndexOutOfBoundsException.class, () -> previous.sent(3));
        }
    }
}
