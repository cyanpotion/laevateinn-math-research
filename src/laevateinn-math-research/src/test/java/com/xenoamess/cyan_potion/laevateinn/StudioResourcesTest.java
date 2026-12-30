package com.xenoamess.cyan_potion.laevateinn;

import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.accounts.ChatGptAccounts.Profile;
import com.xenoamess.cyan_potion.laevateinn.accounts.UsageWindows;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import com.xenoamess.cyan_potion.mcp.AutomationBridge;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.awt.Rectangle;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.http.HttpHeaders;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

final class StudioResourcesTest {
    @TempDir Path home;

    @Test void measuresOnlyAvailableJvmDataAndRetainsLongUptimes() {
        var v = new StudioResources.Vitals(0.125, 1572864L, 93784000L);
        assertEquals("12.5%", v.cpu());
        assertEquals("1.5 MiB", v.heap());
        assertEquals("26:03:04", v.uptime());
        for (double unavailable : new double[]{-1, Double.NaN, 1.1, Double.POSITIVE_INFINITY}) {
            var missing = new StudioResources.Vitals(unavailable, -1, -1);
            assertEquals("未知", missing.cpu());
            assertEquals("未知", missing.heap());
            assertEquals("未知", missing.uptime());
        }
        var actual = StudioResources.Vitals.sample();
        assertTrue(actual.usedBytes() >= 0);
        assertTrue(actual.uptimeMillis() >= 0);
    }

    @Test void normalizesProcessTimeAcrossLogicalProcessors() {
        assertEquals(0.125, StudioResources.Vitals.averageLoad(1_000_000_000L, 2_000L, 4));
        assertEquals(1, StudioResources.Vitals.averageLoad(8_000_000_000L, 2_000L, 4));
        assertTrue(StudioResources.Vitals.averageLoad(-1, 2_000L, 4) < 0);
        assertTrue(StudioResources.Vitals.averageLoad(1, 0, 4) < 0);
        assertTrue(StudioResources.Vitals.averageLoad(1, 2_000L, 0) < 0);
    }

    @Test void unavailableCpuAndMeasurementErrorsDoNotEraseHealthyMetrics() {
        var missing = StudioResources.Vitals.sample(() -> { throw new UnsupportedOperationException(); },
                () -> 1048576L, () -> 5000L, 4);
        assertEquals("未知", missing.cpu());
        assertEquals("1.0 MiB", missing.heap());
        assertEquals("00:00:05", missing.uptime());
        var denied = StudioResources.Vitals.sample(() -> { throw new SecurityException("private"); },
                () -> 0L, () -> 5000L, 4);
        assertEquals("读取失败", denied.cpu());
        assertEquals("0.0 MiB", denied.heap());
        var refreshed = StudioResources.Vitals.sample(() -> 0L, () -> { throw new IllegalStateException(); },
                () -> 6000L, 4);
        assertEquals("0.0%", refreshed.cpu());
        assertEquals("读取失败", refreshed.heap());
        assertEquals("00:00:06", refreshed.uptime());
    }

    @Test void subscriptionReadingsExpireAndNeverHideAnExplicitUsageStop() {
        assertTrue(StudioResources.subscription(false, false, false).contains("未登录"));
        assertTrue(StudioResources.subscription(true, false, false).contains("未授权"));
        assertTrue(StudioResources.subscription(true, true, false).contains("服务未返回用量"));
        String limited = StudioResources.subscription(true, true, true);
        assertTrue(limited.contains("用量限制，已暂停"));
        assertFalse(limited.contains("%"));
        var now = Instant.now();
        var live = StudioAccountsTest.metered(now, false);
        assertTrue(StudioResources.subscription(live, now).contains("Codex 5小时余约63%"));
        assertTrue(StudioResources.subscription(live, now.plusSeconds(3600)).contains("已过期"));
        assertEquals(limited, StudioResources.subscription(StudioAccountsTest.metered(now, true), now));
    }

    @Test void resourceMeterFollowsPriorityAndNeverBorrowsAnotherRegistrationsReading() {
        var now = Instant.now();
        var selected = StudioAccountsTest.metered(now, false);
        var preferred = new Profile(UUID.randomUUID(), "首选", selected.identity(), Optional.empty(), false, false);
        var disabled = new Profile(preferred.id(), preferred.alias(), preferred.identity(), Optional.empty(),
                false, false, Optional.empty(), Optional.empty(), false);
        var missing = StudioResources.subscription(List.of(preferred, selected), now, id -> "");
        assertTrue(missing.contains("首选第 1 位") && missing.contains("暂无 Codex 窗口读数"));
        assertFalse(missing.contains("%"));
        var retry = StudioResources.subscription(List.of(preferred, selected), now,
                id -> id.equals(preferred.id()) ? "刷新失败，稍后重试" : "");
        assertTrue(retry.contains("刷新失败") && !retry.contains("暂无 Codex 窗口读数"));
        var next = StudioResources.subscription(List.of(disabled, selected), now, id -> "正在刷新");
        assertTrue(next.contains("首选第 2 位") && next.contains("Codex 5小时余约63%"));
        assertTrue(StudioResources.subscription(List.of(disabled, selected), now.plusSeconds(300), id -> "正在刷新")
                .contains("已过期"));
        assertTrue(StudioResources.subscription(List.of(disabled), now, id -> "").contains("已禁用"));
        assertTrue(StudioResources.subscription(List.of(disabled, StudioAccountsTest.metered(now, true)), now, id -> "")
                .contains("用量限制，已暂停"));
    }

    @Test void resourcePanelShowsRefreshStatusAndReasonWhenThePreferredReadingExpires() throws IOException {
        var now = Instant.parse("2026-03-15T10:00:00Z");
        var reset = now.plusSeconds(60);
        var headers = HttpHeaders.of(Map.of(
                "x-codex-primary-used-percent", List.of("12"),
                "x-codex-primary-window-minutes", List.of("300"),
                "x-codex-primary-reset-at", List.of(Long.toString(reset.getEpochSecond()))),
                (name, value) -> true);
        var backup = StudioAccountsTest.metered(now, false);
        var preferred = new Profile(UUID.randomUUID(), "首选", backup.identity(), Optional.empty(),
                false, false, Optional.empty(), UsageWindows.fromHeaders(headers, now));
        var profiles = List.of(preferred, backup);
        var live = StudioResources.subscription(profiles, reset.minusNanos(1), id -> fail("Still valid"));
        assertTrue(live.contains("88%"), live);

        var retired = Map.of(reset, "窗口已重置，等待新读数", now.plusSeconds(300), "用量读数已过期",
                now.minusNanos(1), "本机时间早于读数接收时间");
        var canvas = new StudioCanvas();
        canvas.g = canvas.frame.createGraphics();
        try {
            retired.forEach((time, reason) -> {
                for (String status : List.of("正在刷新模型…", "刷新失败，稍后重试", "模型已更新 · 无窗口读数")) {
                    String label = StudioResources.subscription(profiles, time,
                            id -> id.equals(preferred.id()) ? status : fail("Wrong login"));
                    assertTrue(label.contains(status) && label.contains(reason), label);
                    assertFalse(label.contains("%"), label);
                    assertTrue(canvas.width(label, StudioResources.usageSize(canvas, label)) <= 471, label);
                }
            });
        } finally {
            canvas.g.dispose();
        }
    }

    @Test void signedInRegistrationHasANativeDetailsButtonOnBothPages() throws Exception {
        var profile = home.resolve("profile");
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/models", exchange -> {
            try (exchange) {
                var data = """
                        {"models":[{"slug":"gpt-6-astra","display_name":"Test","visibility":"list",
                        "supported_reasoning_levels":["xhigh"]}]}
                        """.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("x-codex-primary-used-percent", "100");
                exchange.getResponseHeaders().set("x-codex-primary-window-minutes", "300");
                exchange.getResponseHeaders().set("x-codex-primary-reset-at",
                        Long.toString(Instant.now().plusSeconds(3600).getEpochSecond()));
                exchange.sendResponseHeaders(200, data.length);
                exchange.getResponseBody().write(data);
            }
        });
        server.start();
        try (var advisor = SyntheticAdvisor.open(home, profile, server.getAddress().getPort());
             var room = new ResearchSession(home, profile, false, advisor)) {
            var owner = advisor.addAccount("实验室");
            var signedOut = paint(room);
            advisor.login(owner);
            assertTrue(advisor.selectedAccount().isEmpty());
            assertTrue(advisor.profiles().getFirst().identity().isPresent());
            assertFalse(Arrays.equals(signedOut, paint(room)), "A login already has access to usage details");
            advisor.inspectModels(advisor.profiles().getFirst());
            assertTrue(advisor.selectedAccount().isEmpty());
            var profileRow = advisor.profiles().getFirst();
            assertTrue(StudioResources.subscription(profileRow, Instant.now()).contains("Codex 5小时余约0%"));
            assertFalse(profileRow.usageLimited(), "A window measurement alone cannot pause this registration");
            paint(room);
            for (var route : List.of(List.of("settings", "accounts"), List.of("more", "resources"))) {
                for (String id : route) room.execute("press", AutomationBridge.JSON.createObjectNode().put("id", id));
                var button = room.state().path("controls").valueStream()
                        .filter(c -> c.path("id").asText().equals("account_limits")).findFirst().orElseThrow();
                assertFalse(room.state().toString().contains("0%"));
                assertTrue(button.path("nativeOnly").asBoolean());
                var at = AutomationBridge.JSON.createObjectNode()
                        .put("x", button.get("x").asInt()).put("y", button.get("y").asInt());
                assertThrows(IllegalArgumentException.class, () -> room.execute("ui_click", at));
                assertThrows(IllegalArgumentException.class,
                        () -> room.execute("press", AutomationBridge.JSON.createObjectNode().put("id", "account_limits")));
            }
        } finally {
            server.stop(0);
        }
    }

    @Test void codexPresenceDoesNotClaimThatTheRequiredVersionWasVerified() throws IOException {
        String missing = StudioResources.runtime(false);
        assertTrue(missing.contains("缺少 Codex 0.180.0"));
        assertTrue(missing.contains("发行包见 README.txt"));
        assertTrue(missing.contains("源码版见 docs/getting-started.md"));
        assertFalse(missing.contains("python") || missing.contains("install_codex"));
        String present = StudioResources.runtime(true);
        assertTrue(present.contains("已找到文件"));
        assertTrue(present.contains("检查 Codex"));
        assertTrue(present.contains("主笔以当前用户权限运行联网 Shell"));
        assertFalse(present.contains("隔离副本"));
        var canvas = new StudioCanvas();
        canvas.g = canvas.frame.createGraphics();
        try {
            assertTrue(canvas.width(present, 17) <= 740, present);
        } finally {
            canvas.g.dispose();
        }
        assertFalse(present.contains("install_codex"));
    }

    @Test void countsOnlySettledAttemptsAndSeparatesReconciliationFromProgress() {
        var sent = ResearchRun.start("paper", 1, 1).dispatch("v1", "rules");
        var pending = sent.uncertain(sent.pending().id());
        assertEquals("原请求待核对", StudioResources.status(sent, false));
        assertEquals("等待回复", StudioResources.status(sent, true));
        assertEquals("原请求待核对", StudioResources.status(pending, false));
        assertEquals("原请求待核对", StudioResources.status(pending, true));
        assertTrue(StudioResources.reservation(sent, false).contains("原请求待核对"));
        assertTrue(StudioResources.reservation(sent, true).contains("等待回复"));
        assertTrue(StudioResources.reservation(pending, true).contains("请勿重复发送"));
        assertEquals("第 1 组    ·    已计 0 / 1 轮    ·    累计 0 轮", StudioResources.attempts(pending));
        var interrupted = pending.interrupted(pending.pending().id(), "模拟中断");
        assertEquals("本轮中断", StudioResources.status(interrupted, false));
        assertEquals("本轮中断", StudioResources.status(interrupted.pause().resume().instruct("a", "private"), false));
        var refused = pending.reject(pending.pending().id(), "模拟拒绝");
        assertEquals("本轮未受理", StudioResources.status(refused, false));
        assertEquals(0, refused.used());
        assertEquals("第 1 组    ·    已计 1 / 1 轮    ·    累计 1 轮", StudioResources.attempts(interrupted));
        var next = interrupted.recover().extend();
        assertEquals("第 2 组    ·    已计 0 / 1 轮    ·    累计 1 轮", StudioResources.attempts(next));
        assertEquals("已暂停", StudioResources.status(next.pause(), false));
        var custom = interrupted.recover().extend(3).dispatch("v1", "rules");
        assertEquals("第 2 组    ·    已计 0 / 3 轮    ·    累计 1 轮", StudioResources.attempts(custom));
        var retry = custom.finish(custom.pending().id(), StepReport.unverified("v1", "未核验"));
        assertEquals("第 2 组    ·    已计 1 / 3 轮    ·    累计 2 轮", StudioResources.attempts(retry));
    }

    @Test void aBudgetPauseShowsUsageForBothRejectedAndInterruptedRequests() {
        var sent = ResearchRun.start("paper", 5).dispatch("v1", "rules");
        String reason = ResearchPilot.budgetGap(sent.gaps());
        for (var run : List.of(sent.reject(sent.pending().id(), reason), sent.interrupted(sent.pending().id(), reason))) {
            assertEquals("本机预算暂停", StudioResources.status(run, false));
            assertEquals("查看用量", StudioResearch.decisionLabel(run));
            assertTrue(StudioResearch.guidance(run, false, true).contains("查看用量"));
        }
    }

    @Test void reportsSystemFreeAndTotalMemoryIndependentlyOfJvmHeap() {
        assertEquals("512.0 MiB / 4096.0 MiB", StudioResources.Vitals.memory(512L << 20, 4096L << 20));
        assertEquals("0.0 MiB / 1.0 MiB", StudioResources.Vitals.memory(0, 1L << 20));
        assertEquals("未知", StudioResources.Vitals.memory(-1, 1024));
        assertEquals("未知", StudioResources.Vitals.memory(1025, 1024));
        assertEquals("读取失败", StudioResources.Vitals.memory(Long.MIN_VALUE, 1024));
    }

    @Test void pausingCannotHideAReservedAttemptOrCountItTwice() {
        var first = ResearchRun.start("paper", 1).dispatch("v1", "rules");
        var sent = first.interrupted(first.pending().id(), "中断").recover().dispatch("v1", "rules");
        assertEquals("已暂停", StudioResources.status(sent.pause(), true));
        assertEquals("已停止", StudioResources.status(sent.stop(), false));
        assertTrue(StudioResources.reservation(sent.pause(), true).contains("第 2 轮尚未计入"));
        assertTrue(StudioResources.reservation(sent.pause(), false).contains("原请求待核对"));
        var uncertain = sent.uncertain(sent.pending().id()).pause();
        assertTrue(StudioResources.reservation(uncertain, false).contains("受理情况待核对"));
        assertEquals(1, uncertain.total());
        assertTrue(StudioResources.reservation(uncertain.reject(sent.pending().id(), "拒绝"), false).isEmpty());
    }

    @Test void queueCountsPapersIndependentlyOfChangesToConcurrencyOrTurnLimits() {
        assertEquals("委托 0 篇    ·    执行 0 篇    ·    排队 0 篇", StudioResources.queue(0, 0));
        assertEquals("委托 9 篇    ·    执行 6 篇    ·    排队 3 篇", StudioResources.queue(9, 6));
        assertEquals("委托 1 篇    ·    执行 1 篇    ·    排队 0 篇", StudioResources.queue(1, 2));
        assertEquals("并行篇数不限    ·    新论文每步每组轮次不限", StudioResources.limits(StudioSchedule.INITIAL));
        assertEquals("并行上限 2 篇    ·    新论文每步每组轮次不限",
                StudioResources.limits(new StudioSchedule(2, ResearchRun.UNLIMITED)));
        assertEquals("并行篇数不限    ·    新论文每步每组默认 10 轮",
                StudioResources.limits(new StudioSchedule(ResearchRun.UNLIMITED, 10)));
        assertEquals("并行上限 2 篇    ·    新论文每步每组默认 10 轮",
                StudioResources.limits(new StudioSchedule(2, 10)));
        assertEquals("并行上限 64 篇    ·    新论文每步每组默认 999 轮",
                StudioResources.limits(new StudioSchedule(64, 999)));
    }

    @Test void onlyNativeClicksMayChangeTheSharedScheduleFromResources() throws Exception {
        Path profile = home.resolve("profile");
        try (var session = new ResearchSession(home, profile, false)) {
            var args = AutomationBridge.JSON.createObjectNode();
            session.execute("press", args.put("id", "more"));
            session.execute("press", args.put("id", "resources"));
            var button = session.state().get("controls").valueStream()
                    .filter(item -> item.path("id").asText().equals("schedule")).findFirst().orElseThrow();
            assertTrue(button.path("nativeOnly").asBoolean());
            var point = AutomationBridge.JSON.createObjectNode()
                    .put("x", button.get("x").asInt()).put("y", button.get("y").asInt());
            session.editor = (title, initial, accept) -> {
                assertTrue(title.contains("研究调度"));
                assertEquals(StudioSchedule.INITIAL.template(), initial);
                accept.accept("并行论文=5\n每步轮次=14");
            };
            assertThrows(IllegalArgumentException.class, () -> session.execute("press", args.put("id", "schedule")));
            assertThrows(IllegalArgumentException.class, () -> session.execute("ui_click", point));
            assertEquals(StudioSchedule.INITIAL, StudioSchedule.load(profile));
            assertTrue(session.input("ui_click", point).path("ok").asBoolean());
            session.execute("press", args.put("id", "resource_refresh"));
            assertEquals(new StudioSchedule(5, 14), session.schedule);
            assertEquals(session.schedule, StudioSchedule.load(profile));
            assertEquals(0, session.delegatedPapers());
            assertEquals(0, session.runningPapers());
            assertFalse(session.advisor.signedIn());
        }
    }

    @Test void resourcePanelOpensTheCurrentResearchRecordWithoutResumingIt() throws Exception {
        Path profile = home.resolve("profile");
        var notebook = new Notebook(home, profile);
        var paper = notebook.start(notebook.topics().add("行数", "前三排共有多少座位？").id(), "");
        try (var session = new ResearchSession(home, profile, false)) {
            var args = AutomationBridge.JSON.createObjectNode();
            for (String id : List.of("library", "book_0", "research_record", "pause", "more", "resources", "resource_refresh")) {
                session.execute("press", args.put("id", id));
            }
            var before = session.run;
            assertEquals(ResearchRun.Status.PAUSED, before.status());
            var button = session.state().get("controls").valueStream()
                    .filter(item -> item.path("id").asText().equals("research_record")).findFirst().orElseThrow();
            session.execute("ui_click", AutomationBridge.JSON.createObjectNode()
                    .put("x", button.get("x").asInt()).put("y", button.get("y").asInt()));
            assertEquals("RESEARCH", session.state().get("screen").asText());
            assertEquals(before, session.run);
            assertEquals(before.id(), session.paper.id());
            assertEquals(before, notebook.run(paper.id()).orElseThrow());
            assertFalse(session.automating());
        }
    }

    @Test void panelStaysInsidePaperAndOnlyLinksAnActiveResearchRecord() throws Exception {
        try (var session = new ResearchSession(home, home.resolve("profile"), false)) {
            paint(session);
            session.paper = new PaperStore.Paper("example", "长题名".repeat(256), home, List.of());
            session.kind = Notebook.Kind.IMPORTED;
            int[] original = paint(session);
            session.paper = new PaperStore.Paper("another", "换个标题", home, List.of());
            assertArrayEquals(original, paint(session), "The resource snapshot must not reveal a paper title or ID");
            session.kind = Notebook.Kind.NOTES;
            session.run = ResearchRun.start(session.paper.id(), 7);
            session.schedule = new StudioSchedule(64, 999);
            session.progress = "正在核对材料";
            paint(session);
            session.run = session.run.dispatch("v1", "rules").pause();
            paint(session);
            assertEquals(0, session.run.used());
            assertFalse(session.advisor.signedIn());
        }
    }

    private static int[] paint(ResearchSession session) throws Exception {
        var canvas = new StudioCanvas();
        canvas.g = canvas.frame.createGraphics();
        try {
            StudioResources.paint(canvas, session);
        } finally {
            canvas.g.dispose();
        }
        var schedule = canvas.find("schedule");
        assertEquals(session.progress.isEmpty(), schedule != null);
        if (schedule != null) assertTrue(schedule.nativeOnly());
        var details = canvas.find("account_limits");
        assertEquals(session.advisor.profiles().stream().anyMatch(p -> p.identity().isPresent()), details != null);
        if (details != null) assertTrue(details.nativeOnly());
        assertEquals(1 + (session.run == null ? 0 : 1) + (schedule == null ? 0 : 3)
                + (details == null ? 0 : 1), canvas.controls.size());
        if (schedule != null) {
            assertTrue(canvas.find("budget_settings").nativeOnly());
            assertTrue(canvas.find("budget_history").nativeOnly());
        }
        assertEquals(session.run != null, canvas.find("research_record") != null);
        var button = canvas.find("resource_refresh");
        assertNotNull(button);
        assertFalse(button.nativeOnly());
        assertEquals(button.id(), canvas.hit(button.x() + button.w() / 2, button.y() + button.h() / 2));
        var bounds = new Rectangle(58, 115, 808, 599);
        for (var control : canvas.controls) {
            var area = new Rectangle(control.x(), control.y(), control.w(), control.h());
            assertTrue(bounds.contains(area));
            for (var other : canvas.controls) {
                if (control != other) assertFalse(area.intersects(other.x(), other.y(), other.w(), other.h()));
            }
        }
        for (int y = 0; y < canvas.frame.getHeight(); y++) {
            for (int x = 0; x < canvas.frame.getWidth(); x++) {
                if (canvas.frame.getRGB(x, y) != 0) assertTrue(bounds.contains(x, y));
            }
        }
        // Exclude the clock and the machine metrics that vary between samples.
        return canvas.frame.getRGB(58, 340, 808, 374, null, 0, 808);
    }
}
