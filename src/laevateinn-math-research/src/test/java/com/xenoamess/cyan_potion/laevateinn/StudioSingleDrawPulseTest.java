package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity.Phase;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

final class StudioSingleDrawPulseTest {
    private static final long SECOND = 1_000_000_000L;
    private final StudioDrawWait panel = new StudioDrawWait(1, 0);

    @Test void aSearchInTheAdmissionFrameKeepsTheOriginalWaitClockAndLatestActivity() {
        var output = new StudioDraw.Output();
        output.activity(Phase.ACCEPTED, SECOND);
        output.activity(Phase.SEARCHING, SECOND);
        output.drainActivity(panel);
        assertEquals("本轮受理后已等待 00:50", panel.transcriptHeader(51 * SECOND));
        assertTrue(panel.emptyHint().contains("模型公开的回复"));
        output.activity(Phase.HEARTBEAT, 53 * SECOND);
        output.drainActivity(panel);
        assertEquals("本轮受理后已等待 01:00", panel.transcriptHeader(61 * SECOND));
        assertEquals("最近一次服务事件 · 8 秒前", panel.eventAge(61 * SECOND));
    }

    @Test void repeatedAcceptanceBeforeTheFirstTickKeepsTheEarliestTimestamp() {
        var output = new StudioDraw.Output();
        output.activity(Phase.ACCEPTED, 0);
        output.activity(Phase.ACCEPTED, SECOND);
        output.drainActivity(panel);
        assertEquals("本轮受理后已等待 00:50", panel.transcriptHeader(50 * SECOND));
        assertEquals("最近一次服务事件 · 49 秒前", panel.eventAge(50 * SECOND));
    }

    @Test void heartbeatsRefreshOnlyTheLastEventAndCannotEstablishAcceptance() {
        panel.activity(Phase.CONNECTED, SECOND);
        assertEquals("尚未收到服务事件", panel.eventAge(2 * SECOND));
        panel.activity(Phase.HEARTBEAT, 3 * SECOND);
        assertEquals("模型公开输出", panel.transcriptHeader(4 * SECOND));
        assertTrue(panel.emptyHint().contains("等待受理确认"));
        panel.activity(Phase.ACCEPTED, 5 * SECOND);
        panel.activity(Phase.ACCEPTED, 6 * SECOND);
        panel.activity(Phase.HEARTBEAT, 35 * SECOND);
        panel.activity(Phase.HEARTBEAT, 65 * SECOND);
        assertEquals("本轮受理后已等待 01:04", panel.transcriptHeader(69 * SECOND));
        assertEquals("最近一次服务事件 · 4 秒前", panel.eventAge(69 * SECOND));
        assertTrue(panel.emptyHint().contains("首次受理"));
        assertFalse(panel.emptyHint().contains("检索"));
    }

    @Test void aLocalTimeoutDoesNotRefreshTheStreamAndANewRequestStartsFresh() {
        panel.activity(Phase.ACCEPTED, 0);
        panel.activity(Phase.SEARCHING, SECOND);
        panel.activity(Phase.HEARTBEAT, 30 * SECOND);
        assertEquals("本轮受理后已等待 03:00", panel.transcriptHeader(180 * SECOND));
        panel.activity(Phase.STALLED, 180 * SECOND);
        assertEquals("最近一次服务事件 · 150 秒前", panel.eventAge(180 * SECOND));
        assertEquals("模型公开输出", panel.transcriptHeader(180 * SECOND));
        assertTrue(panel.emptyHint().contains("关闭连接"));
        panel.progress("准备重新请求");
        assertEquals("尚未收到服务事件", panel.eventAge(181 * SECOND));
        assertEquals("模型公开输出", panel.transcriptHeader(181 * SECOND));
        panel.activity(Phase.ACCEPTED, 182 * SECOND);
        panel.activity(Phase.GENERATING, 183 * SECOND);
        assertEquals("本轮受理后已等待 00:01", panel.transcriptHeader(183 * SECOND));
        panel.activity(Phase.COMPLETED, 184 * SECOND);
        assertEquals("模型公开输出", panel.transcriptHeader(185 * SECOND));
    }

    @Test void cancellationStopsShowingWaitTimeWithoutResettingTheLastEvent() {
        panel.activity(Phase.ACCEPTED, SECOND);
        assertTrue(panel.requestCancel());
        panel.progress("正在取消…");
        assertEquals("模型公开输出", panel.transcriptHeader(2 * SECOND));
        assertEquals("最近一次服务事件 · 1 秒前", panel.eventAge(2 * SECOND));
        assertTrue(panel.emptyHint().contains("已审核的题卡会保留"));
    }

    @Test void firstPublicLineReplacesWaitingAndBackgroundHints(@TempDir Path home) throws Exception {
        try (var room = new ResearchSession(home, home.resolve("profile"), false)) {
            var c = new StudioCanvas();
            c.g = c.frame.createGraphics();
            try {
                panel.press("draw_live");
                panel.activity(Phase.ACCEPTED, SECOND);
                panel.paint(c, room, SECOND);
                assertNotNull(c.find("draw_background"));
                int[] hints = c.frame.getRGB(98, 315, 708, 160, null, 0, 708);
                assertTrue(Arrays.stream(hints).anyMatch(p -> p != hints[0]));
                panel.append(" \n");
                panel.activity(Phase.HEARTBEAT, 31 * SECOND);
                panel.paint(c, room, 31 * SECOND);
                assertArrayEquals(hints, c.frame.getRGB(98, 315, 708, 160, null, 0, 708));
                panel.append("第一段公开文字");
                panel.paint(c, room, 32 * SECOND);
                assertEquals("模型公开输出", panel.transcriptHeader(32 * SECOND));
                assertTrue(Arrays.stream(c.frame.getRGB(98, 315, 708, 160, null, 0, 708))
                        .allMatch(p -> p == hints[0]));
            } finally {
                c.g.dispose();
            }
        }
    }
}
