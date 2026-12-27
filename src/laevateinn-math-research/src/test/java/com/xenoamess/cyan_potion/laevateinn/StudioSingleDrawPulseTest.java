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
        assertTrue(panel.emptyHint().contains("等待检索结果"));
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
        assertEquals("", panel.activityDetail(4 * SECOND));
        panel.activity(Phase.ACCEPTED, 5 * SECOND);
        assertFalse(panel.emptyHint().contains("保活"));
        panel.activity(Phase.ACCEPTED, 6 * SECOND);
        panel.activity(Phase.HEARTBEAT, 35 * SECOND);
        panel.activity(Phase.HEARTBEAT, 65 * SECOND);
        assertEquals("本轮受理后已等待 01:04", panel.transcriptHeader(69 * SECOND));
        assertEquals("最近一次服务事件 · 4 秒前", panel.eventAge(69 * SECOND));
        assertTrue(panel.emptyHint().contains("只收到保活信号"));
        assertFalse(panel.emptyHint().contains("检索已"));
    }

    @Test void prolongedHeartbeatsShowTheSameStatusInBothViewsWithoutInventingProgress(@TempDir Path home)
            throws Exception {
        long now = 267 * SECOND + 900_000_000L;
        panel.activity(Phase.ACCEPTED, 0);
        panel.activity(Phase.HEARTBEAT, 30 * SECOND);
        assertFalse(panel.backgroundHint(60 * SECOND - 1).contains("等候较久"));
        assertTrue(panel.backgroundHint(60 * SECOND).contains("等候较久"));
        panel.activity(Phase.HEARTBEAT, 265 * SECOND);
        assertEquals("已受理 · 保活信号只表示服务有回应", panel.stage());
        assertEquals("最近一次服务事件 · 2 秒前", panel.eventAge(now));
        assertEquals("受理后已等待 04:27  ·  尚无检索进度或公开正文", panel.activityDetail(now));
        assertTrue(panel.backgroundHint(now).contains("「后台抽卡」"));
        assertTrue(panel.backgroundHint(now).contains("回思维池"));
        try (var room = new ResearchSession(home, home.resolve("profile"), false)) {
            var c = new StudioCanvas();
            c.g = c.frame.createGraphics();
            try {
                panel.paint(c, room, now);
                assertNotNull(c.find("draw_background"));
                assertTrue(98 + c.width(panel.stage(), 19) + 20 <= 842 - c.width(panel.eventAge(now), 17));
                assertTrue(c.width(panel.backgroundHint(now) + "取消无法撤回已发出的请求。", 17) <= 770);
                assertTrue(c.width(panel.activityDetail(now), 17) <= 770);
                int[] status = c.frame.getRGB(74, 570, 770, 32, null, 0, 770);
                panel.press("draw_live");
                panel.paint(c, room, now);
                assertArrayEquals(status, c.frame.getRGB(74, 570, 770, 32, null, 0, 770));
                assertNotNull(c.find("draw_background"));
                assertTrue(c.width(panel.emptyHint(), 18) <= 708);
                assertEquals("本轮受理后已等待 04:27", panel.transcriptHeader(now));
                panel.activity(Phase.SEARCHED, now);
                panel.activity(Phase.GENERATING, now + SECOND);
                panel.append("公开正文");
                panel.activity(Phase.HEARTBEAT, now + 2 * SECOND);
                assertTrue(c.width(panel.activityDetail(now + 86_400 * SECOND), 17) <= 770);
            } finally {
                c.g.dispose();
            }
        }
    }

    @Test void onlyActualSearchAndNonblankOutputAdvanceTheirOwnTimestamps() {
        panel.activity(Phase.ACCEPTED, 0);
        panel.activity(Phase.SEARCHING, SECOND);
        panel.activity(Phase.HEARTBEAT, 45 * SECOND);
        assertEquals("检索开始于 49 秒前  ·  等待公开正文  ·  上次保活 5 秒前", panel.activityDetail(50 * SECOND));
        panel.activity(Phase.SEARCHED, 60 * SECOND);
        panel.activity(Phase.GENERATING, 62 * SECOND);
        panel.append("第一行公开正文");
        panel.activity(Phase.GENERATING, 65 * SECOND);
        panel.append("\n ");
        panel.activity(Phase.HEARTBEAT, 100 * SECOND);
        assertEquals("检索完成于 50 秒前  ·  上次公开正文 48 秒前  ·  上次保活 10 秒前",
                panel.activityDetail(110 * SECOND));
        assertFalse(panel.backgroundHint(110 * SECOND).contains("等候较久"));
        panel.activity(Phase.COMPLETED, 111 * SECOND);
        assertEquals("", panel.activityDetail(111 * SECOND));
        assertEquals("", panel.backgroundHint(111 * SECOND));
    }

    @Test void theLocalLabelOnABlankDeltaDoesNotCountAsPublicText() {
        var output = new StudioDraw.Output();
        panel.progress("本轮抽卡");
        output.next(panel.progress);
        output.activity(Phase.ACCEPTED, SECOND);
        output.activity(Phase.GENERATING, 5 * SECOND);
        output.accept(" \n");
        output.drainActivity(panel);
        panel.append(output.drain());
        assertTrue(panel.activityDetail(7 * SECOND).contains("尚无检索进度或公开正文"));
        assertFalse(panel.stage().contains("已收到公开正文"));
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
        assertEquals("", panel.activityDetail(180 * SECOND));
        assertEquals("", panel.backgroundHint(180 * SECOND));
        panel.progress("准备重新请求");
        assertEquals("尚未收到服务事件", panel.eventAge(181 * SECOND));
        assertEquals("", panel.activityDetail(181 * SECOND));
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
        assertEquals("", panel.backgroundHint(2 * SECOND));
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
                assertFalse(Arrays.equals(hints, c.frame.getRGB(98, 315, 708, 160, null, 0, 708)));
                assertTrue(panel.emptyHint().contains("只收到保活信号"));
                panel.append("第一段公开文字");
                panel.paint(c, room, 32 * SECOND);
                assertEquals("模型公开输出", panel.transcriptHeader(32 * SECOND));
                assertTrue(panel.activityDetail(32 * SECOND).contains("上次公开正文"));
                assertTrue(Arrays.stream(c.frame.getRGB(98, 315, 708, 160, null, 0, 708))
                        .allMatch(p -> p == hints[0]));
            } finally {
                c.g.dispose();
            }
        }
    }
}
