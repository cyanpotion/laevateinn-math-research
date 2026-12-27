package com.xenoamess.cyan_potion.laevateinn;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

final class StudioDrawWaitTest {
    private static final long START = 7_000_000_000L;
    private StudioCanvas canvas;
    private ResearchSession room;
    private final StudioDrawWait wait = new StudioDrawWait(100, START);

    @BeforeEach void open(@TempDir Path home) throws Exception {
        room = new ResearchSession(home, home.resolve("player"), false);
        room.progress = "已收录 30 / 100 张，检索缺额 70 张 · 本组第 2 / 5 次";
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
        assertNotNull(canvas.find(panel.observing() ? "draw_animation" : "draw_live"));
        assertNull(canvas.find(panel.observing() ? "draw_live" : "draw_animation"));
        var reserved = new ArrayList<Rectangle>();
        reserved.add(new Rectangle(452, 214, 367, 43)); // Pool draw controls.
        reserved.add(new Rectangle(704, 500, 140, 310)); // Variable-height focus form.
        reserved.add(new Rectangle(236, 659, 200, 50));
        reserved.add(new Rectangle(644, 659, 200, 50));
        for (var control : canvas.controls) {
            assertTrue(control.nativeOnly(), control.id());
            var area = new Rectangle(control.x(), control.y(), control.w(), control.h());
            assertTrue(reserved.stream().noneMatch(area::intersects), control.id());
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
        room.progress = "正在取消…";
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

    @Test void onlyRealTextChangesTheEmptyViewAndSplitCharactersMatchUnsplitOutput() {
        wait.press("draw_live");
        var empty = body(wait);
        wait.append(" \n");
        paint(wait, 101_000_000_000L);
        assertArrayEquals(empty, pixels(98, 261, 708, 286));
        wait.append("第一行\r");
        body(wait);
        wait.append("\n第二行\t\uD835");
        body(wait);
        String longWord = "abc数".repeat(57);
        wait.append("\uDC9C " + longWord);
        var stream = body(wait);
        assertFalse(Arrays.equals(empty, stream));
        assertArrayEquals(expected("第一行\n第二行    𝒜 " + longWord), stream);
    }

    private static String lines(int first, int limit) {
        var text = new StringBuilder();
        for (int i = first; i < limit; i++) text.append("公开文本第 ").append(i).append(" 行\n");
        return text.toString();
    }

    @Test void followsUntilScrolledAndKeepsTheSameRowsAcrossViewsAndEvictions() {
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
        assertArrayEquals(expected(lines(6, 16)), body(wait));
        wait.scroll(-Double.MAX_VALUE);
        wait.append(lines(1030, 1031));
        assertArrayEquals(expected(lines(1021, 1031)), body(wait));
        assertNull(canvas.find("draw_latest"));
    }

    @Test void aVeryLargeBurstRetainsTheNewestTextAndCanStillBeRead() {
        wait.append("旧片段\n".repeat(100_000) + lines(0, 20));
        wait.press("draw_live");
        assertArrayEquals(expected(lines(10, 20)), body(wait));
        wait.scroll(1);
        assertArrayEquals(expected(lines(7, 17)), body(wait));
        wait.append("\u0301".repeat(100_000) + "\n" + lines(20, 40));
        wait.press("draw_latest");
        assertArrayEquals(expected(lines(30, 40)), body(wait));
    }
}
