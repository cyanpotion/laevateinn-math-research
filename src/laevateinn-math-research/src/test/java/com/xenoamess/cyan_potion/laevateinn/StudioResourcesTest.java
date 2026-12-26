package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.mcp.AutomationBridge;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.awt.Rectangle;
import java.nio.file.Path;
import java.util.List;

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

    @Test void subscriptionUnknownDoesNotHideAnExplicitUsageStop() {
        assertTrue(StudioResources.subscription(false, false, false).contains("未登录"));
        assertTrue(StudioResources.subscription(true, false, false).contains("未授权"));
        assertTrue(StudioResources.subscription(true, true, false).contains("剩余比例未知"));
        String limited = StudioResources.subscription(true, true, true);
        assertTrue(limited.contains("已达上限，已暂停"));
        assertFalse(limited.contains("%"));
    }

    @Test void codexPresenceDoesNotClaimThatTheRequiredVersionWasVerified() {
        String missing = StudioResources.runtime(false, true);
        assertTrue(missing.contains("Codex 要求 0.180.0"));
        assertTrue(missing.endsWith("python -I -B tools/install_codex.py"));
        assertTrue(StudioResources.runtime(false, false).endsWith("python3 -I -B tools/install_codex.py"));
        String present = StudioResources.runtime(true, true);
        assertTrue(present.contains("已找到文件"));
        assertTrue(present.contains("检查 Codex"));
        assertTrue(present.contains("Shell 关闭"));
        assertFalse(present.contains("install_codex"));
    }

    @Test void countsOnlySettledAttemptsAndSeparatesReconciliationFromProgress() {
        var sent = ResearchRun.start("paper", 1, 1).dispatch("v1", "rules");
        var pending = sent.uncertain(sent.pending().id());
        assertEquals("受理情况待核对", StudioResources.status(pending));
        assertEquals("第 1 组    ·    已计 0 / 1 次    ·    累计 0 次", StudioResources.attempts(pending));
        var interrupted = pending.interrupted(pending.pending().id(), "模拟中断");
        assertEquals("等待处理", StudioResources.status(interrupted));
        assertEquals("第 1 组    ·    已计 1 / 1 次    ·    累计 1 次", StudioResources.attempts(interrupted));
        var next = interrupted.recover().extend();
        assertEquals("第 2 组    ·    已计 0 / 1 次    ·    累计 1 次", StudioResources.attempts(next));
        assertEquals("已暂停", StudioResources.status(next.pause()));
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
        assertTrue(StudioResources.reservation(sent.pause()).contains("第 2 次尚未计入"));
        var uncertain = sent.uncertain(sent.pending().id()).pause();
        assertTrue(StudioResources.reservation(uncertain).contains("受理情况待核对"));
        assertEquals(1, uncertain.total());
        assertTrue(StudioResources.reservation(uncertain.reject(sent.pending().id(), "拒绝")).isEmpty());
    }

    @Test void resourcePanelOpensTheCurrentResearchRecordWithoutResumingIt() throws Exception {
        try (var session = new ResearchSession(home, home.resolve("profile"), false)) {
            var args = AutomationBridge.JSON.createObjectNode();
            session.execute("press", args.put("id", "pool"));
            session.execute("add_topic", AutomationBridge.JSON.createObjectNode()
                    .put("title", "行数").put("question", "前三排共有多少座位？"));
            for (String id : List.of("start", "pause", "more", "resources", "resource_refresh")) {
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
        }
    }

    @Test void panelStaysInsidePaperAndOnlyLinksAnActiveResearchRecord() throws Exception {
        try (var session = new ResearchSession(home, home.resolve("profile"), false)) {
            paint(session);
            session.paper = new PaperStore.Paper("example", "长题名".repeat(256), home, List.of());
            session.kind = Notebook.Kind.IMPORTED;
            paint(session);
            session.kind = Notebook.Kind.NOTES;
            session.run = ResearchRun.start("example", 7);
            session.progress = "正在核对材料";
            paint(session);
            session.run = session.run.dispatch("v1", "rules").pause();
            paint(session);
            assertEquals(0, session.run.used());
            assertFalse(session.advisor.signedIn());
        }
    }

    private static void paint(ResearchSession session) throws Exception {
        var canvas = new StudioCanvas();
        canvas.g = canvas.frame.createGraphics();
        try {
            StudioResources.paint(canvas, session);
        } finally {
            canvas.g.dispose();
        }
        assertEquals(session.run == null ? 1 : 2, canvas.controls.size());
        assertEquals(session.run != null, canvas.find("research_record") != null);
        var button = canvas.find("resource_refresh");
        assertNotNull(button);
        assertFalse(button.nativeOnly());
        assertEquals(button.id(), canvas.hit(button.x() + button.w() / 2, button.y() + button.h() / 2));
        var bounds = new Rectangle(58, 115, 808, 599);
        for (int y = 0; y < canvas.frame.getHeight(); y++) {
            for (int x = 0; x < canvas.frame.getWidth(); x++) {
                if (canvas.frame.getRGB(x, y) != 0) assertTrue(bounds.contains(x, y));
            }
        }
    }
}
