package com.xenoamess.cyan_potion.laevateinn;

import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.awt.Rectangle;
import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

final class StudioChatActivityTest {
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-31T16:01:02Z"), ZoneOffset.ofHours(8));
    private final StudioChatActivity view = new StudioChatActivity();
    private final StudioChatActivity.Log log = new StudioChatActivity.Log(CLOCK);
    private final StudioCanvas canvas = new StudioCanvas();

    StudioChatActivityTest() throws IOException { }

    @Test void summaryIncludesTheLatestPageButNoEarlierActionAndRowsShowLocalSeconds() {
        assertTrue(log.summary().isEmpty());
        log.add("检索", "查找论文");
        log.add("已读取", "附件 2 · 第 187 页 / 共 187 页");
        assertEquals("已读取 · 附件 2 · 第 187 页 / 共 187 页", log.summary());
        assertFalse(log.toString().contains("附件"));
        view.show(log);
        paint(false);
        var times = pixels(61, 147, 100, 125);
        // A short tool call and its detail share one row, including its timestamp.
        canvas.g = canvas.frame.createGraphics();
        try {
            for (int y : new int[]{174, 202}) {
                canvas.text("00:01:02", 154 - canvas.width("00:01:02", 17), y, 17, new Color(0x94602a));
            }
        } finally {
            canvas.g.dispose();
        }
        assertArrayEquals(times, pixels(61, 147, 100, 125));
        log.add("已完成", "");
        assertEquals("已完成", log.summary());
    }

    @Test void scrollingUpPinsTheViewUntilLatestEndOrScrollingBackToTheBottom() {
        for (int page = 1; page <= 50; page++) log.add("已读取", "第 " + page + " 页");
        view.show(log);
        paint(false);
        var live = body();
        log.add("检索", "查阅原文");
        paint(false);
        assertFalse(Arrays.equals(live, body()));
        view.scroll(1);
        paint(true);
        var pinned = body();
        log.add("整理回复", "正在整理第 50 页的解释");
        view.scroll(Double.NaN);
        view.scroll(Double.NEGATIVE_INFINITY);
        view.scroll(0);
        paint(true);
        assertArrayEquals(pinned, body());
        view.press("chat_activity_latest");
        paint(false);
        var latest = body();
        assertFalse(Arrays.equals(pinned, latest));

        view.home();
        paint(true);
        var first = body();
        view.scroll(Double.MAX_VALUE);
        paint(true);
        assertArrayEquals(first, body());
        view.end();
        paint(false);
        assertArrayEquals(latest, body());
        view.home();
        view.scroll(-Double.MAX_VALUE);
        paint(false);
        assertArrayEquals(latest, body());
        log.add("已完成", "");
        paint(false);
        assertFalse(Arrays.equals(latest, body()));
    }

    @Test void draggingUsesWrappedRowsAndFollowsArrivalsOnlyAfterReachingTheEnd() {
        for (int i = 0; i < 30; i++) log.add("进度说明", "第 " + i + " 条\n第 " + i + " 条的后半段");
        view.show(log);
        paint(false);
        var latest = body();
        view.seek(0);
        paint(true);
        var beginning = body();
        assertFalse(Arrays.equals(latest, beginning));
        view.scroll(-5);
        paint(true);
        var middle = body();
        view.seek(-10);
        paint(true);
        assertArrayEquals(beginning, body());
        view.seek(15);
        log.add("完成", "已收到回复");
        view.seek(Double.NaN);
        view.seek(Double.NEGATIVE_INFINITY);
        paint(true);
        assertArrayEquals(middle, body());
        view.seek(39); // 61 wrapped rows, 22 visible.
        paint(false);
        var resumed = body();
        log.add("检索", "新的公开内容");
        paint(false);
        assertFalse(Arrays.equals(resumed, body()));
        view.seek(Double.MAX_VALUE);
        paint(false);
    }

    @Test void aDragOnlyControlsTheLogThatPaintedTheTrack() {
        var other = new StudioChatActivity.Log(CLOCK);
        for (int i = 0; i < 50; i++) {
            log.add("检索", "第 " + i + " 项");
            other.add("检索", "另一轮的第 " + i + " 项");
        }
        view.show(log);
        paint(false);
        var bar = canvas.scrollBar;
        assertTrue(bar.press(824, 151));
        paint(true);
        bar.endFrame(false);
        assertTrue(bar.dragging());
        view.show(other);
        bar.drag(350);
        bar.beginFrame();
        paint(false);
        bar.endFrame(false);
        assertFalse(bar.dragging());
    }

    @Test void longHeadingsDetailsAndLineBreaksCanBeReadToTheLastCharacter() {
        String heading = "检索 𝛼 与 𝛽 的关系，核对原文。".repeat(90);
        String detail = "https://example.test/" + "section".repeat(800) + "\r\n\r\n末页\t";
        log.add(heading, detail + "甲");
        view.show(log);
        paint(false);
        var last = body();
        view.home();
        paint(true);
        var top = body();
        assertFalse(Arrays.equals(top, last));
        var other = new StudioChatActivity.Log(CLOCK);
        other.add(heading, detail + "乙");
        view.show(other);
        paint(false);
        assertFalse(Arrays.equals(last, body()));
        view.home();
        paint(true);
        assertArrayEquals(top, body());
        view.press("chat_activity_back");
        assertFalse(view.open());
        view.press("chat_activity_latest");
        view.scroll(-1);
        paint(false);
        assertTrue(canvas.controls.isEmpty());
    }

    private int[] body() { return pixels(190, 145, 622, 632); }

    private int[] pixels(int x, int y, int width, int height) {
        return canvas.frame.getRGB(x, y, width, height, null, 0, width);
    }

    private void paint(boolean paused) {
        canvas.controls.clear();
        canvas.g = canvas.frame.createGraphics();
        try {
            view.paint(canvas);
        } finally {
            canvas.g.dispose();
        }
        if (!view.open()) return;
        var ids = paused ? Set.of("chat_activity_back", "chat_activity_latest") : Set.of("chat_activity_back");
        assertEquals(ids.size(), canvas.controls.size());
        for (var control : canvas.controls) {
            assertTrue(control.nativeOnly());
            assertTrue(ids.contains(control.id()));
            var box = new Rectangle(control.x(), control.y(), control.w(), control.h());
            assertTrue(new Rectangle(32, 28, 824, 844).contains(box));
            assertEquals(control.id(), canvas.hit((int) box.getCenterX(), (int) box.getCenterY()));
        }
        assertTrue(Arrays.stream(pixels(870, 0, 570, 900)).allMatch(pixel -> pixel == 0));
    }
}
