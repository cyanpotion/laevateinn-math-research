package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity.Phase;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

final class StudioRetryWaitTest {
    private static final long SECOND = 1_000_000_000L;
    private static final String RETRY = "Codex 正在重连，同一轮继续，不另开一批";
    private static final String REQUEST = " · 请求 11223344-2233-4455-6677-8899aabbccdd";
    private final StudioDrawWait panel = new StudioDrawWait(1, 0);

    @Test void reconnectingDoesNotStartANewClockOrCountAsAServerHeartbeat() {
        var output = new StudioDraw.Output();
        panel.progress("正在检索 1 张" + REQUEST);
        output.activity(Phase.ACCEPTED, SECOND);
        output.activity(Phase.RETRYING, 14 * SECOND);
        output.drainTo(panel);
        assertEquals(RETRY, panel.stage());
        assertEquals(RETRY + REQUEST, panel.status());
        assertEquals("受理后已等待 00:14", panel.transcriptHeader(15 * SECOND));
        assertEquals("最近一次服务事件 · 14 秒前", panel.eventAge(15 * SECOND));
        assertTrue(panel.emptyHint().contains("重连"));
        assertTrue(panel.activityDetail(15 * SECOND).contains("等待连接恢复"));
        output.activity(Phase.RETRYING, 16 * SECOND);
        output.activity(Phase.HEARTBEAT, 17 * SECOND);
        output.drainTo(panel);
        assertEquals(RETRY, panel.stage());
        assertEquals(RETRY + REQUEST, panel.status());
        assertEquals("最近一次服务事件 · 1 秒前", panel.eventAge(18 * SECOND));
        assertEquals("受理后已等待 00:17", panel.transcriptHeader(18 * SECOND));
        output.activity(Phase.SEARCHING, 19 * SECOND);
        output.drainTo(panel);
        assertEquals("正在检索网页" + REQUEST, panel.status());
        assertTrue(panel.emptyHint().contains("等待检索结果"));
        assertEquals("受理后已等待 00:19", panel.transcriptHeader(20 * SECOND));
        output.activity(Phase.GENERATING, 21 * SECOND);
        output.accept("首次输出");
        output.drainTo(panel);
        assertTrue(panel.stage().contains("已收到公开正文"));
        assertEquals("正在接收公开正文" + REQUEST, panel.status());
        assertTrue(panel.activityDetail(22 * SECOND).contains("上次公开正文 1 秒前"));
    }

    @Test void hiddenPreviewIsMarkedInterruptedAndOnlyNewEventsEstablishProgress() {
        panel.activity(Phase.ACCEPTED, SECOND);
        panel.activity(Phase.SEARCHED, SECOND);
        panel.activity(Phase.GENERATING, 2 * SECOND);
        panel.append("部分文字");
        panel.activity(Phase.RETRYING, 3 * SECOND);
        assertEquals(RETRY, panel.status());
        assertTrue(panel.emptyHint().contains("中断片段"));
        assertTrue(panel.emptyHint().contains("以本机审核为准"));
        assertTrue(panel.activityDetail(4 * SECOND).contains("从头显示"));
        panel.activity(Phase.GENERATING, 5 * SECOND);
        assertEquals("等待公开正文", panel.stage());
        assertEquals("服务已受理，等待检索进度", panel.status());
        assertFalse(panel.activityDetail(5 * SECOND).contains("检索完成"));
        panel.append("部分文字及其后文");
        assertTrue(panel.stage().contains("已收到公开正文"));
        assertTrue(panel.activityDetail(6 * SECOND).contains("上次公开正文 1 秒前"));
        panel.activity(Phase.COMPLETED, 7 * SECOND);
        assertEquals("响应已结束", panel.stage());
        assertEquals("已收到回复，等待审核结果", panel.status());
        assertEquals("", panel.activityDetail(8 * SECOND));
    }

    @Test void cancellationAndTimeoutSupersedeTheReconnectNotice() {
        panel.activity(Phase.RETRYING, SECOND);
        assertEquals("尚未收到服务事件", panel.eventAge(2 * SECOND));
        panel.activity(Phase.STALLED, 3 * SECOND);
        assertEquals("等待服务进展超时", panel.stage());
        assertEquals("等待服务进展超时", panel.status());
        assertTrue(panel.emptyHint().contains("关闭连接"));
        panel.activity(Phase.RETRYING, 4 * SECOND);
        panel.requestCancel();
        panel.progress("正在取消…");
        assertEquals(panel.progress, panel.status());
        assertEquals("正在结束请求", panel.stage());
        assertEquals("", panel.activityDetail(5 * SECOND));
        assertFalse(panel.emptyHint().contains("重连"));
    }

    @Test void bothViewsFitTheNoticeAndReplayOnlyOneCopyOfTheAnswer(@TempDir Path home)
            throws Exception {
        try (var room = new ResearchSession(home, home.resolve("profile"), false)) {
            var c = new StudioCanvas();
            c.g = c.frame.createGraphics();
            try {
                panel.progress("正在检索 1 张" + REQUEST);
                panel.activity(Phase.ACCEPTED, SECOND);
                panel.activity(Phase.RETRYING, 2 * SECOND);
                long now = 86_400 * SECOND;
                panel.paint(c, room, now);
                assertTrue(98 + c.width(panel.stage(), 19) + 20 <= 842 - c.width(panel.eventAge(now), 17));
                assertTrue(c.width(panel.emptyHint(), 18) <= 708);
                assertTrue(c.width(panel.activityDetail(now), 17) <= 770);
                for (String line : panel.status().split(" · ")) assertTrue(c.width(line, 17) <= 454);
                var status = c.frame.getRGB(70, 570, 774, 32, null, 0, 774);
                panel.press("draw_live");
                panel.paint(c, room, now);
                assertArrayEquals(status, c.frame.getRGB(70, 570, 774, 32, null, 0, 774));
                assertNotNull(c.find("draw_background"));
                assertNotNull(c.find("cancel"));
                panel.activity(Phase.GENERATING, 3 * SECOND);
                panel.append("这是公开片段\n".repeat(12) + "尚未换行的片段");
                panel.paint(c, room, now);
                panel.scroll(1);
                panel.paint(c, room, now);
                assertNotNull(c.find("draw_latest"));
                var rows = c.frame.getRGB(98, 261, 708, 286, null, 0, 708);
                panel.append("未排版的后缀\r");
                panel.activity(Phase.RETRYING, 4 * SECOND);
                panel.paint(c, room, now);
                assertFalse(Arrays.equals(rows, c.frame.getRGB(98, 261, 708, 286, null, 0, 708)));
                assertNotNull(c.find("draw_latest"));
                assertNull(c.find("draw_text"));
                var interrupted = c.frame.getRGB(98, 261, 708, 286, null, 0, 708);
                assertEquals(RETRY + REQUEST, panel.status());
                assertEquals("受理后已等待 23:59:59", panel.transcriptHeader(now));
                assertTrue(c.width(panel.emptyHint(), 18) <= 708);
                assertTrue(349 + 20 <= 821 - c.width(panel.transcriptHeader(now), 17));
                assertTrue(c.width(panel.activityDetail(now), 17) <= 770);
                panel.press("draw_animation");
                panel.paint(c, room, now);
                int[] pulse = c.frame.getRGB(71, 575, 22, 22, null, 0, 22);
                panel.paint(c, room, now + SECOND);
                assertFalse(Arrays.equals(pulse, c.frame.getRGB(71, 575, 22, 22, null, 0, 22)));
                room.options = new StudioRoomOptions(false, true, false, null, null, 0, true,
                        StudioRoomOptions.Season.OFF, false, true);
                panel.paint(c, room, now);
                int[] still = c.frame.getRGB(71, 575, 22, 22, null, 0, 22);
                panel.paint(c, room, now + SECOND);
                assertArrayEquals(still, c.frame.getRGB(71, 575, 22, 22, null, 0, 22));
                panel.press("draw_live");
                String answer = "这是公开片段\n以及完整的后文";
                panel.activity(Phase.GENERATING, now + 2 * SECOND);
                panel.append(answer);
                panel.paint(c, room, now + 2 * SECOND);
                assertArrayEquals(interrupted, c.frame.getRGB(98, 261, 708, 286, null, 0, 708));
                panel.press("draw_text");
                panel.paint(c, room, now + 2 * SECOND);
                int[] replay = c.frame.getRGB(98, 261, 708, 286, null, 0, 708);
                var clean = new StudioDrawWait(1, 0);
                clean.press("draw_live");
                clean.append(answer);
                clean.paint(c, room, now + 2 * SECOND);
                assertArrayEquals(c.frame.getRGB(98, 261, 708, 286, null, 0, 708), replay);
                // A same-tick restart retains the interruption in the timeline only.
                var output = new StudioDraw.Output();
                output.activity(Phase.RETRYING, now + 3 * SECOND);
                output.activity(Phase.GENERATING, now + 4 * SECOND);
                output.accept(answer);
                output.drainTo(panel);
                panel.paint(c, room, now + 4 * SECOND);
                assertNotNull(c.find("draw_text"));
                assertArrayEquals(interrupted, c.frame.getRGB(98, 261, 708, 286, null, 0, 708));
                panel.press("draw_text");
                panel.paint(c, room, now + 4 * SECOND);
                assertArrayEquals(replay, c.frame.getRGB(98, 261, 708, 286, null, 0, 708));
            } finally {
                c.g.dispose();
            }
        }
    }
}
