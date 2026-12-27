package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Batch;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Card;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.awt.Color;
import java.awt.Rectangle;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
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

    @Test
    void aSecondClickOnSkipCannotActivatePoolActions(@TempDir Path home) throws IOException {
        var canvas = new StudioCanvas();
        try (var session = new ResearchSession(home, home.resolve("profile"), false)) {
            session.screen = ResearchSession.Screen.POOL;
            session.cards = batch(10).cards();
            session.reveal = new StudioReveal(batch(10), System.nanoTime());
            canvas.paint(session);
            var skip = canvas.find("reveal_skip");
            var area = new Rectangle(skip.x(), skip.y(), skip.w(), skip.h());
            session.reveal = null;
            canvas.paint(session);
            assertFalse(canvas.controls.isEmpty());
            for (var control : canvas.controls) {
                assertFalse(area.intersects(control.x(), control.y(), control.w(), control.h()), control.id());
            }
        }
    }

    @Test
    void bestMaterialFramesCloseTogetherAndHandEnteredCardsDoNotWinGold() throws IOException {
        var canvas = new StudioCanvas();
        canvas.g = canvas.frame.createGraphics();
        try {
            var mixed = new StudioReveal(batch(10), START);
            mixed.paint(canvas, START + 5_100_000_000L);
            int gold = new Color(0xF5D38B).getRGB();
            // The fourth and eighth cards are the two A's. Sample the left edge at mid-height.
            assertEquals(gold, canvas.frame.getRGB(972 - 116, 297));
            assertEquals(gold, canvas.frame.getRGB(720 - 116, 601));
            assertNotEquals(gold, canvas.frame.getRGB(720 - 116, 297));

            var cards = batch(10).cards();
            var manual = new Card("manual", "自选", "问题", "图论", "来源", "A",
                    true, false, "", "", "", "", "batch");
            var noGold = new Batch("batch", 10, "数学", "2026-01-01", 5,
                    List.of(cards.get(0), cards.get(1), cards.get(2), manual, cards.get(4)),
                    List.of(), "", Map.of(), Map.of());
            var silent = new StudioReveal(noGold, START);
            assertFalse(silent.firstGolden(START + 5_100_000_000L));
            silent.paint(canvas, START + 5_100_000_000L);
            assertEquals(new Color(0xDCE8EB).getRGB(), canvas.frame.getRGB(720 - 116, 449));
            assertNotEquals(gold, canvas.frame.getRGB(972 - 116, 449));
        } finally {
            canvas.g.dispose();
        }
    }

    @Test
    void goldCueRequiresAnActualFullyRevealedCardAndIsConsumedOnce() {
        for (int size : List.of(10, 30, 100)) {
            var reveal = new StudioReveal(batch(size), START);
            assertFalse(reveal.firstGolden(START));
            assertFalse(reveal.firstGolden(START + 1_050_000_000L));
            assertTrue(reveal.firstGolden(START + 5_500_000_000L));
            assertFalse(reveal.firstGolden(START + 5_550_000_000L));
            assertFalse(new StudioReveal(batch(size), START).firstGolden(START + 6_000_000_000L));
        }
    }

    @Test
    void denseDrawKeepsPaperVisibleAsGroupsChange() throws IOException {
        var canvas = new StudioCanvas();
        var reveal = new StudioReveal(batch(100), START);
        canvas.g = canvas.frame.createGraphics();
        try {
            // Each group takes 460 ms. At half-turn a flipping card would be edge-on.
            for (int group = 1; group < 10; group++) {
                reveal.paint(canvas, START + 1_050_000_000L + 460_000_000L * group + 57_500_000L);
                var paper = new Color(canvas.frame.getRGB(164, 350));
                assertTrue(paper.getRed() > 200 && paper.getGreen() > 180, "group " + group);
            }
        } finally {
            canvas.g.dispose();
        }
    }

    @Test
    void darkIronFacesShowQuestionReasonAndCondition() throws IOException {
        var canvas = new StudioCanvas();
        var first = withFirstCard("A 有上界吗", "缺乏样本 A", "补齐样本 A");
        var changed = withFirstCard("B 有下界吗", "缺失引理 B", "证明引理 B");
        for (int y : new int[]{302, 329, 383}) {
            var strip = new Rectangle(126, y, 180, 24);
            assertNotEquals(paintHash(canvas, first, 5100, strip), paintHash(canvas, changed, 5100, strip));
        }
        var back = new Rectangle(115, 243, 202, 175);
        assertEquals(paintHash(canvas, first, 1300, back), paintHash(canvas, changed, 1300, back));
    }

    @Test
    void totalsOnlyIncludeSettledCardsAndUseTheBadgeOfManualEntries() throws IOException {
        var canvas = new StudioCanvas();
        var original = batch(20);
        var cards = new ArrayList<>(original.cards());
        var last = cards.getLast(); // A
        var totals = new Rectangle(280, 781, 880, 32);
        cards.set(19, new Card("manual", last.title(), "问题", "图论", "来源", "A",
                true, false, "", "", "", "", "batch"));
        var reappraised = new Batch("batch", 100, "数学", "2026-01-01", 20,
                cards, List.of(), "", Map.of(), Map.of());
        assertEquals(paintHash(canvas, original, 3000, totals), paintHash(canvas, reappraised, 3000, totals));
        assertNotEquals(paintHash(canvas, original, 5400, totals), paintHash(canvas, reappraised, 5400, totals));
    }

    @Test
    void shortFinalGroupNeverRecentresCardFacesFromAnEarlierGroup() throws IOException {
        var canvas = new StudioCanvas();
        var original = batch(12);
        var cards = new ArrayList<>(original.cards());
        cards.set(0, new Card("other", "前一组的卡片", "不应出现在新位置", "图论", "来源", "B",
                false, false, "", "", "", "", "batch"));
        var changed = new Batch("batch", 100, "数学", "2026-01-01", 12, cards, List.of(), "", Map.of(), Map.of());
        var previous = new Rectangle(117, 167, 194, 255);
        assertNotEquals(paintHash(canvas, original, 3349, previous), paintHash(canvas, changed, 3349, previous));
        // Exactly halfway through the 4.6-second sequence there are only two new slots.
        var current = new Rectangle(487, 316, 211, 264);
        assertEquals(paintHash(canvas, original, 3350, current), paintHash(canvas, changed, 3350, current));
        assertEquals(paintHash(canvas, original, 3510, current), paintHash(canvas, changed, 3510, current));
    }

    @Test
    void timeJumpsAndRewindsNeverReuseTheWrongCardOrCounts() throws IOException {
        var canvas = new StudioCanvas();
        var draw = batch(98);
        var replay = new StudioReveal(draw, START);
        var facesAndSummary = new Rectangle(90, 150, 1260, 710);
        for (int ms : new int[]{1430, 4920, 5610, 1430, 5620}) {
            assertEquals(paintHash(canvas, draw, ms, facesAndSummary),
                    paintHash(canvas, replay, ms, facesAndSummary));
        }
        assertTrue(replay.active(START + 5_899_999_999L));
        assertFalse(replay.active(START + 5_900_000_000L));
    }

    @Test
    void skippingKeepsSavedTopicsAndTheActualDeficit(@TempDir Path home) throws IOException {
        try (var s = new ResearchSession(home, home.resolve("profile"), false)) {
            s.execute("press", JSON.createObjectNode().put("id", "pool"));
            s.execute("add_topic", JSON.createObjectNode().put("title", "Tree paths").put("question", "Count paths"));
            var saved = s.notebook.topics().cards();
            var draw = new Batch("batch", 30, "数学", "2026-01-01", 32, saved, List.of(), "", Map.of(), Map.of());
            for (String action : List.of("SPACE", "ESCAPE", "reveal_skip")) {
                s.showBatch(draw);
                s.tick();
                assertTrue(s.reveal != null);
                if (action.equals("reveal_skip")) s.execute("press", JSON.createObjectNode().put("id", action));
                else s.execute("ui_key", JSON.createObjectNode().put("key", action));
                assertTrue(s.reveal == null);
                assertEquals(ResearchSession.Screen.POOL, s.screen);
                assertEquals("收录 1 张，缺额 29 张。", s.message);
                assertEquals(saved, s.notebook.topics().cards());
            }
        }
    }

    private static Batch withFirstCard(String question, String reason, String condition) {
        var cards = new ArrayList<>(batch(10).cards());
        cards.set(0, new Card("first", "试题", question, "图论", "来源", "D",
                false, false, "", "", reason, condition, "batch"));
        return new Batch("batch", 10, "数学", "2026-01-01", 10,
                cards, List.of(), "", Map.of(), Map.of());
    }

    private static int paintHash(StudioCanvas canvas, Batch batch, long ms, Rectangle region) {
        return paintHash(canvas, new StudioReveal(batch, START), ms, region);
    }

    private static int paintHash(StudioCanvas canvas, StudioReveal reveal, long ms, Rectangle region) {
        canvas.g = canvas.frame.createGraphics();
        try {
            canvas.g.clearRect(0, 0, canvas.frame.getWidth(), canvas.frame.getHeight());
            reveal.paint(canvas, START + ms * 1_000_000L);
            return Arrays.hashCode(canvas.frame.getRGB(region.x, region.y, region.width, region.height,
                    null, 0, region.width));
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
