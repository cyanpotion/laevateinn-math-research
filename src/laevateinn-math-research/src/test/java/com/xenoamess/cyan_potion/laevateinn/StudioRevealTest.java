package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Batch;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Card;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StudioRevealTest {
    private static final long START = 712_384_100_000L;
    // Frame comparisons must stay deterministic while subject portraits warm up asynchronously.
    private static final String FIELD = "未归类";

    @Test
    void skipsEmptyDrawsAndReleasesASingleGroupWithinSixSeconds() throws IOException {
        var empty = new StudioReveal(batch(1, 0), START);
        var reveal = new StudioReveal(batch(10), START);
        assertEquals(0, empty.durationNanos());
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
            assertEquals(8, batch.cards().size());
            assertEquals(batch(8), batch);
        } finally {
            original.dispose();
        }
    }

    @Test
    void theSummaryUsesTheActualCountAndTheLastPageShowsBothExtraCards() throws IOException {
        var canvas = new StudioCanvas();
        var footer = new Rectangle(330, 817, 780, 46);
        var single = batch(1, 1);
        var partial = new Batch("batch", 10, "数学", "2026-01-01", 2, single.cards(),
                List.of("T2 与已知论文重复"), "", Map.of(), Map.of());
        assertEquals(paintHash(canvas, single, 5100, footer), paintHash(canvas, partial, 5100, footer));
        assertNotEquals(paintHash(canvas, partial, 5100, footer), paintHash(canvas, batch(10, 2), 5100, footer));

        var saved = batch(10, 12);
        var reveal = new StudioReveal(saved, START);
        assertEquals(10_000_000_000L, reveal.durationNanos());
        var extra = new Batch("batch", 1, "数学", "2026-01-01", 2, saved.cards().subList(10, 12),
                List.of(), "", Map.of(), Map.of());
        var center = new Rectangle(470, 294, 500, 310);
        assertEquals(paintHash(canvas, extra, 5100, center), paintHash(canvas, reveal, 9200, center));
    }

    @Test
    void aSingleRequestRevealsEverySavedFaceOnFirstPlayAndReplay() throws IOException {
        var canvas = new StudioCanvas();
        var center = new Rectangle(610, 315, 220, 268);
        for (int count : List.of(2, 3)) {
            var saved = batch(1, count);
            var live = new StudioReveal(saved, START);
            var replay = new StudioReveal(saved, START, true, StudioCardSkin.CAMPUS, true);
            assertEquals(5_900_000_000L, live.durationNanos());
            assertEquals(live.durationNanos(), replay.durationNanos());
            for (int i = 0; i < count; i++) {
                var card = new Batch("batch", 1, "数学", "2026-01-01", 1, List.of(saved.cards().get(i)),
                        List.of(), "", Map.of(), Map.of());
                var slot = new Rectangle(center);
                slot.translate(252 * i - 126 * (count - 1), 0);
                int expected = paintHash(canvas, card, 5100, center);
                assertEquals(expected, paintHash(canvas, live, 5100, slot));
                assertEquals(expected, paintHash(canvas, replay, 5100, slot));
            }
        }
    }

    @Test
    void hundredDrawReachesLastGroupAndUsesItsActualFaces() throws IOException {
        var canvas = new StudioCanvas();
        var draw = batch(100);
        var reveal = new StudioReveal(draw, START);
        var slot = new Rectangle(104, 158, 224, 278);
        int first = paintHash(canvas, reveal, 4400, slot);
        assertCard(canvas, StudioCardSkin.CAMPUS, draw.cards().getFirst(), 0);
        int last = paintHash(canvas, reveal, 42100, slot);
        assertCard(canvas, StudioCardSkin.CAMPUS, draw.cards().get(90), 0);
        assertNotEquals(first, last);
        assertEquals(first, paintHash(canvas, reveal, 4400, slot));
    }

    @Test
    void everySkinSuppliesBothSidesInNormalAndReducedMotion() throws IOException {
        var canvas = new StudioCanvas();
        var draw = batch(10);
        var row = new Rectangle(104, 158, 1232, 278);
        var backs = new HashSet<Integer>();
        var fronts = new HashSet<Integer>();
        for (var skin : StudioCardSkin.values()) {
            var animated = new StudioReveal(draw, START, false, skin);
            var quiet = new StudioReveal(draw, START, true, skin);
            int reverse = paintHash(canvas, animated, 1550, row);
            assertCard(canvas, skin, null, 0);
            assertEquals(reverse, paintHash(canvas, quiet, 0, row), skin.name());
            int face = paintHash(canvas, animated, 5100, row);
            // The first row contains D, C, B, A and a manually entered X.
            for (int i = 0; i < 5; i++) assertCard(canvas, skin, draw.cards().get(i), i);
            assertEquals(face, paintHash(canvas, quiet, 5100, row), skin.name());
            assertTrue(backs.add(reverse), "Repeated back: " + skin);
            assertTrue(fronts.add(face), "Repeated faces: " + skin);
        }
    }

    /** Compare opaque pixels at native size, excluding the shadow and animated highlights outside the card. */
    private static void assertCard(StudioCanvas canvas, StudioCardSkin skin, Card card, int column) {
        var expected = new BufferedImage(224, 278, BufferedImage.TYPE_INT_ARGB_PRE);
        var base = canvas.g;
        canvas.g = expected.createGraphics();
        try {
            if (card == null) StudioCardArt.back(canvas, skin, 0, 0);
            else StudioCardArt.face(canvas, skin, card, 0, 0);
        } finally {
            canvas.g.dispose();
            canvas.g = base;
        }
        int checked = 0;
        for (int y = 0; y < 278; y++) {
            for (int x = 0; x < 224; x++) {
                int pixel = expected.getRGB(x, y);
                if (pixel >>> 24 != 255) continue;
                int actual = canvas.frame.getRGB(104 + 252 * column + x, 158 + y);
                if (pixel != actual) assertEquals(pixel, actual, skin + " column " + column + " at " + x + "," + y);
                checked++;
            }
        }
        assertTrue(checked > 40_000, "Missing card artwork: " + skin);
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
            var manual = new Card("manual", "自选", "问题", FIELD, "来源", "A",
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
            assertFalse(new StudioReveal(batch(size), START).firstGolden(START + reveal.durationNanos()));
        }
    }

    @Test
    void denseDrawFoldsAcrossTheChosenBackAtEveryGroupBoundary() throws IOException {
        var canvas = new StudioCanvas();
        var reveal = new StudioReveal(batch(100), START, false, StudioCardSkin.ORBIT);
        var slot = new Rectangle(105, 159, 222, 276);
        int back = paintHash(canvas, reveal, 1550, slot);
        for (int group = 1; group < 10; group++) {
            int midpoint = 1550 + 4100 * group + 270;
            assertEquals(back, paintHash(canvas, reveal, midpoint, slot), "group " + group);
            assertNotEquals(back, paintHash(canvas, reveal, midpoint + 270, slot));
        }
    }

    @Test
    void deferredCardsShowQuestionReasonAndConditionOnlyAfterTurning() throws IOException {
        var canvas = new StudioCanvas();
        var original = withFirstCard("A 有上界吗", "缺乏样本 A", "补齐样本 A");
        var variants = List.of(withFirstCard("B 有下界吗", "缺乏样本 A", "补齐样本 A"),
                withFirstCard("A 有上界吗", "缺失引理 B", "补齐样本 A"),
                withFirstCard("A 有上界吗", "缺乏样本 A", "证明引理 B"));
        var slot = new Rectangle(104, 158, 224, 278);
        for (var skin : StudioCardSkin.values()) {
            var reveal = new StudioReveal(original, START, false, skin);
            int back = paintHash(canvas, reveal, 1550, slot);
            int face = paintHash(canvas, reveal, 5100, slot);
            for (var variant : variants) {
                var changed = new StudioReveal(variant, START, false, skin);
                assertEquals(back, paintHash(canvas, changed, 1550, slot), skin.name());
                assertNotEquals(face, paintHash(canvas, changed, 5100, slot), skin.name());
            }
        }
    }

    @Test
    void totalsOnlyIncludeSettledCardsAndUseTheBadgeOfManualEntries() throws IOException {
        var canvas = new StudioCanvas();
        var original = batch(20);
        var cards = new ArrayList<>(original.cards());
        var last = cards.getLast(); // A
        var totals = new Rectangle(280, 781, 880, 32);
        cards.set(19, new Card("manual", last.title(), "问题", FIELD, "来源", "A",
                true, false, "", "", "", "", "batch"));
        var reappraised = new Batch("batch", 100, "数学", "2026-01-01", 20,
                cards, List.of(), "", Map.of(), Map.of());
        assertEquals(paintHash(canvas, original, 3000, totals), paintHash(canvas, reappraised, 3000, totals));
        assertNotEquals(paintHash(canvas, original, 8300, totals), paintHash(canvas, reappraised, 8300, totals));
    }

    @Test
    void theTallyStaysInsideTheMiddleOfTheBoard() throws IOException {
        var canvas = new StudioCanvas();
        var draw = batch(10); // D, C, B, A, X across the first row.
        var outside = List.of(new Rectangle(0, 780, 420, 32), new Rectangle(1020, 780, 420, 32));
        for (var strip : outside) {
            assertEquals(paintHash(canvas, draw, 1500, strip), paintHash(canvas, draw, 5100, strip));
        }
        var tally = new Rectangle(420, 780, 600, 32);
        assertNotEquals(paintHash(canvas, draw, 1500, tally), paintHash(canvas, draw, 5100, tally));
    }

    @Test
    void shortFinalGroupNeverRecentresCardFacesFromAnEarlierGroup() throws IOException {
        var canvas = new StudioCanvas();
        var original = batch(12);
        var cards = new ArrayList<>(original.cards());
        cards.set(0, new Card("other", "前一组的卡片", "不应出现在新位置", FIELD, "来源", "B",
                false, false, "", "", "", "", "batch"));
        var changed = new Batch("batch", 100, "数学", "2026-01-01", 12, cards, List.of(), "", Map.of(), Map.of());
        var previous = new Rectangle(117, 167, 194, 255);
        assertNotEquals(paintHash(canvas, original, 5649, previous), paintHash(canvas, changed, 5649, previous));
        // The second group begins with just two new slots, both centred.
        var current = new Rectangle(487, 316, 211, 264);
        assertEquals(paintHash(canvas, original, 5650, current), paintHash(canvas, changed, 5650, current));
        assertEquals(paintHash(canvas, original, 5810, current), paintHash(canvas, changed, 5810, current));
    }

    @Test
    void aRecenteredPairUsesTheSameBackEvenAfterRewindingFromTheLastGroup() throws IOException {
        var canvas = new StudioCanvas();
        var skin = StudioCardSkin.FOLDED;
        var pair = new Rectangle(470, 289, 500, 320);
        int expected = paintHash(canvas, new StudioReveal(batch(2), START, true, skin), 0, pair);
        var reveal = new StudioReveal(batch(12), START, false, skin);
        assertEquals(expected, paintHash(canvas, reveal, 5650, pair));
        assertNotEquals(expected, paintHash(canvas, reveal, 8050, pair));
        assertEquals(expected, paintHash(canvas, reveal, 5650, pair));
    }

    @Test
    void timeJumpsAndRewindsNeverReuseTheWrongCardOrCounts() throws IOException {
        var canvas = new StudioCanvas();
        var draw = batch(98);
        var replay = new StudioReveal(draw, START);
        var facesAndSummary = new Rectangle(90, 150, 1260, 710);
        for (int ms : new int[]{1430, 4920, 6041, 25280, 40180, 6168, 1430, 41700}) {
            assertEquals(paintHash(canvas, draw, ms, facesAndSummary),
                    paintHash(canvas, replay, ms, facesAndSummary));
        }
        assertTrue(replay.active(START + 42_799_999_999L));
        assertFalse(replay.active(START + 42_800_000_000L));
    }

    @Test
    void timeBudgetTracksRealGroupsAndNeedsNoRepaintsDuringReading() {
        for (int count : List.of(0, 1, 10, 11, 30, 91, 100)) {
            int groups = Math.ceilDiv(count, 10);
            var reveal = new StudioReveal(batch(count), START);
            long duration = count == 0 ? 0 : (1800L + 4100L * groups) * 1_000_000;
            assertEquals(duration, reveal.durationNanos());
            assertFalse(reveal.redraw(START - 1));
            for (int i = 0; i < groups; i++) {
                long next = START + (1550L + 4100L * i) * 1_000_000;
                assertTrue(reveal.redraw(next));
                assertFalse(reveal.redraw(next));
                assertTrue(reveal.redraw(next + 2_400_000_000L));
                assertFalse(reveal.redraw(next + 4_099_999_999L));
            }
            if (groups > 0) assertTrue(reveal.redraw(START + duration - 200_000_000L));
            assertFalse(reveal.redraw(START + duration));
        }
    }

    @Test
    void replayOffersEveryMovingFrameAtSixtyHertzAndSkipsBothReadingPauses() {
        var replay = new StudioReveal(batch(10, 16), START, false, StudioCardSkin.CAMPUS, true);
        assertEquals(10_000_000_000L, replay.durationNanos());
        for (int tick = 0; tick < 600; tick++) {
            long now = START + tick * 1_000_000_000L / 60;
            // Include the first fully settled frame after each page's last highlight.
            boolean moving = tick <= 236 || tick >= 339 && tick <= 482 || tick >= 585;
            assertEquals(moving, replay.redraw(now), "tick " + tick);
            assertFalse(replay.redraw(now));
        }
    }

    @Test
    void onlySkipTheUnderlayUntilTheFadeAndNeverOutsideTheReveal() {
        var draw = batch(10, 16);
        assertFalse(new StudioReveal(batch(1, 0), START).opaque(START));
        for (boolean quiet : List.of(false, true)) {
            var replay = new StudioReveal(draw, START, quiet, StudioCardSkin.CAMPUS, true);
            long end = START + replay.durationNanos();
            assertFalse(replay.opaque(START - 1));
            assertTrue(replay.opaque(START));
            assertTrue(replay.opaque(end - 250_000_000L));
            assertEquals(quiet, replay.opaque(end - 249_999_999L));
            assertEquals(quiet, replay.opaque(end - 1));
            assertFalse(replay.opaque(end));
        }
    }

    @Test
    void interleavedReplaysNeverShareFirstCardsOrReuseLaterSlotsForEarlierPages() throws IOException {
        var canvas = new StudioCanvas();
        var first = withFirstCard("第一组问题", "暂缓", "补证");
        var second = withFirstCard("另一组问题", "暂缓", "核对");
        var a = new StudioReveal(first, START, false, StudioCardSkin.CAMPUS, true);
        var b = new StudioReveal(second, START, false, StudioCardSkin.CAMPUS, true);
        var many = new StudioReveal(batch(10, 116), START, false, StudioCardSkin.CAMPUS, true);
        var slot = new Rectangle(104, 158, 224, 278);
        assertEquals(bilinearHash(canvas, a, 0, slot), bilinearHash(canvas, b, 0, slot));
        int firstPage = bilinearHash(canvas, many, 5100, slot);
        int lastPage = bilinearHash(canvas, many, 5100 + 11 * 4100, slot);
        assertNotEquals(firstPage, lastPage);
        assertEquals(firstPage, bilinearHash(canvas, many, 5100, slot));
        int firstFace = bilinearHash(canvas, a, 5100, slot);
        int otherFace = bilinearHash(canvas, b, 5100, slot);
        assertNotEquals(firstFace, otherFace);
        assertEquals(firstFace, bilinearHash(canvas, new StudioReveal(first, START), 5100, slot));
        assertEquals(otherFace, bilinearHash(canvas, new StudioReveal(second, START), 5100, slot));
    }

    @Test
    void portraitRequestsStayWithinOnePageAndDoNotRepeatAtEveryFrame() {
        var draw = batch(23);
        var reveal = new StudioReveal(draw, START);
        var requested = new ArrayList<Card>();
        reveal.requestPortraits(0, requested::add);
        reveal.requestPortraits(0, requested::add);
        assertEquals(draw.cards().subList(0, 10), requested);
        reveal.requestPortraits(1, requested::add);
        assertEquals(draw.cards().subList(0, 20), requested);
        reveal.requestPortraits(2, requested::add);
        reveal.requestPortraits(2, requested::add);
        assertEquals(draw.cards(), requested);
    }

    @Test
    void preparingTheDeckKeepsTheLiveFrameAndSkipButtonUntilTheFade(@TempDir Path home) throws Exception {
        try (var session = new ResearchSession(home, home.resolve("profile"), false)) {
            for (int i = 1; i <= 8; i++) session.notebook.topics().add("测试题 " + i, "如何选择 " + i + " 个顶点？");
            session.execute("press", JSON.createObjectNode().put("id", "pool"));
            session.execute("press", JSON.createObjectNode().put("id", "deck_next"));
            session.hovered = "deck_row_0";
            var live = new StudioCanvas();
            var expected = new StudioCanvas();
            live.paint(session);
            expected.paint(session);
            var reveal = new StudioReveal(batch(10), START);
            var reference = new StudioReveal(batch(10), START);
            long revision = session.revision();
            live.g = live.frame.createGraphics();
            expected.g = expected.frame.createGraphics();
            try {
                assertTrue(reveal.paintBeforeView(live, START + 3_925_000_000L, revision));
                var pixels = ((DataBufferInt) live.frame.getRaster().getDataBuffer()).getData();
                var snapshot = pixels.clone();
                var controls = List.copyOf(live.controls);
                assertEquals(List.of("reveal_skip"), controls.stream().map(StudioCanvas.Control::id).toList());
                reveal.prepareFade(live, session, START + 4_200_000_000L);
                reveal.prepareFade(live, session, START + 4_250_000_000L);
                assertArrayEquals(snapshot, pixels);
                assertEquals(controls, live.controls);
                assertEquals(revision, session.revision());
                long fading = START + 5_810_000_000L;
                assertTrue(reveal.redraw(fading));
                assertTrue(reveal.paintBeforeView(live, fading, revision + 1));
                reference.paint(expected, fading);
                assertArrayEquals(((DataBufferInt) expected.frame.getRaster().getDataBuffer()).getData(), pixels);
                assertEquals(controls, live.controls);
                assertFalse(reveal.paintBeforeView(live, fading, revision + 2));
                assertFalse(reveal.paintBeforeView(expected, fading, revision + 1));
            } finally {
                live.g.dispose();
                expected.g.dispose();
            }
        }
    }

    @Test
    void scrollingDuringPreparationCannotReuseTheOldDeckOrExposeItsButtons(@TempDir Path home) throws Exception {
        try (var session = new ResearchSession(home, home.resolve("profile"), false)) {
            for (int i = 1; i <= 7; i++) session.notebook.topics().add("测试题 " + i, "如何选择 " + i + " 个顶点？");
            session.execute("press", JSON.createObjectNode().put("id", "pool"));
            var canvas = new StudioCanvas();
            canvas.paint(session);
            var reveal = new StudioReveal(batch(10), START);
            canvas.g = canvas.frame.createGraphics();
            try {
                assertTrue(reveal.paintBeforeView(canvas, START + 4_000_000_000L, session.revision()));
                reveal.prepareFade(canvas, session, START + 4_200_000_000L);
                long fading = START + 5_800_000_000L;
                assertFalse(reveal.paintBeforeView(canvas, fading, session.revision()));
                session.chatWheel(-1);
                assertEquals(1, session.deck.page());
                reveal.prepareFade(canvas, session, START + 4_400_000_000L);
                assertFalse(reveal.paintBeforeView(canvas, fading, session.revision()));
                assertEquals(List.of("reveal_skip"), canvas.controls.stream().map(StudioCanvas.Control::id).toList());
            } finally {
                canvas.g.dispose();
            }
            canvas.paint(session);
            assertNotNull(canvas.find("deck_row_0"));
            assertNull(canvas.find("deck_row_1"));
        }
    }

    @Test
    void fadeMatchesFreshLayersAndRefreshesWhenTheViewOrCanvasChanges() throws IOException {
        var draw = batch(10, 16);
        var replay = new StudioReveal(draw, START);
        var reference = new StudioReveal(draw, START);
        var canvas = new StudioCanvas();
        var fresh = new StudioCanvas();
        long revision = 40;
        Color view = Color.CYAN;
        canvas.g = canvas.frame.createGraphics();
        fresh.g = fresh.frame.createGraphics();
        try {
            for (var c : List.of(canvas, fresh)) {
                c.g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                c.g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            }
            for (int ms : new int[]{8023, 8024, 9750, 9770, 9800, 9850, 9920, 9999}) {
                long now = START + ms * 1_000_000L;
                if (replay.redraw(now)) revision++;
                if (ms == 9850) {
                    view = Color.MAGENTA;
                    revision++;
                }
                boolean painted = replay.paintBeforeView(canvas, now, revision);
                // A jump straight into the fade has no idle tick to prepare the first destination.
                assertEquals(ms != 9770 && ms != 9850, painted, "at " + ms);
                if (!painted) {
                    canvas.g.setColor(view);
                    canvas.g.fillRect(0, 0, 1440, 900);
                    replay.paintOverView(canvas, now, revision);
                }
                fresh.g.setColor(view);
                fresh.g.fillRect(0, 0, 1440, 900);
                reference.paint(fresh, now);
                assertArrayEquals(((DataBufferInt) fresh.frame.getRaster().getDataBuffer()).getData(),
                        ((DataBufferInt) canvas.frame.getRaster().getDataBuffer()).getData(), "at " + ms);
                assertEquals(fresh.controls, canvas.controls);
            }
            long end = START + replay.durationNanos();
            assertFalse(replay.paintBeforeView(fresh, end - 1, revision));
            assertFalse(replay.paintBeforeView(canvas, end, revision));
            assertFalse(new StudioReveal(draw, START).paintBeforeView(canvas, end - 1, revision));
            assertTrue(new StudioReveal(draw, START, true).paintBeforeView(canvas, end - 1, revision));
        } finally {
            canvas.g.dispose();
            fresh.g.dispose();
        }
    }

    private static int bilinearHash(StudioCanvas canvas, StudioReveal reveal, int ms, Rectangle region) {
        canvas.g = canvas.frame.createGraphics();
        try {
            canvas.g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            canvas.g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            canvas.g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            reveal.paint(canvas, START + ms * 1_000_000L);
            return Arrays.hashCode(canvas.frame.getRGB(region.x, region.y, region.width, region.height,
                    null, 0, region.width));
        } finally {
            canvas.g.dispose();
        }
    }

    @Test
    void reducedMotionChangesOnlyAtRealRowBoundariesAndKeepsTheOriginalTimeline() {
        for (int count : List.of(0, 1, 5, 6, 10, 12, 30, 94, 100)) {
            var draw = batch(count);
            var quiet = new StudioReveal(draw, START, true);
            long duration = new StudioReveal(draw, START).durationNanos();
            assertEquals(duration, quiet.durationNanos());
            int changes = 0;
            for (long elapsed = 0; elapsed < duration; elapsed += 1_000_000) {
                if (quiet.redraw(START + elapsed)) changes++;
            }
            // One static reverse for every group, then one frame per occupied row.
            assertEquals(Math.ceilDiv(count, 10) + Math.ceilDiv(count, 5), changes);
            assertFalse(quiet.active(START + duration));
            assertFalse(quiet.redraw(START + duration));
        }
    }

    @Test
    void reducedMotionNeverMovesWaitingCardsOrLeaksAGoldCueBeforeItsRowSettles() throws IOException {
        var canvas = new StudioCanvas();
        var draw = batch(100);
        var quiet = new StudioReveal(draw, START, true);
        var full = new Rectangle(0, 0, 1440, 900);
        var top = new Rectangle(90, 150, 1260, 295);
        var bottom = new Rectangle(90, 455, 1260, 295);
        var settled = new Rectangle(90, 150, 1260, 710);
        assertEquals(paintHash(canvas, quiet, 0, full), paintHash(canvas, quiet, 2593, full));
        assertNotEquals(paintHash(canvas, quiet, 2593, top), paintHash(canvas, quiet, 2594, top));
        assertEquals(paintHash(canvas, quiet, 2593, bottom), paintHash(canvas, quiet, 3223, bottom));
        assertNotEquals(paintHash(canvas, quiet, 3223, bottom), paintHash(canvas, quiet, 3224, bottom));
        assertFalse(quiet.firstGolden(START + 2_593_999_999L));
        assertTrue(quiet.firstGolden(START + 2_594_000_000L));
        assertFalse(quiet.firstGolden(START + 3_224_000_000L));
        assertEquals(paintHash(canvas, draw, 5100, settled), paintHash(canvas, quiet, 3224, settled));
        assertEquals(paintHash(canvas, quiet, 3224, full), paintHash(canvas, quiet, 5649, full));
        assertEquals(paintHash(canvas, quiet, 5650, full), paintHash(canvas, quiet, 6693, full));
        assertEquals(paintHash(canvas, draw, 41800, settled), paintHash(canvas, quiet, 42799, settled));
        assertEquals(1, canvas.controls.size());
        assertEquals("reveal_skip", canvas.controls.getFirst().id());
        assertFalse(new StudioReveal(batch(3), START, true).firstGolden(START + 5_000_000_000L));
    }

    @Test
    void noFutureGoldCanAffectEarlierGroupFramesBadgesOrCues() throws IOException {
        var canvas = new StudioCanvas();
        var cards = new ArrayList<Card>();
        for (int i = 0; i < 100; i++) cards.add(new Card("t" + i, "选题 " + i, "问题", FIELD, "来源", "B",
                false, false, "", "", "", "", "batch"));
        var plain = new Batch("batch", 100, "数学", "2026-01-01", 100, cards, List.of(), "", Map.of(), Map.of());
        cards.set(99, new Card("t99", "最后一张", "问题", FIELD, "来源", "A",
                false, false, "", "", "", "", "batch"));
        var rare = new Batch("batch", 100, "数学", "2026-01-01", 100, cards, List.of(), "", Map.of(), Map.of());
        var full = new Rectangle(0, 0, 1440, 900);
        var top = new Rectangle(470, 105, 500, 40);
        assertEquals(paintHash(canvas, plain, 5100, full), paintHash(canvas, rare, 5100, full));
        assertEquals(paintHash(canvas, plain, 39583, full), paintHash(canvas, rare, 39583, full));
        assertEquals(paintHash(canvas, plain, 40123, top), paintHash(canvas, rare, 40123, top));
        assertNotEquals(paintHash(canvas, plain, 40124, top), paintHash(canvas, rare, 40124, top));
        var reveal = new StudioReveal(rare, START);
        long last = START + 40_124_000_000L;
        assertFalse(reveal.firstGolden(last - 1));
        assertTrue(reveal.firstGolden(last));
        assertFalse(reveal.firstGolden(last + 1));
    }

    @Test
    void openingHidesThePoolCompletelyAndLongTitlesShowTheirLastLine() throws IOException {
        var canvas = new StudioCanvas();
        var draw = batch(10);
        var whole = new Rectangle(0, 0, 1440, 900);
        int opening = paintHash(canvas, draw, 0, whole);
        canvas.g = canvas.frame.createGraphics();
        try {
            canvas.g.setColor(Color.MAGENTA);
            canvas.g.fillRect(0, 0, 1440, 900);
            new StudioReveal(draw, START).paint(canvas, START);
            assertEquals(opening, Arrays.hashCode(canvas.frame.getRGB(0, 0, 1440, 900, null, 0, 1440)));
        } finally {
            canvas.g.dispose();
        }
        var cards = new ArrayList<>(draw.cards());
        String title = "公平集券机制的任意概率反转与指定胜负次序及其离散";
        int[] hashes = new int[2];
        for (int i = 0; i < 2; i++) {
            cards.set(0, new Card("c0", title + (i == 0 ? "结构" : "边界"), "问题", FIELD, "来源", "B",
                    false, false, "", "", "", "", "batch"));
            var changed = new Batch("batch", 10, "数学", "2026-01-01", 10, cards, List.of(), "", Map.of(), Map.of());
            hashes[i] = paintHash(canvas, changed, 5100, new Rectangle(104, 158, 224, 278));
        }
        assertNotEquals(hashes[0], hashes[1]);
    }

    private static FontMetrics metrics() {
        var g = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB).createGraphics();
        try {
            return g.getFontMetrics(new Font(Font.MONOSPACED, Font.PLAIN, 18));
        } finally {
            g.dispose();
        }
    }

    @Test
    void keepsWordsWholeEvenWhenOnlyTheBeginningOfSparseFits() {
        var font = metrics();
        int width = font.stringWidth("Clique Cover of Sp");
        var title = StudioReveal.wrap("Clique Cover of Sparse Graphs", font, width, 2);
        assertEquals(List.of("Clique Cover of", "Sparse Graphs"), title.lines());
        assertFalse(title.splitWord());
        assertFalse(title.truncated());
        var mixed = StudioReveal.wrap("图论中Sparse Graphs与Clique Cover", font, font.stringWidth("Sparse  "), 8);
        assertFalse(mixed.truncated());
        assertFalse(mixed.splitWord());
        for (String word : List.of("Sparse", "Graphs", "Clique", "Cover")) {
            assertTrue(mixed.lines().stream().anyMatch(line -> line.contains(word)), mixed.lines().toString());
        }
        assertEquals("图论中SparseGraphs与CliqueCover", String.join("", mixed.lines()).replace(" ", ""));
    }

    @Test
    void limitsWideCharactersAndEllipsisToThePrintedCard() {
        var font = metrics();
        for (String title : List.of("组合数学中的无空格中文", "ＡＢＣＤ", "W", "𠀀", "e\u0301", "👩‍🔬")) {
            int width = font.stringWidth(title + title + title);
            var result = StudioReveal.wrap(title.repeat(20), font, width, 3);
            assertTrue(result.truncated());
            assertTrue(result.lines().getLast().endsWith("…"));
            assertTrue(result.lines().size() <= 3);
            for (String line : result.lines()) {
                assertTrue(font.stringWidth(line) <= width, line);
                assertTrue(line.codePoints().noneMatch(cp -> cp >= 0xd800 && cp <= 0xdfff));
                if (title.equals("e\u0301") || title.equals("👩‍🔬")) {
                    assertEquals("", line.replace(title, "").replace("…", ""));
                }
            }
        }
        assertTrue(StudioReveal.wrap(" 跨行 ", font, 0, 1).lines().isEmpty());
        assertFalse(StudioReveal.wrap("  ", font, 100, 3).truncated());
        int ellipsis = font.stringWidth("…");
        var tiny = StudioReveal.wrap("WWWW", font, ellipsis - 1, 1);
        assertTrue(tiny.lines().isEmpty());
        assertTrue(tiny.truncated());
        assertEquals(List.of("…"), StudioReveal.wrap("WWWW", font, ellipsis, 1).lines());
        assertEquals(List.of("Graph…"),
                StudioReveal.wrap("Graph theory", font, font.stringWidth("Graph th"), 1).lines());
    }

    @Test
    void longUnbrokenTokensStillAdvanceAndExactFitsKeepTheirLastLetter() {
        var font = metrics();
        int width = font.stringWidth("ABCDEFGH");
        var complete = StudioReveal.wrap("ABCDEFGHIJKLMNOP", font, width, 2);
        assertEquals(List.of("ABCDEFGH", "IJKLMNOP"), complete.lines());
        assertFalse(complete.truncated());
        assertTrue(complete.splitWord());
        var overflow = StudioReveal.wrap("A".repeat(5000), font, width, 3);
        assertEquals(3, overflow.lines().size());
        assertTrue(overflow.truncated());
        assertTrue(overflow.splitWord());
        assertTrue(overflow.lines().getLast().endsWith("…"));
        assertTrue(overflow.lines().stream().allMatch(line -> font.stringWidth(line) <= width));
    }

    @Test
    void savedRoomPreferenceSelectsTheStaticPresentationWhenTheDeskStartsAReveal(@TempDir Path home)
            throws IOException {
        var profile = home.resolve("profile");
        StudioRoomOptions.save(profile, new StudioRoomOptions().template().replace("减少揭牌动效=关", "减少揭牌动效=开"));
        try (var room = new ResearchSession(home, profile, false)) {
            room.execute("press", JSON.createObjectNode().put("id", "pool"));
            long before = System.nanoTime();
            room.showBatch(batch(10));
            long end = System.nanoTime() + room.reveal.durationNanos();
            int changes = 0;
            for (long at = before; at < end; at += 25_000_000) {
                if (room.reveal.redraw(at)) changes++;
            }
            assertEquals(3, changes);
            room.execute("ui_key", JSON.createObjectNode().put("key", "ESCAPE"));
            assertFalse(room.state().path("revealing").asBoolean());
            assertTrue(room.options.reduceRevealMotion());
        }
    }

    @Test
    void skippingKeepsSavedTopicsAndReportsTheActualCount(@TempDir Path home) throws IOException {
        try (var s = new ResearchSession(home, home.resolve("profile"), false)) {
            s.execute("press", JSON.createObjectNode().put("id", "pool"));
            s.execute("add_topic", JSON.createObjectNode().put("title", "Tree paths").put("question", "Count paths"));
            var saved = s.notebook.topics().cards();
            var draw = new Batch("batch", 10, "数学", "2026-01-01", saved.size(), saved, List.of(), "", Map.of(), Map.of());
            for (String action : List.of("SPACE", "ESCAPE", "reveal_skip")) {
                s.showBatch(draw);
                s.tick();
                assertTrue(s.reveal != null);
                if (action.equals("reveal_skip")) s.execute("press", JSON.createObjectNode().put("id", action));
                else s.execute("ui_key", JSON.createObjectNode().put("key", action));
                assertTrue(s.reveal == null);
                assertEquals(ResearchSession.Screen.POOL, s.screen);
                assertEquals("实际收录 1 张。", s.message);
                assertEquals(saved, s.notebook.topics().cards());
            }
        }
    }

    private static Batch withFirstCard(String question, String reason, String condition) {
        var cards = new ArrayList<>(batch(10).cards());
        cards.set(0, new Card("first", "试题", question, FIELD, "来源", "D",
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
        return batch(count > 10 ? 100 : 10, count);
    }

    private static Batch batch(int target, int count) {
        List<Card> cards = IntStream.range(0, count).mapToObj(i -> new Card("c" + i, "选题 " + i,
                "问题", FIELD, "来源", List.of("D", "C", "B", "A").get(i % 4),
                i == 4, false, "", "", "", "", "batch")).toList();
        return new Batch("batch", target, "数学", "2026-01-01", count,
                cards, List.of(), "", Map.of(), Map.of());
    }
}
