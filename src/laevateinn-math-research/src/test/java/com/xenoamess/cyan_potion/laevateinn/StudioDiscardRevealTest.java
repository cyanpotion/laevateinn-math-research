package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Batch;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Card;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

final class StudioDiscardRevealTest {
    private static final long START = 1_000_000_000L;
    private static final StudioCardSkin SKIN = StudioCardSkin.CAMPUS;
    private static final Color CREAM = new Color(0xFFF6DD);

    private static Card card(int number, String badge) {
        boolean manual = badge.equals("X");
        return new Card("c" + number, "候选 " + number, "路径问题", "图论", "来源",
                manual ? "A" : badge, manual, false, "", "", "重合待核", "", "batch");
    }

    private static Batch batch(List<Card> accepted, int first, int discarded) {
        var discards = IntStream.range(first, first + discarded).mapToObj(i -> card(i, "F")).toList();
        var issues = IntStream.rangeClosed(1, discarded)
                .mapToObj(i -> "T" + (accepted.size() + i) + " 重合待核").toList();
        return new Batch("batch", 10, "图论", "2026-01-01", accepted.size() + discarded, accepted,
                issues, "", Map.of(), Map.of(), discards);
    }

    private static void paint(StudioCanvas canvas, StudioReveal reveal, long millis) {
        canvas.g = canvas.frame.createGraphics();
        try {
            reveal.paint(canvas, START + millis * 1_000_000L);
            assertEquals(1, canvas.controls.size());
            assertEquals("reveal_skip", canvas.controls.getFirst().id());
        } finally {
            canvas.g.dispose();
        }
    }

    // Match only the opaque pixels of the expected text and card artwork against the painted board.
    private static void checkInk(StudioCanvas canvas, int x, int y, int width, int height, Runnable draw) {
        var image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB_PRE);
        canvas.g = image.createGraphics();
        try {
            draw.run();
        } finally {
            canvas.g.dispose();
        }
        int checked = 0;
        for (int j = 0; j < height; j++) {
            for (int i = 0; i < width; i++) {
                int expected = image.getRGB(i, j);
                if (expected >>> 24 != 255) continue;
                int actual = canvas.frame.getRGB(x + i, y + j);
                if (expected != actual) assertEquals(expected, actual, "Pixel " + (x + i) + ", " + (y + j));
                checked++;
            }
        }
        assertTrue(checked > 0);
    }

    private static void checkTitle(StudioCanvas canvas, String text) {
        checkInk(canvas, 75, 70, 350, 36, () -> {
            int size = 20;
            while (size > 14 && canvas.width(text, size) > 350) size--;
            assertTrue(canvas.width(text, size) <= 350);
            canvas.text(text, 0, 25, size, new Color(0xF5D38B));
        });
    }

    private static void checkTally(StudioCanvas canvas, int x, int number) {
        checkInk(canvas, x, 782, 64, 30, () -> canvas.text("× " + number, 0, 21, 18, CREAM));
    }

    @ParameterizedTest @EnumSource(StudioCardSkin.class)
    void twoKeptAndEightDiscardedKeepTheirOrderAndSeparateTalliesOnReplay(StudioCardSkin skin) throws IOException {
        var canvas = new StudioCanvas();
        var batch = batch(List.of(card(1, "B"), card(2, "X")), 3, 8);
        for (boolean replay : List.of(false, true)) {
            var reveal = new StudioReveal(batch, START, replay, skin, replay);
            paint(canvas, reveal, 5100);
            checkTitle(canvas, "返回 10 题 · 入池 2 张 · 废牌 F 8 张");
            checkTally(canvas, 617, 1); // B
            checkTally(canvas, 899, 1); // X
            checkTally(canvas, 993, 8); // F
            assertFalse(reveal.firstGolden(START + 5_100_000_000L));
            for (int i = 0; i < 10; i++) {
                var card = i < 2 ? batch.cards().get(i) : batch.discards().get(i - 2);
                checkInk(canvas, 104 + 252 * (i % 5), 158 + 304 * (i / 5), 224, 278,
                        () -> StudioCardArt.face(canvas, skin, card, 0, 0));
            }
        }
    }

    @Test void allDiscardedStillTurnAndOnlySettledCardsCount() throws IOException {
        var canvas = new StudioCanvas();
        var reveal = new StudioReveal(batch(List.of(), 1, 10), START);
        assertEquals(5_900_000_000L, reveal.durationNanos());
        paint(canvas, reveal, 2200);
        checkTally(canvas, 946, 1);
        paint(canvas, reveal, 5100);
        checkTitle(canvas, "返回 10 题 · 入池 0 张 · 废牌 F 10 张");
        checkTally(canvas, 946, 10);
        checkInk(canvas, 714, 110, 18, 26, () -> canvas.text("F", 0, 20, 16, new Color(0x84313F)));
        assertFalse(reveal.firstGolden(START + 5_100_000_000L));
    }

    @Test void surplusDiscardFacesReachTheShortLastPageWithoutRepeatingEarlierCards() throws IOException {
        var canvas = new StudioCanvas();
        var full = batch(List.of(card(1, "C"), card(2, "D")), 3, 10);
        var last = batch(List.of(), 11, 2);
        paint(canvas, new StudioReveal(last, START), 5100);
        int[] expected = canvas.frame.getRGB(470, 294, 500, 310, null, 0, 500);
        for (boolean replay : List.of(false, true)) {
            var reveal = new StudioReveal(full, START, replay, SKIN, replay);
            assertEquals(10_000_000_000L, reveal.durationNanos());
            paint(canvas, reveal, 5100);
            checkTally(canvas, 946, 8);
            paint(canvas, reveal, 9200);
            assertArrayEquals(expected, canvas.frame.getRGB(470, 294, 500, 310, null, 0, 500));
            checkTally(canvas, 946, 10);
        }
    }

    @Test void oldIssueTextDoesNotCreateAFaceWithoutASavedDiscard() throws IOException {
        var old = new Batch("batch", 10, "图论", "2026-01-01", 12, List.of(card(1, "A")),
                IntStream.rangeClosed(2, 12).mapToObj(i -> "T" + i + " 旧审核记录").toList(),
                "", Map.of(), Map.of());
        var replay = new StudioReveal(old, START, false, SKIN, true);
        assertEquals(5_900_000_000L, replay.durationNanos());
        assertTrue(replay.firstGolden(START + 5_100_000_000L));
        var canvas = new StudioCanvas();
        paint(canvas, replay, 5100);
        checkTitle(canvas, "返回 12 题 · 入池 1 张 · 废牌 F 0 张");
    }
}
