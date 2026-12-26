package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Batch;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Card;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StudioRevealTest {
    private static final long START = 712_384_100_000L;

    @Test
    void skipsEmptyDrawsAndNeverHoldsControlsAfterSixSeconds() throws IOException {
        var empty = new StudioReveal(batch(0), START);
        var reveal = new StudioReveal(batch(10), START);
        assertFalse(empty.active(START));
        assertFalse(reveal.active(START - 1));
        assertTrue(reveal.active(START));
        assertFalse(reveal.active(START + 6_000_000_000L));
        var canvas = new StudioCanvas();
        canvas.area("start", 20, 20, 50, 50, false);
        empty.paint(canvas, START);
        reveal.paint(canvas, START + 6_000_000_000L);
        assertEquals("start", canvas.hit(31, 31));
    }

    @Test
    void onlyTheSkipButtonIsLiveAndTheDrawingContextIsRestored() throws IOException {
        var canvas = new StudioCanvas();
        canvas.area("start", 20, 20, 50, 50, false);
        var batch = batch(8);
        var reveal = new StudioReveal(batch, START);
        var original = canvas.frame.createGraphics();
        canvas.g = original;
        try {
            for (long ms : new long[]{550, 1900, 3450, 5100}) {
                reveal.paint(canvas, START + ms * 1_000_000L);
                assertSame(original, canvas.g);
                assertEquals(1, canvas.controls.size());
                var skip = canvas.controls.getFirst();
                assertFalse(skip.nativeOnly());
                assertEquals("reveal_skip", canvas.hit(skip.x() + 2, skip.y() + 2));
                assertEquals("", canvas.hit(31, 31));
            }
            assertEquals(2, batch.deficit());
            assertEquals(batch(8), batch);
        } finally {
            original.dispose();
        }
    }

    @Test
    void hundredDrawReachesLastGroupAndUsesItsActualMaterial() throws IOException {
        var canvas = new StudioCanvas();
        var reveal = new StudioReveal(batch(100), START);
        canvas.g = canvas.frame.createGraphics();
        try {
            reveal.paint(canvas, START + 1_400_000_000L);
            int first = canvas.frame.getRGB(300, 187);
            reveal.paint(canvas, START + 5_580_000_000L);
            int last = canvas.frame.getRGB(300, 187);
            assertNotEquals(first, last);
            reveal.paint(canvas, START + 1_400_000_000L);
            assertEquals(first, canvas.frame.getRGB(300, 187));
        } finally {
            canvas.g.dispose();
        }
    }

    private static Batch batch(int count) {
        List<Card> cards = IntStream.range(0, count).mapToObj(i -> new Card("c" + i, "选题 " + i,
                "问题", "图论", "来源", List.of("D", "C", "B", "A").get(i % 4),
                i == 4, false, "", "", "", "", "batch")).toList();
        return new Batch("batch", count > 10 ? 100 : 10, "数学", "2026-01-01", count,
                cards, List.of(), "", Map.of(), Map.of());
    }
}
