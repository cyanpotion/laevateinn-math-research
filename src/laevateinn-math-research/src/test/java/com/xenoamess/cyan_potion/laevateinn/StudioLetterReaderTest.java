package com.xenoamess.cyan_potion.laevateinn;

import org.junit.jupiter.api.Test;

import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class StudioLetterReaderTest {
    private static final String LETTER = "桌边的纸条\n\n今天先读一行吧。\n\nLævateinn";

    @Test void showsOnlyAvailableDirectionsAndNoOtherControls() throws IOException {
        var canvas = new StudioCanvas();
        var letters = List.of(LETTER, LETTER, LETTER);
        paint(canvas, List.of(), 0);
        paint(canvas, List.of(LETTER), 0);
        paint(canvas, letters, 0, "post_next");
        paint(canvas, letters, 1, "post_prev", "post_next");
        paint(canvas, letters, 2, "post_prev");
        paint(canvas, letters, 12, "post_prev");
    }

    @Test void datedTitleRetainsTheDeliveryDay() throws IOException {
        var canvas = new StudioCanvas();
        String title = "蛋糕旁的小纸签 · 2026 年 3 月 ";
        paint(canvas, List.of(title + "14 日\n正文\nLævateinn"), 0);
        int[] first = canvas.frame.getRGB(64, 159, 796, 53, null, 0, 796);
        paint(canvas, List.of(title + "15 日\n正文\nLævateinn"), 0);
        assertFalse(Arrays.equals(first, canvas.frame.getRGB(64, 159, 796, 53, null, 0, 796)));
    }

    @Test void longArchivedTitleKeepsItsDateOnEverySheetWithoutMovingTheLetter() throws IOException {
        var canvas = new StudioCanvas();
        String subject = "窗边 · 旧笺" + "我把纸条夹在了书里".repeat(5);
        String body = "\n\n" + "一行旧笔记。\n".repeat(18) + "末行\n\nLævateinn";
        for (String date : List.of(" · 2028-02-29", " · 2026 年 3 月 14 日")) {
            String shortSubject = subject.substring(0, 31 - date.length()) + "…";
            for (int page = 0; page < 2; page++) {
                String button = page == 0 ? "post_next" : "post_prev";
                paint(canvas, List.of(shortSubject + date + body), page, button);
                int[] expected = canvas.frame.getRGB(0, 0, 1440, 900, null, 0, 1440);
                paint(canvas, List.of(subject + date + body), page, button);
                assertArrayEquals(expected, canvas.frame.getRGB(0, 0, 1440, 900, null, 0, 1440), date);
                assertTrue(Arrays.stream(canvas.frame.getRGB(674, 117, 164, 42, null, 0, 164))
                        .allMatch(pixel -> pixel == 0), "Daily activities button must remain clear");
            }
        }
    }

    @Test void entireLongLetterFitsBeforeTheSignatureAndStaysInsidePaper() throws IOException {
        String body = "一行行看下去。".repeat(10);
        String letter = "一张便笺\r\n" + (body + "\r\n\r\n").repeat(4);
        var canvas = new StudioCanvas();
        paint(canvas, List.of(letter + "字".repeat(39) + "甲\r\nLævateinn"), 0);
        int[] rows = bodyPixels(canvas.frame);
        assertTrue(Arrays.stream(rows).anyMatch(pixel -> pixel != 0));
        assertTrue(Arrays.stream(canvas.frame.getRGB(498, 589, 354, 45, null, 0, 354))
                .anyMatch(pixel -> pixel != 0));
        var panel = new Rectangle(58, 115, 807, 598);
        for (int y = 0; y < canvas.frame.getHeight(); y++) {
            for (int x = 0; x < canvas.frame.getWidth(); x++) {
                if (canvas.frame.getRGB(x, y) != 0) assertTrue(panel.contains(x, y));
            }
        }
        paint(canvas, List.of(letter + "字".repeat(39) + "乙\r\nLævateinn"), 0);
        assertFalse(Arrays.equals(rows, bodyPixels(canvas.frame)), "The final character should remain visible");
    }

    @Test void longLetterContinuesBeforeTheNextEnvelopeAndSignsOnlyTheLastSheet() throws IOException {
        var canvas = new StudioCanvas();
        String start = "一封长信\n\n" + "草稿上的一行字。\n".repeat(18);
        var inbox = List.of(start + "甲\n\nLævateinn", LETTER);
        paint(canvas, inbox, 0, "post_next");
        assertTrue(Arrays.stream(canvas.frame.getRGB(498, 589, 354, 45, null, 0, 354))
                .allMatch(pixel -> pixel == 0));
        paint(canvas, inbox, 1, "post_prev", "post_next");
        int[] tail = bodyPixels(canvas.frame);
        assertTrue(Arrays.stream(canvas.frame.getRGB(498, 589, 354, 45, null, 0, 354))
                .anyMatch(pixel -> pixel != 0));
        paint(canvas, List.of(start + "乙\n\nLævateinn", LETTER), 1, "post_prev", "post_next");
        assertFalse(Arrays.equals(tail, bodyPixels(canvas.frame)));
        paint(canvas, inbox, 2, "post_prev");
        int[] next = bodyPixels(canvas.frame);
        paint(canvas, List.of(LETTER), 0);
        assertArrayEquals(next, bodyPixels(canvas.frame));
    }

    @Test void anOldPageIndexCannotRevealAnotherProfilesMail() throws IOException {
        var canvas = new StudioCanvas();
        var date = java.time.LocalDate.of(2028, 2, 29);
        var firstVisit = StudioPost.letters(date, 0);
        paint(canvas, firstVisit, 0);
        int[] first = bodyPixels(canvas.frame);
        var unlocked = StudioPost.letters(date, 50);
        paint(canvas, unlocked, unlocked.size() - 1, "post_prev");
        assertFalse(Arrays.equals(first, bodyPixels(canvas.frame)));
        paint(canvas, firstVisit, unlocked.size() - 1);
        assertArrayEquals(first, bodyPixels(canvas.frame));
    }

    private static int[] bodyPixels(BufferedImage image) {
        return image.getRGB(64, 222, 796, 365, null, 0, 796);
    }

    private static void paint(StudioCanvas canvas, List<String> letters, int index, String... expected) {
        canvas.g = canvas.frame.createGraphics();
        try {
            canvas.g.setComposite(java.awt.AlphaComposite.Clear);
            canvas.g.fillRect(0, 0, canvas.frame.getWidth(), canvas.frame.getHeight());
            canvas.g.setComposite(java.awt.AlphaComposite.SrcOver);
            canvas.controls.clear();
            StudioLetterReader.paint(canvas, letters, index);
        } finally {
            canvas.g.dispose();
        }
        assertEquals(List.of(expected), canvas.controls.stream().map(StudioCanvas.Control::id).toList());
        for (var button : canvas.controls) {
            assertFalse(button.nativeOnly());
            assertEquals(button.id(), canvas.hit(button.x() + button.w() / 2, button.y() + button.h() / 2));
        }
    }
}
