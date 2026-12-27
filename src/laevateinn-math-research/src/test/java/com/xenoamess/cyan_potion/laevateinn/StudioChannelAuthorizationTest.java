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
import com.xenoamess.cyan_potion.laevateinn.rules.RuleSelection;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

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
                "supported_reasoning_levels":["xhigh"]}]}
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
