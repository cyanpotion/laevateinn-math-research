package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.accounts.ChatGptAccounts.Profile;
import com.xenoamess.cyan_potion.laevateinn.accounts.UsageWindows;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.auth.ChatGptAuth.Account;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Outcome;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Usage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.net.http.HttpHeaders;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(30)
class StudioRegistrationUsageTest {
    @TempDir Path home;

    private static Profile account(String alias) {
        return new Profile(UUID.randomUUID(), alias, Optional.of(new Account("same@example.test", true)),
                Optional.empty(), false, false);
    }

    private static Function<UUID, String> rows(StudioBudget budget, UUID owner) throws InterruptedException {
        while (true) {
            var result = budget.registrationUsage();
            if (!result.apply(owner).contains("正在汇总")) return result;
            Thread.sleep(10);
        }
    }

    @Test void registrationFollowsTheAccountAcrossReorderAndRestartIncludingPartialReceipts() throws Exception {
        var first = account("甲");
        var second = account("乙");
        var budget = new StudioBudget(home);
        budget.begin(first.id(), "private-paper", 4, false, "private-model", UUID.randomUUID())
                .finish(new Usage(Outcome.COMPLETED, 3_000_000_000L, 7));
        budget.begin(first.id(), "another", 0, false, "another-model", UUID.randomUUID())
                .finish(new Usage(Outcome.COMPLETED, -1, 8));
        budget.begin(second.id(), "private-paper", 5, false, "model", UUID.randomUUID())
                .finish(new Usage(Outcome.FAILED, 0, -1));

        var file = home.resolve("research-budget/requests.bin");
        byte[] saved = Files.readAllBytes(file);
        for (var ledger : List.of(budget, new StudioBudget(home))) {
            var usage = rows(ledger, first.id());
            assertSame(usage, ledger.registrationUsage());
            assertEquals("本机暂无请求记录", usage.apply(UUID.randomUUID()));
            assertTrue(usage.apply(first.id()).contains("本机已结束 2 次"));
            assertTrue(usage.apply(first.id()).contains("输入 token  已报 3000000000，1 次未知"));
            assertTrue(usage.apply(first.id()).contains("输出 token  15"));
            assertTrue(usage.apply(second.id()).contains("输入 token  0  ·  输出 token  1 次未知"));
            for (var order : List.of(List.of(first, second), List.of(second, first))) {
                String report = StudioAccounts.usageReport(order, Instant.now(), ignored -> "", usage);
                int split = report.indexOf("第 2 位");
                assertTrue(report.substring(0, split).contains(usage.apply(order.getFirst().id())));
                assertTrue(report.substring(split).contains(usage.apply(order.getLast().id())));
                assertTrue(report.contains("自动研究和中文伴读") && report.contains("登记位")
                        && report.contains("不能据此推算订阅余额"));
                for (var hidden : List.of("private-", "same@example", first.id().toString(), second.id().toString()))
                    assertFalse(report.contains(hidden));
            }
        }
        assertArrayEquals(saved, Files.readAllBytes(file));
    }

    @Test void aWriterCannotBlockThePageAndInFlightRequestsAreNotMissingReceipts() throws Exception {
        var budget = new StudioBudget(home);
        var owner = UUID.randomUUID();
        try (var ticket = budget.begin(owner, "paper", 4, false, "model", UUID.randomUUID())) {
            synchronized (budget) {
                var page = CompletableFuture.supplyAsync(budget::registrationUsage, Thread::startVirtualThread);
                assertTrue(page.get(5, TimeUnit.SECONDS).apply(owner).contains("正在汇总"));
            }
            String pending = rows(budget, owner).apply(owner);
            assertTrue(pending.contains("进行中 1 次"));
            assertFalse(pending.contains("未知"));
            ticket.finish(new Usage(Outcome.COMPLETED, 11, 13));
            synchronized (budget) {
                assertTrue(budget.registrationUsage().apply(owner).contains("上次记录"));
            }
            String closed = rows(budget, owner).apply(owner);
            assertTrue(closed.contains("本机已结束 1 次") && closed.contains("输入 token  11  ·  输出 token  13"));
            assertFalse(closed.contains("进行中"));
        }
    }

    @Test void twoAccountsWithBothCodexWindowsAndLocalCountsStillFitOnePage() throws Exception {
        var now = Instant.now();
        var windows = UsageWindows.fromHeaders(HttpHeaders.of(Map.of(
                "x-codex-primary-used-percent", List.of("15"), "x-codex-primary-window-minutes", List.of("300"),
                "x-codex-secondary-used-percent", List.of("30"), "x-codex-secondary-window-minutes", List.of("10080")),
                (k, v) -> true), now);
        var accounts = List.of(account("甲"), account("乙")).stream().map(a -> new Profile(a.id(), a.alias(),
                a.identity(), Optional.empty(), false, false, Optional.empty(), windows)).toList();
        var budget = new StudioBudget(home);
        for (var account : accounts) {
            budget.begin(account.id(), "paper", 1, false, "model", UUID.randomUUID())
                    .finish(new Usage(Outcome.COMPLETED, 12345678, 9876543));
        }
        String report = StudioAccounts.usageReport(accounts, now, ignored -> "", rows(budget, accounts.getFirst().id()));
        assertEquals(2, report.lines().filter(line -> line.contains("输入 token  12345678")).count());
        assertEquals(2, report.lines().filter(line -> line.contains("副窗口")).count());
        var canvas = new StudioCanvas();
        canvas.g = canvas.frame.createGraphics();
        try {
            assertEquals(1, new StudioOpeningPages(report, 746, canvas.metrics(19)).count(), report);
        } finally {
            canvas.g.dispose();
        }
    }

    @Test void damagedRecordsAreNeverReportedAsZeroConsumption() throws Exception {
        Files.createDirectory(home.resolve("research-budget"));
        Files.writeString(home.resolve("research-budget/requests.bin"), "broken");
        assertEquals("本机记录无法核对，用量未知", new StudioBudget(home).registrationUsage().apply(UUID.randomUUID()));
    }

    @Test void localDetailsRefreshAfterOpeningWithoutExposingCountersToAutomation() throws Exception {
        var profile = home.resolve("player");
        try (var advisor = SyntheticAdvisor.open(home, profile, (id, browser) -> {});
             var room = new ResearchSession(home, profile, true, advisor)) {
            var owner = advisor.addAccount("甲");
            advisor.login(owner);
            advisor.enableAccount(owner, false);
            for (var id : List.of("settings", "accounts"))
                assertTrue(room.execute("press", JSON.createObjectNode().put("id", id)).path("ok").asBoolean());
            var control = room.state().path("controls").valueStream()
                    .filter(c -> c.path("id").asText().equals("account_limits")).findFirst().orElseThrow();
            assertTrue(control.path("nativeOnly").asBoolean());
            assertTrue(room.input("ui_click", JSON.createObjectNode().put("x", control.get("x").intValue())
                    .put("y", control.get("y").intValue())).path("ok").asBoolean());
            assertEquals("用量详情", room.reportTitle);
            room.budget.begin(owner, "paper", 0, false, "model", UUID.randomUUID())
                    .finish(new Usage(Outcome.COMPLETED, 123456789, 19));
            while (!room.report.contains("输入 token  123456789")) {
                room.tick();
                Thread.sleep(10);
            }
            assertFalse(room.state().toString().contains("123456789"));
        }
    }
}
