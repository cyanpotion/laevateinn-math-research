package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity.Phase;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

final class StudioDrawWaitTest {
    private static final long START = 7_000_000_000L;
    private StudioCanvas canvas;
    private ResearchSession room;
    private final StudioDrawWait wait = new StudioDrawWait(10, START);

    @BeforeEach void open(@TempDir Path home) throws Exception {
        room = new ResearchSession(home, home.resolve("player"), false);
        wait.progress("正在检索 10 张 · 请求 e05787c8-8142-4b12-84d2-72aa8bc07e80");
        canvas = new StudioCanvas();
        canvas.g = canvas.frame.createGraphics();
        canvas.g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
    }

    @AfterEach void close() {
        if (canvas != null) canvas.g.dispose();
        if (room != null) room.close();
    }

    private void paint(StudioDrawWait panel, long elapsed) {
        canvas.area("underlying", 0, 0, 1440, 900, false);
        panel.paint(canvas, room, START + elapsed);
        assertNull(canvas.find("underlying"));
        assertNotNull(canvas.find("cancel"));
        assertNotNull(canvas.find("draw_background"));
        assertNotNull(canvas.find(panel.observing() ? "draw_animation" : "draw_live"));
        assertNull(canvas.find(panel.observing() ? "draw_live" : "draw_animation"));
        var reserved = new ArrayList<Rectangle>();
        reserved.add(new Rectangle(452, 214, 367, 43)); // Pool draw controls.
        reserved.add(new Rectangle(87, 282, 748, 330)); // Card details.
        reserved.add(new Rectangle(704, 500, 140, 310)); // Variable-height focus form.
        reserved.add(new Rectangle(236, 659, 200, 50));
        reserved.add(new Rectangle(644, 659, 200, 50));
        for (var control : canvas.controls) {
            assertTrue(control.nativeOnly(), control.id());
            var area = new Rectangle(control.x(), control.y(), control.w(), control.h());
            assertTrue(reserved.stream().noneMatch(area::intersects), control.id());
            if (control.id().equals("draw_background") || control.id().equals("cancel")) {
                // A repeated click may reach the pool after the waiting panel closes.
                assertFalse(area.intersects(87, 642, 103, 44)); // Previous
                assertFalse(area.intersects(315, 642, 103, 44)); // Next
                assertFalse(area.intersects(526, 642, 144, 44)); // Trash
                assertFalse(area.intersects(682, 642, 153, 44)); // Start
            }
            reserved.add(area);
            assertEquals(control.id(), canvas.hit((int) area.getCenterX(), (int) area.getCenterY()));
        }
    }

    private int[] pixels(int x, int y, int width, int height) {
        return canvas.frame.getRGB(x, y, width, height, null, 0, width);
    }

    private int[] body(StudioDrawWait panel) {
        paint(panel, 0);
        return pixels(98, 261, 708, 286);
    }

    private int[] expected(String text) {
        var panel = new StudioDrawWait(10, START);
        panel.press("draw_live");
        panel.append(text);
        return body(panel);
    }

    private int[] line(int index) {
        return pixels(107, 267 + index * 28, 704, 27);
    }

    @Test void publicSummaryKeepsParagraphsAndItsOwnColorWithoutBecomingAnswerText() {
        var output = new StudioDraw.Output();
        wait.press("draw_live");
        output.activity(Phase.ACCEPTED, START);
        output.drawSummary("正在核对题目的适用范围。\r\n\r\n    正在核对边界条件。");
        assertEquals("", output.drainTo(wait));
        body(wait);
        assertNull(canvas.find("draw_text"));
        assertTrue(wait.status().contains("收到公开进展"));
        assertEquals("已收到模型摘要", wait.stage());
        int[] blank = pixels(191, 267 + 2 * 28, 615, 27);
        assertTrue(Arrays.stream(blank).allMatch(p -> p == blank[0]));
        var indented = pixels(191, 267 + 3 * 28, 615, 27);
        assertFalse(Arrays.equals(blank, indented));

        output.activity(Phase.SEARCHING, START + 1);
        output.searchQuery("paths");
        output.drawCommentary("找到相关的路径计数结果。");
        assertEquals("", output.drainTo(wait));
        wait.detail("进展  ·  等待回复。");
        output.accept("本次公开正文。");
        assertEquals("本次公开正文。", output.drainTo(wait));
        var timeline = body(wait);
        var colors = new java.util.HashSet<Integer>();
        for (int row : new int[]{0, 1, 4, 5, 6, 7, 8}) colors.add(canvas.frame.getRGB(114, 271 + row * 28));
        assertEquals(7, colors.size());
        var reference = new StudioDrawWait(1, START);
        reference.press("draw_live");
        reference.detail("模型摘要  ·      正在核对边界条件。");
        body(reference);
        assertArrayEquals(indented, pixels(191, 267, 615, 27));

        wait.press("draw_text");
        assertArrayEquals(expected("本次公开正文。"), body(wait));
        wait.press("draw_events");
        assertArrayEquals(timeline, body(wait));
        assertEquals("本次公开正文。", output.finishTranscript());
    }

    @Test void modelProgressKeepsEveryPublicParagraphTogetherWhenToolCallsFillTheWindow() {
        var output = new StudioDraw.Output();
        wait.press("draw_live");
        output.activity(Phase.ACCEPTED, START);
        output.activity(Phase.SEARCHED, START + 1);
        output.searchQuery("tree **height**");
        output.drainTo(wait);
        body(wait);
        assertNull(canvas.find("draw_progress"));
        output.drawSummary("**Reading sources**");
        output.drawCommentary("先看第一篇。\r\n\r\n    **第二段**中比较 x**2。");
        output.drawSummary("**Checking local 2-height**");
        output.drawCommentary("__最后__核对范围。");
        for (int i = 0; i < 20; i++) output.openedPage("https://example.invalid/item/" + i);
        output.activity(Phase.SEARCHING, START + 2);
        assertEquals("", output.drainTo(wait));
        var timeline = body(wait);
        assertEquals("模型摘要 2 条  ·  模型说明 2 条", wait.transcriptHeader(START + 3));
        assertEquals("网页检索工具正在工作", wait.stage());
        assertEquals("检索开始于 0 秒前  ·  已收到模型摘要和说明", wait.activityDetail(START + 3));
        assertNull(canvas.find("draw_text"));
        assertNotNull(canvas.find("draw_progress"));

        var reference = new StudioDrawWait(1, START);
        reference.press("draw_live");
        reference.detail("模型摘要  ·  Reading sources");
        reference.detail("模型说明  ·  先看第一篇。\n\n    第二段中比较 x**2。");
        reference.detail("模型摘要  ·  Checking local 2-height");
        reference.detail("模型说明  ·  最后核对范围。");
        var prose = body(reference);
        wait.press("draw_progress");
        assertArrayEquals(prose, body(wait));
        assertNotNull(canvas.find("draw_events"));
        assertNull(canvas.find("draw_text"));
        wait.press("draw_events");
        assertArrayEquals(timeline, body(wait));
        wait.press("draw_progress");
        output.activity(Phase.GENERATING, START + 4);
        output.drainTo(wait);
        assertEquals("已收到模型摘要和说明", wait.stage());
        output.accept("正文 **字面量**");
        output.drainTo(wait);
        assertArrayEquals(prose, body(wait));
        assertNotNull(canvas.find("draw_text"));
        wait.press("draw_text");
        assertArrayEquals(expected("正文 **字面量**"), body(wait));
        assertNotNull(canvas.find("draw_progress"));
        assertEquals("正文 **字面量**", output.finishTranscript());
    }

    @Test void progressScrollSurvivesToolUpdatesAndRetryOnlyCountsFreshNotes() {
        wait.press("draw_live");
        wait.detail("模型说明  ·  " + lines(0, 1_000));
        wait.detail("检索词  ·  首条查询");
        wait.press("draw_progress");
        body(wait);
        wait.scroll(2);
        var anchor = body(wait);
        assertNotNull(canvas.find("draw_latest"));
        wait.detail("模型摘要  ·  " + lines(1_000, 1_100));
        wait.append(lines(1_100, 1_120));
        wait.press("draw_text");
        assertArrayEquals(expected(lines(1_110, 1_120)), body(wait));
        wait.press("draw_progress");
        assertArrayEquals(anchor, body(wait));
        wait.retry(false, START + 1);
        assertArrayEquals(anchor, body(wait));
        assertNull(canvas.find("draw_progress"));
        assertNull(canvas.find("draw_text"));
        wait.activity(Phase.ACCEPTED, START + 2);
        wait.detail("模型说明  ·  新一轮的进度。");
        assertEquals("模型说明 1 条", wait.transcriptHeader(START + 2));
        assertArrayEquals(anchor, body(wait));
        var reference = new StudioDrawWait(1, START);
        reference.press("draw_live");
        reference.detail("模型说明  ·  新一轮的进度。");
        wait.press("draw_progress");
        assertArrayEquals(body(reference), body(wait));
        assertTrue(wait.requestCancel());
        wait.detail("模型说明  ·  迟到的更新。");
        wait.paint(canvas, room, START + 3);
        assertNull(canvas.find("draw_progress"));
        assertNull(canvas.find("draw_events"));
    }

    @Test void oneTimelineInterleavesDistinctPublicEntriesAndUnabridgedParagraphs() {
        wait.press("draw_live");
        wait.activity(Phase.ACCEPTED, START);
        wait.detail("检索词  ·  Paths");
        wait.detail("已打开  ·  https://example.invalid/paths");
        wait.detail("模型说明  ·  先查边界。");
        wait.append("首段");
        wait.append("到此。");
        wait.detail("来源  ·  https://example.invalid/trees");
        wait.append("另一段。");
        wait.activity(Phase.COMPLETED, START + 3_000_000_000L);
        var complete = body(wait);
        var first = line(4);
        var second = line(6);
        var colors = new java.util.HashSet<Integer>();
        for (int row = 0; row < 5; row++) colors.add(canvas.frame.getRGB(114, 271 + row * 28));
        assertEquals(5, colors.size());
        assertArrayEquals(pixels(108, 267 + 4 * 28, 73, 24), pixels(108, 267 + 6 * 28, 73, 24));
        assertFalse(Arrays.equals(pixels(108, 267 + 5 * 28, 73, 24), pixels(108, 267 + 6 * 28, 73, 24)));

        wait.press("draw_text");
        body(wait);
        assertArrayEquals(first, line(0));
        assertArrayEquals(second, line(1));
        expected("首段到此。");
        assertArrayEquals(first, line(0));
        expected("另一段。");
        assertArrayEquals(second, line(0));
        wait.press("draw_events");
        assertArrayEquals(complete, body(wait));
    }

    @Test void backgroundDrawShowsTheRequestIdOnItsOwnLineWithoutMovingTheViewButton() {
        room.screen = ResearchSession.Screen.POOL;
        room.drawWait = wait;
        room.drawBackground = true;
        StudioPool.paint(canvas, room);
        var status = pixels(223, 209, 454, 25);
        var request = pixels(223, 234, 454, 25);
        var view = canvas.find("draw_view");
        assertNotNull(view);
        canvas.controls.clear();
        wait.progress("正在检索 10 张 · 请求 b1257027-1926-4332-bef4-bfb268fa0284");
        StudioPool.paint(canvas, room);
        assertArrayEquals(status, pixels(223, 209, 454, 25));
        assertFalse(Arrays.equals(request, pixels(223, 234, 454, 25)));
        assertEquals(view, canvas.find("draw_view"));
    }

    @Test void directRetryMarksTheOldPreviewAndKeepsTheOriginalClocksThroughBothConnectionEvents() {
        long second = 1_000_000_000L;
        var output = new StudioDraw.Output();
        var id = UUID.randomUUID();
        output.bind(id, false);
        wait.progress("正在检索 10 张 · 请求 " + id);
        wait.press("draw_live");
        output.activity(Phase.ACCEPTED, START);
        output.activity(Phase.SEARCHED, START + second);
        output.activity(Phase.GENERATING, START + 2 * second);
        output.accept(lines(0, 20));
        output.drainTo(wait);
        body(wait);
        wait.scroll(1);
        var old = body(wait);
        assertNotNull(canvas.find("draw_latest"));
        output.accept("尚未显示的文字".repeat(100_000));
        output.drainTo(wait);
        body(wait);
        output.activity(Phase.STALLED, START + 3 * second);
        assertTrue(output.stalled());
        output.activity(Phase.RETRYING, START + 4 * second);
        assertFalse(output.stalled());
        output.drainTo(wait);
        assertTrue(wait.stage().contains("直连") && wait.stage().contains("重连"));
        assertTrue(wait.status().endsWith(" · 请求 " + id));
        assertTrue(wait.emptyHint().contains("中断片段"));
        assertFalse(Arrays.equals(old, body(wait)));
        assertNotNull(canvas.find("draw_latest"));
        var marked = body(wait);
        for (var phase : new Phase[]{Phase.CONNECTING, Phase.CONNECTED}) {
            output.activity(phase, START + 5 * second);
            output.drainTo(wait);
            assertFalse(wait.status().contains("Codex"));
            assertTrue(wait.status().endsWith(" · 请求 " + id));
            assertEquals("受理后已等待 01:10", wait.transcriptHeader(START + 70 * second));
            assertEquals("最近一次服务事件 · 68 秒前", wait.eventAge(START + 70 * second));
            assertFalse(wait.emptyHint().contains("开始计时"));
        }
        output.activity(Phase.ACCEPTED, START + 71 * second);
        output.drainTo(wait);
        assertEquals("受理后已等待 01:12", wait.transcriptHeader(START + 72 * second));
        output.activity(Phase.GENERATING, START + 73 * second);
        output.accept("本轮重新收到的正文");
        output.drainTo(wait);
        assertArrayEquals(marked, body(wait));
        wait.press("draw_text");
        assertArrayEquals(expected("本轮重新收到的正文"), body(wait));
        wait.press("draw_events");
        assertArrayEquals(marked, body(wait));
        wait.press("draw_latest");
        assertFalse(Arrays.equals(marked, body(wait)));
        assertEquals("本轮重新收到的正文", output.finishTranscript());
    }

    @Test void reconnectWithinOneFrameKeepsTheEarliestAdmissionAndMarksTheFirstFragment() {
        var output = new StudioDraw.Output();
        output.bind(UUID.randomUUID(), false);
        output.activity(Phase.ACCEPTED, START);
        output.accept("重连前的预览");
        output.activity(Phase.RETRYING, START + 1_000_000_000L);
        output.activity(Phase.CONNECTING, START + 2_000_000_000L);
        output.activity(Phase.CONNECTED, START + 3_000_000_000L);
        output.drainTo(wait);
        wait.press("draw_live");
        body(wait);
        assertNull(canvas.find("draw_text"));
        var interruption = line(1);
        var reference = new StudioDrawWait(10, START);
        reference.press("draw_live");
        reference.append("重连前的预览");
        reference.retry(true, START + 1_000_000_000L);
        body(reference);
        assertArrayEquals(line(0), interruption);
        assertEquals("受理后已等待 00:04", wait.transcriptHeader(START + 4_000_000_000L));
        assertEquals("最近一次服务事件 · 4 秒前", wait.eventAge(START + 4_000_000_000L));
        assertEquals("", output.finishTranscript());
    }

    @Test void waitingAnimationIsIndependentOfTheTargetAndUnreviewedText() {
        var single = new StudioDrawWait(1, START);
        single.append("候选题 A、B、C");
        for (long elapsed : new long[]{0, 3_000_000_000L}) {
            paint(wait, elapsed);
            var header = pixels(381, 112, 463, 44);
            var animation = pixels(74, 211, 770, 349);
            paint(single, elapsed);
            assertFalse(Arrays.equals(header, pixels(381, 112, 463, 44)));
            assertArrayEquals(animation, pixels(74, 211, 770, 349));
        }
    }

    @Test void defaultsToAnimationWithActualProgressAndAnIndependentClock() {
        assertFalse(wait.observing());
        paint(wait, 0);
        var animation = pixels(74, 211, 770, 349);
        var progress = pixels(74, 161, 770, 40);
        var clock = pixels(510, 112, 334, 44);
        wait.append("模型公开文字");
        paint(wait, 0);
        assertArrayEquals(animation, pixels(74, 211, 770, 349));
        assertFalse(canvas.controls.toString().contains("模型公开文字"));
        room.progress = "聊天正在发送";
        paint(wait, 0);
        assertArrayEquals(progress, pixels(74, 161, 770, 40));
        wait.progress("正在审核候选题目");
        paint(wait, 999_999_999L);
        assertFalse(Arrays.equals(progress, pixels(74, 161, 770, 40)));
        assertArrayEquals(clock, pixels(510, 112, 334, 44));
        paint(wait, 3_601_000_000_000L);
        assertFalse(Arrays.equals(clock, pixels(510, 112, 334, 44)));
        assertFalse(Arrays.equals(animation, pixels(74, 211, 770, 349)));
        room.options = new StudioRoomOptions(false, true, false, null, null, 0, true,
                StudioRoomOptions.Season.OFF, false, true);
        paint(wait, 3_601_000_000_000L);
        assertArrayEquals(animation, pixels(74, 211, 770, 349));
        wait.press("draw_live");
        assertArrayEquals(expected("模型公开文字"), body(wait));
    }

    @Test void onlyStreamEventsRefreshTheAgeAndHeartbeatsPreserveTheStageAcrossViews() {
        wait.activity(Phase.CONNECTING, START);
        wait.activity(Phase.CONNECTED, START + 1);
        assertEquals("尚未收到服务事件", wait.eventAge(START + 15_000_000_000L));
        wait.activity(Phase.ACCEPTED, START + 2);
        assertTrue(wait.eventAge(START + 1_000_000_001L).endsWith(" 0 秒前"));
        wait.activity(Phase.SEARCHING, START + 3_000_000_000L);
        paint(wait, 10_000_000_000L);
        var search = pixels(74, 570, 770, 32);
        assertTrue(wait.eventAge(START + 10_000_000_000L).endsWith(" 7 秒前"));
        wait.press("draw_live");
        paint(wait, 10_000_000_000L);
        assertArrayEquals(search, pixels(74, 570, 770, 32));
        var empty = pixels(98, 261, 708, 286);
        wait.activity(Phase.HEARTBEAT, START + 10_000_000_000L);
        wait.activity(Phase.HEARTBEAT, START + 12_000_000_000L);
        paint(wait, 19_000_000_000L);
        assertArrayEquals(search, pixels(74, 570, 770, 32));
        assertArrayEquals(empty, pixels(98, 261, 708, 286));
        paint(wait, 200_000_000_000L);
        assertArrayEquals(empty, pixels(98, 261, 708, 286));
        wait.activity(Phase.STALLED, START + 200_000_000_000L);
        paint(wait, 200_000_000_000L);
        assertTrue(wait.eventAge(START + 200_000_000_000L).endsWith(" 188 秒前"));
        assertFalse(Arrays.equals(empty, pixels(98, 261, 708, 286)));
        wait.progress("正在关闭连接");
        assertEquals("等待服务进展超时", wait.stage());
        assertTrue(wait.eventAge(START + 201_000_000_000L).endsWith(" 189 秒前"));
    }

    @Test void phaseChangesLeaveTheAnswerOnlyViewAloneAndCancellingDisablesBothExitButtons() {
        wait.press("draw_live");
        wait.append(lines(0, 20));
        wait.press("draw_text");
        var text = body(wait);
        var stage = pixels(74, 570, 360, 32);
        for (var phase : new Phase[]{Phase.CONNECTING, Phase.CONNECTED, Phase.HEARTBEAT, Phase.ACCEPTED,
                Phase.SEARCHING, Phase.SEARCHED, Phase.GENERATING, Phase.COMPLETED}) {
            wait.activity(phase, START);
            assertArrayEquals(text, body(wait));
            var displayed = pixels(74, 570, 360, 32);
            assertFalse(Arrays.equals(stage, displayed), phase.name());
            stage = displayed;
        }
        assertTrue(wait.requestCancel());
        assertFalse(wait.requestCancel());
        wait.progress("正在取消…");
        assertTrue(wait.eventAge(START + 5_000_000_000L).endsWith(" 5 秒前"));
        wait.paint(canvas, room, START);
        assertNull(canvas.find("draw_background"));
        assertNull(canvas.find("cancel"));
        assertNotNull(canvas.find("draw_animation"));
    }

    @Test void leadingWhitespaceAndSplitCharactersMatchUnsplitOutput() {
        wait.press("draw_live");
        var empty = body(wait);
        wait.activity(Phase.ACCEPTED, START);
        wait.append(" \n");
        paint(wait, 101_000_000_000L);
        assertEquals("受理后已等待 01:41", wait.transcriptHeader(START + 101_000_000_000L));
        wait.append("第一行\r");
        body(wait);
        wait.append("\n第二行\t\uD835");
        body(wait);
        String longWord = "abc数".repeat(57);
        wait.append("\uDC9C " + longWord);
        wait.press("draw_text");
        var stream = body(wait);
        assertFalse(Arrays.equals(empty, stream));
        assertArrayEquals(expected(" \n第一行\n第二行    𝒜 " + longWord), stream);
    }

    @Test void aLocalHeadingAndBlankFirstDeltaRetainEveryIndentWhenTheFirstWordArrives() {
        var output = new StudioDraw.Output();
        wait.progress("合成进度");
        output.next(wait.progress);
        output.activity(Phase.ACCEPTED, START);
        output.activity(Phase.GENERATING, START + 1);
        output.accept("  \n\t  ");
        var header = "\n── 合成进度 ──\n  \n\t  ";
        assertEquals(header, output.drainTo(wait));
        wait.press("draw_live");
        body(wait);
        assertNull(canvas.find("draw_text"));
        assertFalse(wait.stage().contains("已收到公开正文"));
        output.activity(Phase.GENERATING, START + 2);
        output.accept("正文第一行");
        assertEquals("正文第一行", output.drainTo(wait));
        wait.press("draw_text");
        assertArrayEquals(expected("  \n\t  正文第一行"), body(wait));
        assertEquals(header + "正文第一行", output.finishTranscript());
    }

    @Test void onlyTheLocalHeadingIsHiddenWhenTheModelWritesAnIdenticalLine() {
        var output = new StudioDraw.Output();
        wait.progress("正在检索");
        output.next(wait.progress);
        String model = "\n── 正在检索 ──\n";
        output.accept(model);
        output.accept("模型原文");
        output.drainTo(wait);
        wait.press("draw_live");
        assertArrayEquals(expected(model + "模型原文"), body(wait));
        assertEquals(model + model + "模型原文", output.finishTranscript());
    }

    private static String lines(int first, int limit) {
        var text = new StringBuilder();
        for (int i = first; i < limit; i++) text.append("公开文本第 ").append(i).append(" 行\n");
        return text.toString();
    }

    @Test void publicEntriesAppearBeforeTextWithoutCountingAsTextOrChangingTheTransportClock() {
        wait.press("draw_live");
        var pending = body(wait);
        wait.activity(Phase.ACCEPTED, START);
        wait.activity(Phase.SEARCHING, START + 2_000_000_000L);
        var searching = body(wait);
        assertFalse(Arrays.equals(pending, searching));
        long revision = wait.detailRevision();
        wait.detail("检索词    路径图的独立集");
        var query = body(wait);
        assertFalse(Arrays.equals(searching, query));
        wait.detail("来源    https://example.invalid/paths");
        var source = body(wait);
        assertFalse(Arrays.equals(query, source));
        wait.detail("   ");
        assertEquals(revision + 2, wait.detailRevision());
        assertArrayEquals(source, body(wait));
        assertEquals("受理后已等待 00:07", wait.transcriptHeader(START + 7_000_000_000L));
        assertEquals("最近一次服务事件 · 5 秒前", wait.eventAge(START + 7_000_000_000L));
        assertNull(canvas.find("draw_text"));
        var records = pixels(88, 267, 725, 4 * 28);

        wait.activity(Phase.GENERATING, START + 8_000_000_000L);
        wait.append("第一行公开正文");
        assertFalse(Arrays.equals(source, body(wait)));
        assertNotNull(canvas.find("draw_text"));
        assertArrayEquals(records, pixels(88, 267, 725, 4 * 28));
        wait.append("，第二个片段");
        body(wait);
        assertArrayEquals(records, pixels(88, 267, 725, 4 * 28));
        wait.press("draw_text");
        assertArrayEquals(expected("第一行公开正文，第二个片段"), body(wait));
        assertNotNull(canvas.find("draw_events"));
        assertFalse(canvas.controls.toString().contains("example.invalid"));
    }

    @Test void readingPublicSearchHistoryAndReadingTheAnswerKeepSeparateScrollPositions() {
        for (int i = 0; i < 150; i++) wait.detail("检索词    图论中的公开问题 " + i);
        wait.press("draw_live");
        body(wait);
        wait.scroll(2);
        body(wait);
        var history = pixels(98, 319, 708, 228);
        assertNotNull(canvas.find("draw_latest"));
        wait.detail("公开说明    已补充一条网页来源");
        wait.append(lines(0, 100));
        body(wait);
        assertArrayEquals(history, pixels(98, 319, 708, 228));
        assertNotNull(canvas.find("draw_latest"));
        wait.press("draw_text");
        body(wait);
        assertNull(canvas.find("draw_latest"));
        wait.scroll(1);
        var answer = body(wait);
        wait.press("draw_events");
        wait.press("draw_animation");
        wait.press("draw_live");
        body(wait);
        assertArrayEquals(history, pixels(98, 319, 708, 228));
        wait.press("draw_latest");
        body(wait);
        assertFalse(Arrays.equals(history, pixels(98, 319, 708, 228)));
        assertNull(canvas.find("draw_latest"));
        wait.press("draw_text");
        assertArrayEquals(answer, body(wait));
        assertNotNull(canvas.find("draw_latest"));
    }

    @Test void interruptedAnswerKeepsTheVisibleParagraphWhenReturningToTheFullTimeline() {
        wait.press("draw_live");
        wait.detail("模型说明  ·  先列出情形。");
        wait.append(lines(0, 20));
        wait.detail("检索词  ·  图论");
        wait.append(lines(20, 60));
        wait.press("draw_text");
        body(wait);
        wait.scroll(3);
        body(wait);
        var original = pixels(191, 267, 616, 280);
        wait.retry(true, START + 10);
        wait.append(lines(60, 100));
        body(wait);
        assertNotNull(canvas.find("draw_latest"));
        assertNotNull(canvas.find("draw_text"));
        var interrupted = pixels(191, 267, 616, 280);
        assertFalse(Arrays.equals(original, interrupted));
        var reference = new StudioDrawWait(10, START);
        reference.press("draw_live");
        reference.append(lines(41, 51));
        reference.retry(true, START + 10);
        body(reference);
        reference.scroll(Double.MAX_VALUE);
        body(reference);
        assertArrayEquals(interrupted, pixels(191, 267, 616, 280));
        wait.press("draw_latest");
        assertArrayEquals(expected(lines(90, 100)), body(wait));
    }

    @Test void samePhasePublicSearchUpdatesRepaintImmediatelyWithoutExposingThemToAutomation() throws Exception {
        var output = new StudioDraw.Output();
        room.execute("press", JSON.createObjectNode().put("id", "pool"));
        room.startDraw(1, output, progress -> {
            new CountDownLatch(1).await();
            throw new AssertionError();
        });
        var live = room.state().path("controls").valueStream()
                .filter(c -> "draw_live".equals(c.path("id").asText())).findFirst().orElseThrow();
        assertTrue(room.input("ui_click", JSON.createObjectNode()
                .put("x", live.path("x").asInt()).put("y", live.path("y").asInt())).path("ok").asBoolean());
        byte[] mask = room.screenshot();
        long now = System.nanoTime();
        output.activity(Phase.SEARCHING, now);
        room.tickDraw(now, output);
        var rows = room.render().getRGB(98, 319, 708, 228, null, 0, 708);
        output.searchQuery("图论合成检索");
        output.openedPage("https://example.invalid/paths");
        output.drawCommentary("公开的检索说明");
        output.drawSummary("**核对合成图**");
        long revision = room.revision();
        room.tickDraw(now, output);
        assertEquals(revision + 1, room.revision());
        assertFalse(Arrays.equals(rows, room.render().getRGB(98, 319, 708, 228, null, 0, 708)));
        room.tickDraw(now, output);
        assertEquals(revision + 1, room.revision());
        assertArrayEquals(mask, room.screenshot());
        String state = room.state().toString();
        assertFalse(state.contains("图论合成检索") || state.contains("example.invalid")
                || state.contains("公开的检索说明") || state.contains("核对合成图"));
        var progress = room.state().path("controls").valueStream()
                .filter(c -> "draw_progress".equals(c.path("id").asText())).findFirst().orElseThrow();
        assertTrue(progress.path("nativeOnly").asBoolean());
        var at = JSON.createObjectNode().put("x", progress.path("x").asInt()).put("y", progress.path("y").asInt());
        assertThrows(IllegalArgumentException.class, () -> room.execute("ui_click", at));
        assertTrue(room.input("ui_click", at).path("ok").asBoolean());
        assertArrayEquals(mask, room.screenshot());
        assertFalse(room.state().toString().contains("核对合成图"));
        assertEquals("", output.drain(), "Public activity cannot stand in for a completed answer");
    }

    @Test void retryRetainsInterruptedEntriesAndCancellationSuppressesLatePublicEntries() {
        wait.press("draw_live");
        wait.activity(Phase.ACCEPTED, START);
        wait.detail("公开说明    仅属于第一次接收");
        wait.activity(Phase.HEARTBEAT, START + 1);
        assertFalse(wait.activityDetail(START + 2).contains("尚无检索进度"));
        wait.append("失败尝试的文字");
        body(wait);
        var history = pixels(88, 267, 725, 2 * 28);
        wait.press("draw_text");
        wait.retry(true, START + 3);
        var restarted = new StudioDrawWait(10, START);
        restarted.press("draw_live");
        restarted.retry(true, START + 3);
        assertFalse(Arrays.equals(body(restarted), body(wait)));
        assertArrayEquals(history, pixels(88, 267, 725, 2 * 28));
        assertNull(canvas.find("draw_text"));
        assertNull(canvas.find("draw_events"));
        wait.detail("检索词    新的尝试");
        wait.append("本次完整回复");
        var complete = body(wait);
        wait.press("draw_text");
        assertArrayEquals(expected("本次完整回复"), body(wait));
        wait.press("draw_events");
        assertArrayEquals(complete, body(wait));
        assertTrue(wait.requestCancel());
        wait.paint(canvas, room, START + 4);
        var cancelled = pixels(98, 261, 708, 286);
        long revision = wait.detailRevision();
        wait.detail("来源    取消后到达的公开页面");
        wait.append("取消后迟到的正文");
        wait.retry(true, START + 5);
        wait.activity(Phase.SEARCHED, START + 5);
        wait.paint(canvas, room, START + 6);
        assertEquals(revision, wait.detailRevision());
        assertArrayEquals(cancelled, pixels(98, 261, 708, 286));
        assertNull(canvas.find("draw_text"));
        assertNull(canvas.find("draw_events"));
    }

    @Test void wheelImmediatelyAfterOpeningTheTimelineAnchorsBeforeTheNextDelta() {
        wait.append(lines(0, 32));
        paint(wait, 0);
        wait.press("draw_live");
        wait.scroll(1);
        wait.append(lines(32, 36));
        assertArrayEquals(expected(lines(19, 29)), body(wait));
        assertNotNull(canvas.find("draw_latest"));
        wait.press("draw_latest");
        wait.append(lines(36, 40));
        assertArrayEquals(expected(lines(30, 40)), body(wait));
        assertNull(canvas.find("draw_latest"));
    }

    @Test void firstWheelInAnswerViewUsesTheCurrentFrameAndKeepsTheTimelineAnchor() {
        wait.press("draw_live");
        wait.append(lines(0, 32));
        body(wait);
        wait.scroll(1);
        var history = body(wait);
        wait.press("draw_text");
        wait.scroll(2);
        wait.append(lines(32, 36));
        assertArrayEquals(expected(lines(16, 26)), body(wait));
        assertNotNull(canvas.find("draw_latest"));
        wait.press("draw_events");
        assertArrayEquals(history, body(wait));
        wait.press("draw_text");
        wait.press("draw_latest");
        wait.append(lines(36, 40));
        assertArrayEquals(expected(lines(30, 40)), body(wait));
        assertNull(canvas.find("draw_latest"));
    }

    @Test void followsUntilScrolledAndKeepsTheSameRowsAcrossViewsAndBlocks() {
        wait.append(lines(0, 1024));
        wait.press("draw_live");
        assertArrayEquals(expected(lines(1014, 1024)), body(wait));
        assertNull(canvas.find("draw_latest"));
        wait.scroll(2);
        var reading = body(wait);
        assertNotNull(canvas.find("draw_latest"));
        assertArrayEquals(expected(lines(1008, 1018)), reading);
        wait.press("draw_animation");
        wait.scroll(-100);
        wait.append(lines(1024, 1030));
        wait.press("draw_live");
        assertArrayEquals(reading, body(wait));
        wait.press("draw_latest");
        assertArrayEquals(expected(lines(1020, 1030)), body(wait));
        assertNull(canvas.find("draw_latest"));
        wait.scroll(Double.MAX_VALUE);
        assertArrayEquals(expected(lines(0, 10)), body(wait));
        wait.scroll(-Double.MAX_VALUE);
        wait.append(lines(1030, 1031));
        assertArrayEquals(expected(lines(1021, 1031)), body(wait));
        assertNull(canvas.find("draw_latest"));
    }

    @Test void aVeryLargeHiddenBurstCanBeReadFromEitherEndWithoutLosingTheAnchor() {
        wait.append(lines(100, 110) + "旧片段\n".repeat(100_000) + lines(0, 20));
        wait.press("draw_live");
        assertArrayEquals(expected(lines(10, 20)), body(wait));
        wait.scroll(1);
        assertArrayEquals(expected(lines(7, 17)), body(wait));
        wait.scroll(Double.MAX_VALUE);
        assertArrayEquals(expected(lines(100, 110)), body(wait));
        assertEquals("模型公开输出", wait.transcriptHeader(START));
        wait.append("\u0301".repeat(100_000) + "\n" + lines(20, 40));
        assertArrayEquals(expected(lines(100, 110)), body(wait));
        wait.press("draw_latest");
        assertArrayEquals(expected(lines(30, 40)), body(wait));
    }

    @Test void aLongStreamIsScrollableByOneRowAcrossEveryBlockBoundary() {
        wait.append(lines(0, 8000));
        wait.press("draw_live");
        body(wait);
        wait.scroll(Double.MAX_VALUE);
        for (int start : new int[]{0, 10, 1234, 4700, 7989, 7990}) {
            wait.scroll(Double.MAX_VALUE);
            wait.scroll(-start / 3.0);
            assertArrayEquals(expected(lines(start, start + 10)), body(wait));
        }
        assertNull(canvas.find("draw_latest"));
    }

    @Test void absoluteDragFindsBlockAndLineStartsAndResumesFollowingAtTheBottom() {
        String old = "甲\n".repeat(1024 * 120);
        wait.press("draw_live");
        wait.append(old + lines(0, 100));
        body(wait);
        wait.seek(old.length());
        assertArrayEquals(expected(lines(0, 10)), body(wait));
        wait.seek(old.length() + lines(0, 43).length() + 1.75);
        var middle = body(wait);
        assertArrayEquals(expected(lines(43, 53)), middle);
        wait.seek(Double.NaN);
        wait.seek(Double.POSITIVE_INFINITY);
        wait.append(lines(100, 110));
        assertArrayEquals(middle, body(wait));
        assertNotNull(canvas.find("draw_latest"));
        wait.seek(-1);
        assertArrayEquals(expected("甲\n".repeat(10)), body(wait));
        wait.seek(old.length() + lines(0, 100).length());
        wait.append(lines(110, 115));
        assertArrayEquals(expected(lines(105, 115)), body(wait));
        assertNull(canvas.find("draw_latest"));
    }

    @Test void draggingUsesOffsetsFromTheSelectedViewAndKeepsOtherViewAnchors() {
        wait.press("draw_live");
        wait.detail("检索词  ·  旧记录");
        wait.detail("模型摘要  ·  " + lines(0, 50));
        wait.append(lines(100, 150));
        body(wait);
        wait.seek(0);
        var all = body(wait);
        wait.press("draw_progress");
        wait.seek(lines(0, 23).length());
        var model = body(wait);
        var reference = new StudioDrawWait(1, START);
        reference.press("draw_live");
        reference.detail("模型摘要  ·  " + lines(23, 33));
        assertArrayEquals(body(reference), model);
        wait.press("draw_text");
        wait.seek(lines(100, 110).length());
        assertArrayEquals(expected(lines(110, 120)), body(wait));
        wait.press("draw_events");
        assertArrayEquals(all, body(wait));
        wait.press("draw_progress");
        assertArrayEquals(model, body(wait));
        wait.press("draw_text");
        wait.seek(Double.MAX_VALUE);
        wait.append(lines(150, 155));
        assertArrayEquals(expected(lines(145, 155)), body(wait));
        assertNull(canvas.find("draw_latest"));
    }

    @Test void draggingToThePaintedEndFollowsNewArrivalsAndChangingFiltersReleasesTheThumb() {
        wait.press("draw_live");
        wait.detail("检索词  ·  旧记录");
        wait.append(lines(0, 40));
        body(wait);
        var bar = canvas.scrollBar;
        assertTrue(bar.press(822, 275));
        body(wait);
        assertNotNull(canvas.find("draw_latest"));
        wait.append(lines(40, 50)); // No repaint between the new text and the drag.
        bar.drag(600);
        wait.append(lines(50, 56));
        var newest = body(wait);
        assertNull(canvas.find("draw_latest"));
        bar.endFrame(false);
        assertTrue(bar.dragging());
        wait.press("draw_text");
        bar.beginFrame();
        assertArrayEquals(newest, body(wait));
        bar.endFrame(false);
        assertFalse(bar.dragging());
        assertArrayEquals(expected(lines(46, 56)), newest);
    }

    @Test void cancellationReleasesTheLiveBlocksAndIgnoresLateText() {
        wait.press("draw_live");
        wait.append(lines(0, 10_000));
        body(wait);
        wait.scroll(Double.MAX_VALUE);
        body(wait);
        assertNotNull(canvas.find("draw_latest"));
        assertTrue(wait.requestCancel());
        wait.append("取消后迟到的公开文字");
        wait.paint(canvas, room, START);
        assertNull(canvas.find("draw_latest"));
        var cancelled = pixels(98, 261, 708, 286);
        var empty = new StudioDrawWait(10, START);
        empty.press("draw_live");
        empty.requestCancel();
        empty.paint(canvas, room, START);
        assertArrayEquals(pixels(98, 261, 708, 286), cancelled);
    }
}
