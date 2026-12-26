package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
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

    @Test void panelStaysInsidePaperAndOffersOnlyLocalRefresh() throws Exception {
        try (var session = new ResearchSession(home, home.resolve("profile"), false)) {
            paint(session);
            session.paper = new PaperStore.Paper("example", "长题名".repeat(256), home, List.of());
            session.kind = Notebook.Kind.IMPORTED;
            paint(session);
            session.kind = Notebook.Kind.NOTES;
            session.run = ResearchRun.start("example", 7);
            session.progress = "正在核对材料";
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
        assertEquals(1, canvas.controls.size());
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
