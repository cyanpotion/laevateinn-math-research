package com.xenoamess.cyan_potion.laevateinn;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot;
import com.xenoamess.cyan_potion.laevateinn.budget.BudgetLog;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Limits;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Outcome;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Receipt;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Usage;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchRoutes;
import com.xenoamess.cyan_potion.laevateinn.researchagent.SyntheticCodexCheck;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleSelection;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(40)
final class StudioChannelAuthorizationTest {
    private static final String PAPER = "trees";
    private final AtomicInteger requests = new AtomicInteger();
    private HttpServer server;
    private Path profile;
    private volatile UUID owner;
    private ResearchSession room;
    private StudioChannel channel;

    @BeforeEach void open(@TempDir Path home) throws Exception {
        profile = home.resolve("profile");
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/models", exchange -> reply(exchange, """
                {"models":[{"slug":"gpt-6-astra","display_name":"Test","visibility":"list",
                "supported_reasoning_levels":["xhigh"]},{"slug":"chosen","display_name":"Synthetic Codex",
                "visibility":"list","supported_reasoning_levels":["high"]}]}
                """));
        server.createContext("/v1/responses", exchange -> {
            requests.incrementAndGet();
            exchange.getRequestBody().readAllBytes();
            SyntheticAccounts.open(profile).markUsageLimited(owner);
            reply(exchange, """
                    data: {"type":"response.completed","response":{"status":"completed","usage":{"input_tokens":13,"output_tokens":5},"output":[{"type":"message","role":"assistant","status":"completed","content":[{"type":"output_text","text":"Late answer"}]}]}}

                    """);
        });
        server.start();
        var advisor = SyntheticAdvisor.open(home, profile, server.getAddress().getPort());
        room = new ResearchSession(home, profile, false, advisor);
        room.execution.save(StudioExecution.Feature.RESEARCH, StudioExecution.Mode.DIRECT);
        owner = advisor.addAccount("合成测试");
        advisor.login(owner);
        advisor.selectAccount(owner);
        channel = new StudioChannel(room, PAPER, profile, 70, 4);
        assertTrue(channel.valid());
    }

    @AfterEach void close() {
        if (channel != null) channel.close();
        if (room != null) room.close();
        if (server != null) server.stop(0);
    }

    private static void reply(HttpExchange exchange, String payload) throws IOException {
        try (exchange) {
            byte[] bytes = payload.getBytes(UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }

    private ResearchPilot.Delivery refused() {
        return assertThrows(ResearchPilot.Unavailable.class, () -> channel.sendObserved(UUID.randomUUID(),
                new Message("Test instructions", "Count leaves."), false, false, 4)).delivery();
    }

    @Test void switchingBackToTheSameRulesCannotRestoreAnOldDelegation() throws Exception {
        var selection = new RuleSelection(profile.getParent(), profile);
        selection.choosePrivate(Files.createDirectory(profile.resolveSibling("local-rules")));
        selection.useBundled();
        assertFalse(channel.valid());
        assertEquals(ResearchPilot.Delivery.REJECTED, refused());
        assertEquals(0, requests.get());
        assertTrue(BudgetLog.load(profile).receipts().isEmpty());
        try (var fresh = new StudioChannel(room, PAPER, profile, 70, 4)) {
            assertTrue(fresh.valid());
        }
    }

    @Test void aUsageStopInAnotherWindowInvalidatesAnOutstandingQueueApproval() throws Exception {
        SyntheticAccounts.open(profile).markUsageLimited(owner);
        assertFalse(channel.validWithGoal(70));
        assertTrue(room.advisor.usageLimited());
    }

    @Test void anExternalStopBeforeDispatchDoesNotReserveABudgetTicket() throws Exception {
        SyntheticAccounts.open(profile).markUsageLimited(owner);
        assertEquals(ResearchPilot.Delivery.REJECTED, refused());
        assertEquals(0, requests.get());
        assertTrue(BudgetLog.load(profile).receipts().isEmpty());
    }

    @Test void aStopDuringDeliveryKeepsActualUsageButWithholdsTheReply() throws Exception {
        assertEquals(ResearchPilot.Delivery.ACCEPTED, refused());
        assertEquals(1, requests.get());
        assertTrue(room.advisor.usageLimited());
        var receipts = BudgetLog.load(profile).receipts();
        assertEquals(1, receipts.size());
        assertEquals(new Usage(Outcome.COMPLETED, 13, 5), receipts.getFirst().usage());
    }

    @ParameterizedTest
    @CsvSource({"completed,6,COMPLETED,4,2", "completed,7,FAILED,-1,-1", "failed,6,FAILED,-1,-1"})
    void codexStopAtReleaseKeepsOnlyVerifiedFinalUsage(String status, int total,
                                                       Outcome outcome, long input, long output) throws Exception {
        var accounts = SyntheticAccounts.restore(profile, ignored -> SyntheticAccounts.Refresh.OK);
        accounts.select(owner);
        var codex = new SyntheticCodexCheck();
        String counts = """
                {"inputTokens":4,"outputTokens":2,"cachedInputTokens":0,"reasoningOutputTokens":1,"totalTokens":%d}"""
                .formatted(total);
        codex.events = """
                {"method":"thread/tokenUsage/updated","params":{"threadId":"T","turnId":"A","tokenUsage":{"total":%s,"last":%s}}}
                {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"m","phase":"final_answer","text":"PRIVATE_PROPOSAL"}}}
                {"method":"turn/completed","params":{"threadId":"T","turn":{"id":"A","status":"%s","items":[]}}}
                """.formatted(counts, counts, status);
        // The sibling request reports the stop after this turn completed, before its final grant check.
        codex.released = () -> assertTrue(assertDoesNotThrow(() -> accounts.markUsageLimited(owner)));
        var provider = new CodexResearchProvider(request -> codex.bind(accounts, owner, profile.resolve("unused"),
                profile.resolve("turns"), request.id(), room.notebook.rules(), request.model(), request.effort(),
                ignored -> {}), room.network);
        channel.close();
        room.advisor.select("chosen", "high");
        channel = new StudioChannel(room, PAPER, profile, 70, 4, new ResearchRoutes(List.of(provider)));
        var failure = assertThrows(ResearchPilot.Unavailable.class, () -> channel.sendObserved(UUID.randomUUID(),
                new Message("Test instructions", "Count leaves."), false, false, 4));
        assertEquals(ResearchPilot.Delivery.ACCEPTED, failure.delivery());
        assertNull(failure.getCause());
        assertFalse(failure.getMessage().contains("PRIVATE_PROPOSAL"));
        assertTrue(room.advisor.refreshUsagePause());
        assertEquals(ResearchPilot.Delivery.REJECTED, refused());
        assertEquals(0, requests.get());
        var receipts = BudgetLog.load(profile).receipts();
        assertEquals(1, receipts.size());
        assertEquals(new Usage(outcome, input, output), receipts.getFirst().usage());
    }

    @Test void oneNanosecondLeftAtReservationDoesNotStartATransport() throws Exception {
        var minute = Duration.ofMinutes(1);
        var prior = BudgetLog.request(owner, PAPER, 4, false, "gpt-6-astra", UUID.randomUUID());
        var used = new Receipt(prior, Instant.EPOCH, Instant.EPOCH.plus(minute).minusNanos(1),
                new Usage(Outcome.COMPLETED, 10, 4));
        new BudgetLog(UUID.randomUUID(), new Limits(1, 10, minute), Map.of(), List.of(used))
                .replace(profile, BudgetLog.load(profile));
        assertEquals(ResearchPilot.Delivery.REJECTED, refused());
        assertEquals(0, requests.get());
        var receipts = BudgetLog.load(profile).receipts();
        assertEquals(2, receipts.size());
        assertEquals(Outcome.REJECTED, receipts.getLast().usage().outcome());
    }
}
