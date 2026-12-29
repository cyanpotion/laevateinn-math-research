package com.xenoamess.cyan_potion.laevateinn;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.accounts.ChatGptAccounts.Profile;
import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.time.Instant;
import java.time.InstantSource;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static com.xenoamess.cyan_potion.laevateinn.StudioAccountRefresh.PERIOD;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/** Control both the game clock and the order of loopback replies without entering the accounts page. */
@Timeout(30)
class StudioAccountRefreshTest {
    private static final String LIMITED = """
            {"error":{"code":"subscription_sharing_usage_limit_exceeded"}}
            """;
    private final LinkedBlockingQueue<HttpExchange> requests = new LinkedBlockingQueue<>();
    private HttpServer server;
    private ResearchSession room;
    private Advisor advisor;
    private StudioAccountRefresh refresh;
    private long now = Long.MAX_VALUE - PERIOD / 2;

    @TempDir Path home;

    @BeforeEach void open() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        // Leave each exchange open until the test sends its response.
        server.createContext("/", requests::add);
        server.start();
        var profile = home.resolve("profile");
        advisor = SyntheticAdvisor.open(home, profile, server.getAddress().getPort());
        room = new ResearchSession(home, profile, false, advisor);
        refresh = room.accounts.refresh;
    }

    @AfterEach void close() {
        try {
            if (room != null) room.close();
        } finally {
            if (server != null) server.stop(0);
        }
        assertTrue(requests.isEmpty(), "Unexpected request after the scheduled catalog reads");
    }

    private UUID login(String alias) throws Exception {
        var id = advisor.addAccount(alias);
        advisor.login(id);
        return id;
    }

    private Profile profile(UUID id) {
        return advisor.profiles().stream().filter(p -> p.id().equals(id)).findFirst().orElseThrow();
    }

    private Map<UUID, HttpExchange> pending(UUID... owners) throws InterruptedException {
        var calls = new HashMap<UUID, HttpExchange>();
        for (int i = 0; i < owners.length; i++) {
            var exchange = requests.poll(5, TimeUnit.SECONDS);
            assertNotNull(exchange, "Expected a catalog request");
            assertEquals("GET /v1/models", exchange.getRequestMethod() + " " + exchange.getRequestURI());
            var token = exchange.getRequestHeaders().getFirst("Authorization");
            assertTrue(token.startsWith("Bearer synthetic-"));
            var id = UUID.fromString(token.substring("Bearer synthetic-".length()));
            assertNull(calls.put(id, exchange), "Duplicate request");
        }
        assertEquals(Set.of(owners), calls.keySet());
        return calls;
    }

    private static void catalog(HttpExchange call, String slug, int used) throws IOException {
        call.getResponseHeaders().set("x-codex-primary-used-percent", Integer.toString(used));
        call.getResponseHeaders().set("x-codex-primary-window-minutes", "300");
        reply(call, 200, """
                {"models":[{"slug":"%s","display_name":"Test","visibility":"list"}]}
                """.formatted(slug));
    }

    private static void codexCatalog(HttpExchange call) throws IOException {
        reply(call, 200, """
                {"models":[{"slug":"gpt-6-astra","display_name":"Test","visibility":"list",
                "supported_reasoning_levels":["xhigh"]}]}
                """);
    }

    private static void reply(HttpExchange call, int status, String text) throws IOException {
        try (call) {
            var bytes = text.getBytes(UTF_8);
            call.sendResponseHeaders(status, bytes.length);
            call.getResponseBody().write(bytes);
        }
    }

    private void await(BooleanSupplier ready) throws InterruptedException {
        while (true) {
            refresh.tick(room, now);
            if (ready.getAsBoolean()) return;
            Thread.sleep(5);
        }
    }

    @Test void anOpenUsageReportFollowsEachLoginWithoutTriggeringMoreRequests() throws Exception {
        var a = login("Alpha");
        var b = login("Beta");
        room.tick();
        var outstanding = pending(a, b);
        room.reportFromHere("");
        room.reportTitle = "用量详情";
        room.tick();
        assertTrue(room.report.contains("正在刷新模型"), room.report);
        catalog(outstanding.get(a), "model-a", 34);
        reply(outstanding.get(b), 200, "{\"models\":[]}");
        while (!room.report.contains("66%") || !room.report.contains("模型已更新")) {
            room.tick();
            Thread.sleep(5);
        }
        assertTrue(room.report.indexOf("66%") < room.report.indexOf("Beta"));
        assertFalse(room.report.substring(room.report.indexOf("Beta")).contains("%"));
        refresh.manualFinished(profile(b), null);
        // A manual result is also visible while the same report stays open.
        while (!room.report.contains("刷新失败")) {
            room.tick();
            Thread.sleep(5);
        }
        assertTrue(room.report.contains("66%"));
        assertTrue(requests.isEmpty());
    }

    private void selected(UUID owner, String slug) {
        assertEquals(owner, advisor.selectedAccount().orElseThrow());
        assertEquals(slug, advisor.listModels().getFirst().slug());
    }

    @ParameterizedTest
    @EnumSource(value = ResearchSession.Screen.class, names = {"ACCOUNTS", "RESOURCES", "SETTINGS"})
    void idleMeterPagesRedrawOnlyAtWindowChangesAndKeepTheCatalogDeadline(ResearchSession.Screen page)
            throws Exception {
        var owner = login("A");
        room.screen = page;
        refresh.tick(room, now);
        var call = pending(owner).get(owner);
        var reset = Instant.ofEpochSecond(Instant.now().getEpochSecond() + 90);
        call.getResponseHeaders().set("x-codex-primary-reset-at", Long.toString(reset.getEpochSecond()));
        call.getResponseHeaders().set("x-codex-secondary-used-percent", "70");
        call.getResponseHeaders().set("x-codex-secondary-window-minutes", "10080");
        catalog(call, "meter", 20);
        await(() -> !refresh.status(owner).startsWith("正在"));
        // A reply can be queued just after the frame captured its roster.
        refresh.tick(room, now);
        var sample = profile(owner).windows().orElseThrow();
        var end = sample.observedAt().plusSeconds(300);
        assertEquals(2, sample.rows(reset.minusNanos(1)).size());
        assertFalse(refresh.tick(room, now, InstantSource.fixed(reset.minusNanos(1))));
        assertTrue(refresh.tick(room, now, InstantSource.fixed(reset)));
        assertEquals("Codex 7天余约30%", sample.summary(reset).orElseThrow());
        assertFalse(refresh.tick(room, now, InstantSource.fixed(reset)));
        assertFalse(refresh.tick(room, now, InstantSource.fixed(end.minusNanos(1))));
        assertTrue(refresh.tick(room, now, InstantSource.fixed(end)));
        assertTrue(sample.rows(end).isEmpty());
        assertTrue(refresh.tick(room, now, InstantSource.fixed(sample.observedAt().minusNanos(1))));
        assertTrue(refresh.tick(room, now, InstantSource.fixed(sample.observedAt())));
        assertTrue(refresh.tick(room, now, InstantSource.fixed(end)));
        assertFalse(refresh.tick(room, now + PERIOD - 1, InstantSource.fixed(end)));
        assertTrue(requests.isEmpty());
        assertTrue(refresh.tick(room, now + PERIOD, InstantSource.fixed(end)));
        reply(pending(owner).get(owner), 200, "{\"models\":[]}");
    }

    @Test void pollsAtMostTwoEnabledLoginsAndReusesTheirOwnCatalogsAcrossPriorityChanges() throws Exception {
        var a = login("A");
        var disabled = login("Disabled");
        advisor.enableAccount(disabled, false);
        var unsigned = advisor.addAccount("Unsigned");
        var b = login("B");
        var c = login("C");

        assertTrue(refresh.tick(room, now));
        var first = pending(a, b);
        assertFalse(room.researchInProgress());
        assertEquals("", refresh.status(disabled));
        assertEquals("", refresh.status(unsigned));
        assertEquals("等待刷新", refresh.status(c));
        assertEquals(a, advisor.selectedAccount().orElseThrow());

        // A stays in flight. B frees exactly one slot for C.
        catalog(first.get(b), "b1", 23);
        await(() -> refresh.status(c).startsWith("正在"));
        catalog(pending(c).get(c), "c1", 38);
        await(() -> !refresh.status(c).startsWith("正在"));
        assertFalse(profile(b).selected());
        assertTrue(profile(b).usageHint().contains("77%"));
        assertTrue(profile(c).usageHint().contains("62%"));
        assertTrue(advisor.listModels().isEmpty());
        long due = now + PERIOD;
        now += 100;
        catalog(first.get(a), "a1", 9);
        await(() -> !advisor.listModels().isEmpty());
        selected(a, "a1");
        advisor.moveAccount(b, 0);
        assertTrue(refresh.tick(room, now));
        selected(b, "b1");
        advisor.moveAccount(a, 0);
        assertTrue(refresh.tick(room, now));
        selected(a, "a1");

        // A finished later, so only B and C are due at the first deadline, across nanoTime wrap.
        assertFalse(refresh.tick(room, due - 1));
        now = due;
        assertTrue(refresh.tick(room, now));
        var second = pending(b, c);
        catalog(second.get(b), "b2", 55);
        catalog(second.get(c), "c2", 64);
        await(() -> !refresh.status(b).startsWith("正在") && !refresh.status(c).startsWith("正在"));
        assertTrue(profile(b).usageHint().contains("45%"));
        selected(a, "a1");
        refresh.tick(room, now);
        assertFalse(refresh.tick(room, due + 99));
        now = due + 100;
        assertTrue(refresh.tick(room, now));
        catalog(pending(a).get(a), "a2", 17);
        await(() -> !refresh.status(a).startsWith("正在"));
        advisor.moveAccount(b, 0);
        refresh.tick(room, now);
        selected(b, "b2");
        assertTrue(profile(disabled).windows().isEmpty());
    }

    @Test void failureLeavesUnknownUsageUnknownAndRetriesOnlyWhenDue() throws Exception {
        var id = login("A");
        refresh.tick(room, now);
        for (int attempt = 0; attempt < 5; attempt++) {
            var call = pending(id).get(id);
            call.getResponseHeaders().set("Retry-After", "0");
            reply(call, 503, "{}");
        }
        await(() -> refresh.status(id).contains("失败"));
        assertTrue(profile(id).windows().isEmpty());
        assertFalse(profile(id).usageLimited());
        assertFalse(profile(id).usageHint().contains("%"));
        assertFalse(refresh.tick(room, now + PERIOD - 1));
        now += PERIOD;
        assertTrue(refresh.tick(room, now));
        catalog(pending(id).get(id), "recovered", 14);
        await(() -> !advisor.listModels().isEmpty());
        selected(id, "recovered");
        assertTrue(profile(id).usageHint().contains("86%"));
    }

    @Test void lateBackgroundFailureLeavesNewerManualCatalogAndReadingIntact() throws Exception {
        var id = login("A");
        refresh.tick(room, now);
        var delayed = pending(id).get(id);
        try (var worker = Executors.newVirtualThreadPerTaskExecutor()) {
            var manual = worker.submit(advisor::refreshModels);
            catalog(pending(id).get(id), "manual", 21);
            manual.get(5, TimeUnit.SECONDS);
        }
        var reading = profile(id).windows().orElseThrow();
        reply(delayed, 400, "{}");
        await(() -> refresh.status(id).contains("失败"));
        selected(id, "manual");
        assertSame(reading, profile(id).windows().orElseThrow());
        assertTrue(reading.summary(Instant.now()).orElseThrow().contains("79%"));
        assertTrue(reading.summary(reading.observedAt().plusSeconds(300)).isEmpty());
    }

    @Test void explicitUsageStopPausesOnlyThatLoginAndSkipsItOnTheNextSweep() throws Exception {
        var a = login("A");
        var b = login("B");
        refresh.tick(room, now);
        var calls = pending(a, b);
        catalog(calls.get(b), "backup", 12);
        await(() -> !refresh.status(b).startsWith("正在"));
        reply(calls.get(a), 429, LIMITED);
        await(() -> profile(b).selected());
        selected(b, "backup");
        assertTrue(profile(a).usageLimited());
        assertTrue(profile(a).windows().isEmpty());
        assertEquals("", refresh.status(a));
        now += PERIOD;
        refresh.tick(room, now);
        catalog(pending(b).get(b), "backup", 18);
        await(() -> !refresh.status(b).startsWith("正在"));
        assertEquals("", refresh.status(a));
        assertTrue(profile(b).usageHint().contains("82%"));
    }

    @Test void disablingTheLastEligibleAccountClearsSelectionOnceItsCodexHandleCloses() throws Exception {
        var owner = login("A");
        refresh.tick(room, now);
        codexCatalog(pending(owner).get(owner));
        await(() -> !advisor.listModels().isEmpty());
        var login = profile(owner).identity().orElseThrow();

        try (var last = advisor.codex(owner, home.resolve("unused"), home, UUID.randomUUID())) {
            assertFalse(last.running());
            advisor.enableAccount(owner, false);
            refresh.tick(room, now);
            selected(owner, "gpt-6-astra");
            assertEquals("", refresh.status(owner));
            assertFalse(refresh.tick(room, now));
        }

        // Closing the handle does not publish another roster snapshot.
        refresh.tick(room, now);
        assertTrue(advisor.selectedAccount().isEmpty());
        assertTrue(advisor.listModels().isEmpty());
        assertSame(login, profile(owner).identity().orElseThrow());
        assertFalse(profile(owner).enabled());
        assertFalse(refresh.tick(room, now + PERIOD));
    }

    @Test void usageStopFollowsTheLatestPriorityWhenTheLastCodexHandleCloses() throws Exception {
        var a = login("A");
        var b = login("B");
        var c = login("C");
        refresh.tick(room, now);
        var calls = pending(a, b);
        codexCatalog(calls.get(a));
        catalog(calls.get(b), "second", 5);
        await(() -> refresh.status(c).startsWith("正在"));
        catalog(pending(c).get(c), "third", 12);
        await(() -> !refresh.status(a).startsWith("正在") && !refresh.status(b).startsWith("正在")
                && !refresh.status(c).startsWith("正在"));
        selected(a, "gpt-6-astra");

        // The last handle can still own the login when the room reports no more work.
        try (var last = advisor.codex(a, home.resolve("unused"), home, UUID.randomUUID())) {
            assertFalse(room.researchInProgress());
            assertFalse(last.running());
            server.createContext("/v1/responses", call -> reply(call, 429, LIMITED));
            var question = new Message("Synthetic role", "Synthetic question");
            var stop = assertThrows(Advisor.RoundFailure.class,
                    () -> advisor.executeRound(a, question, false, ignored -> { }));
            assertTrue(stop.usageLimited());
            refresh.tick(room, now);
            assertTrue(profile(a).selected() && profile(a).usageLimited());
            advisor.moveAccount(c, 1);
            refresh.tick(room, now);
            assertTrue(profile(a).selected());
            assertFalse(refresh.tick(room, now));
        }
        // No new roster snapshot, user action or scheduled poll should be needed.
        refresh.tick(room, now);
        selected(c, "third");
        assertTrue(profile(a).enabled() && profile(a).usageLimited());
        assertFalse(refresh.tick(room, now));
    }

    @Test void limitFromAnEarlierLoginCannotPauseItsReplacement() throws Exception {
        var id = login("A");
        refresh.tick(room, now);
        var delayed = pending(id).get(id);
        var original = profile(id).identity().orElseThrow();
        advisor.login(id);
        assertNotSame(original, profile(id).identity().orElseThrow());
        reply(delayed, 429, LIMITED);
        refresh.tick(room, now);
        catalog(pending(id).get(id), "replacement", 34);
        await(() -> !advisor.listModels().isEmpty());
        selected(id, "replacement");
        assertFalse(profile(id).usageLimited());
        assertTrue(profile(id).usageHint().contains("66%"));
    }
}
