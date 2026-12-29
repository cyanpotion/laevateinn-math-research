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
        output.drainTo(panel);
        assertEquals("受理后已等待 00:50", panel.transcriptHeader(51 * SECOND));
        assertTrue(panel.emptyHint().contains("等待检索结果"));
        output.activity(Phase.HEARTBEAT, 53 * SECOND);
        output.drainTo(panel);
        assertEquals("受理后已等待 01:00", panel.transcriptHeader(61 * SECOND));
        assertEquals("最近一次服务事件 · 8 秒前", panel.eventAge(61 * SECOND));
    }

    @Test void repeatedAcceptanceBeforeTheFirstTickKeepsTheEarliestTimestamp() {
        var output = new StudioDraw.Output();
        output.activity(Phase.ACCEPTED, 0);
        output.activity(Phase.ACCEPTED, SECOND);
        output.drainTo(panel);
        assertEquals("受理后已等待 00:50", panel.transcriptHeader(50 * SECOND));
        assertEquals("最近一次服务事件 · 49 秒前", panel.eventAge(50 * SECOND));
    }

    @Test void oneTickPreservesSearchProgressEvenWhenTheFirstDeltaIsBlank() {
        var output = new StudioDraw.Output();
        output.activity(Phase.ACCEPTED, SECOND);
        output.activity(Phase.SEARCHED, 5 * SECOND);
        output.activity(Phase.GENERATING, 6 * SECOND);
        output.accept("  \n");
        output.activity(Phase.HEARTBEAT, 7 * SECOND);
        output.drainTo(panel);
        assertEquals("已完成一次网页检索", panel.status());
        assertEquals("检索完成于 5 秒前  ·  等待公开正文  ·  上次保活 3 秒前", panel.activityDetail(10 * SECOND));
        assertFalse(panel.stage().contains("已收到公开正文"));
        output.activity(Phase.GENERATING, 12 * SECOND);
        output.accept("公开正文");
        output.drainTo(panel);
        assertEquals("检索完成于 10 秒前  ·  上次公开正文 3 秒前", panel.activityDetail(15 * SECOND));
    }

    @Test void thePoolRefreshesOnlyForPublicMilestonesAndKeepsTheRequestNumber(@TempDir Path home) throws Exception {
        try (var room = new ResearchSession(home, home.resolve("profile"), false)) {
            room.screen = ResearchSession.Screen.POOL;
            room.drawWait = panel;
            room.drawBackground = true;
            String number = " · 请求 23ecd5f5-67dd-4026-82dd-34198a7b28da";
            panel.progress("正在检索 1 张" + number);
            var output = new StudioDraw.Output();
            long start = room.revision();
            output.activity(Phase.HEARTBEAT, SECOND);
            room.tickDraw(SECOND, output);
            assertEquals(start, room.revision());
            assertEquals("正在检索 1 张" + number, room.drawStatus());
            output.activity(Phase.ACCEPTED, 2 * SECOND);
            room.tickDraw(2 * SECOND, output);
            assertEquals("服务已受理，等待检索进度" + number, room.drawStatus());
            output.activity(Phase.SEARCHING, 3 * SECOND);
            room.tickDraw(3 * SECOND, output);
            assertEquals("正在检索网页" + number, room.drawStatus());
            output.activity(Phase.HEARTBEAT, 4 * SECOND);
            room.tickDraw(4 * SECOND, output);
            assertEquals(start + 2, room.revision());
            output.activity(Phase.SEARCHED, 5 * SECOND);
            room.tickDraw(5 * SECOND, output);
            assertEquals("已完成一次网页检索" + number, room.drawStatus());
            for (int i = 6; i < 10; i++) {
                output.activity(Phase.GENERATING, i * SECOND);
                output.accept("SYNTHETIC-CANDIDATE");
                room.tickDraw(i * SECOND, output);
                assertEquals("正在接收公开正文" + number, room.drawStatus());
            }
            assertEquals(start + 4, room.revision());
            output.activity(Phase.COMPLETED, 10 * SECOND);
            room.tickDraw(10 * SECOND, output);
            assertEquals("已收到回复，等待审核结果" + number, room.drawStatus());
            assertEquals(start + 5, room.revision());
        }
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
        assertEquals("受理后已等待 01:04", panel.transcriptHeader(69 * SECOND));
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
                assertEquals("受理后已等待 04:27", panel.transcriptHeader(now));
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
        panel.progress("正在检索 1 张");
        output.next(panel.progress);
        output.activity(Phase.ACCEPTED, SECOND);
        output.activity(Phase.GENERATING, 5 * SECOND);
        output.accept(" \n");
        output.drainTo(panel);
        assertTrue(panel.activityDetail(7 * SECOND).contains("尚无检索进度或公开正文"));
        assertFalse(panel.stage().contains("已收到公开正文"));
    }

    @Test void progressAndLocalTimeoutDoNotRestartTheRequestClock() {
        panel.activity(Phase.ACCEPTED, 0);
        panel.activity(Phase.SEARCHING, SECOND);
        panel.activity(Phase.HEARTBEAT, 30 * SECOND);
        panel.progress("等待服务回应");
        assertEquals("受理后已等待 03:00", panel.transcriptHeader(180 * SECOND));
        panel.activity(Phase.STALLED, 180 * SECOND);
        assertEquals("最近一次服务事件 · 150 秒前", panel.eventAge(180 * SECOND));
        assertEquals("模型公开输出", panel.transcriptHeader(180 * SECOND));
        assertTrue(panel.emptyHint().contains("关闭连接"));
        assertEquals("", panel.activityDetail(180 * SECOND));
        assertEquals("", panel.backgroundHint(180 * SECOND));
    }

    @Test void completionEndsTheWaitEvenWithoutPublicText() {
        panel.activity(Phase.ACCEPTED, SECOND);
        panel.activity(Phase.GENERATING, 2 * SECOND);
        assertEquals("受理后已等待 00:01", panel.transcriptHeader(2 * SECOND));
        panel.activity(Phase.COMPLETED, 3 * SECOND);
        assertEquals("模型公开输出", panel.transcriptHeader(4 * SECOND));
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

    @Test void firstPublicLineRetainsTheServiceAndHeartbeatRows(@TempDir Path home) throws Exception {
        try (var room = new ResearchSession(home, home.resolve("profile"), false)) {
            var c = new StudioCanvas();
            c.g = c.frame.createGraphics();
            try {
                panel.press("draw_live");
                panel.activity(Phase.ACCEPTED, SECOND);
                panel.paint(c, room, SECOND);
                assertNotNull(c.find("draw_background"));
                int[] service = c.frame.getRGB(98, 267, 708, 27, null, 0, 708);
                assertTrue(Arrays.stream(service).anyMatch(p -> p != service[0]));
                assertNull(c.find("draw_text"));
                panel.append(" \n");
                panel.activity(Phase.HEARTBEAT, 31 * SECOND);
                panel.paint(c, room, 31 * SECOND);
                assertArrayEquals(service, c.frame.getRGB(98, 267, 708, 27, null, 0, 708));
                int[] waiting = c.frame.getRGB(98, 267, 708, 3 * 28, null, 0, 708);
                assertNull(c.find("draw_text"));
                assertTrue(panel.emptyHint().contains("只收到保活信号"));
                panel.append("第一段公开文字");
                panel.paint(c, room, 32 * SECOND);
                assertEquals("模型公开输出", panel.transcriptHeader(32 * SECOND));
                assertTrue(panel.activityDetail(32 * SECOND).contains("上次公开正文"));
                assertArrayEquals(waiting, c.frame.getRGB(98, 267, 708, 3 * 28, null, 0, 708));
                assertNotNull(c.find("draw_text"));
                var line = c.frame.getRGB(191, 351, 615, 27, null, 0, 615);
                assertTrue(Arrays.stream(line).anyMatch(p -> p != line[0]));
            } finally {
                c.g.dispose();
            }
        }
    }
}
