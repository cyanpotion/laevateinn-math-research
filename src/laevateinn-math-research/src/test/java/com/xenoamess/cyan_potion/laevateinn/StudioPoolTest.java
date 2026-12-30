package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Card;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.awt.Color;
import java.awt.Font;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.font.TextLayout;
import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

class StudioPoolTest {
    @Test void previewWrapsAtWordsEvenWhenOnlyTheNextSpaceOverflows() {
        String first = "How many independent sets does the cube";
        String second = "graph have?";
        assertPreview(first + " g", first + " " + second, first, second);
        assertPreview(first, first + " " + second, first, second);
        assertPreview("在 𝔽 上求 eigen", StudioPool.preview("在 𝔽 上求\r\n eigenvalue"), "在 𝔽 上求", "eigenvalue");
    }

    @Test void previewFallsBackToWholeCharactersForAnOverlongToken() {
        String chunk = "n\u0303".repeat(8);
        assertPreview(chunk, chunk.repeat(3), chunk, chunk, chunk);
    }

    private static void assertPreview(String fits, String text, String... rows) {
        var font = new Font(Font.MONOSPACED, Font.PLAIN, 19);
        var actual = new BufferedImage(1000, 120, BufferedImage.TYPE_INT_ARGB);
        var expected = new BufferedImage(1000, 120, BufferedImage.TYPE_INT_ARGB);
        var preview = actual.createGraphics();
        var reference = expected.createGraphics();
        try {
            preview.setFont(font);
            reference.setColor(Color.BLACK);
            var layout = new TextLayout(StudioCard.styled(font, fits).getIterator(), preview.getFontRenderContext());
            int width = (int) Math.ceil(layout.getAdvance()) + 4;
            StudioPool.excerpt(preview, text, 8, 28, width, 19, 3, Color.BLACK, false);
            for (int row = 0; row < rows.length; row++) {
                reference.drawString(StudioCard.styled(font, rows[row]).getIterator(), 8, 28 + row * 27);
            }
            assertArrayEquals(expected.getRGB(0, 0, 1000, 120, null, 0, 1000),
                    actual.getRGB(0, 0, 1000, 120, null, 0, 1000), text);
        } finally {
            preview.dispose();
            reference.dispose();
        }
    }

    @Test void aTitleWithOneOverflowingCharacterBalancesBothLines() {
        var font = new java.awt.Font("Dialog", java.awt.Font.PLAIN, 25);
        var context = new java.awt.font.FontRenderContext(null, true, true);
        String title = "奇阶 Aztec 钻石单边界缺陷铺砌数的对数凹性";
        var measure = new java.awt.font.TextMeasurer(StudioCard.styled(font, title).getIterator(), context);
        var clusters = java.text.BreakIterator.getCharacterInstance(java.util.Locale.ROOT);
        clusters.setText(title);
        float width = measure.getAdvanceBetween(0, title.length() - 1);
        int cut = StudioPool.titleBreak(title, measure, clusters, title.length() - 1, width);
        assertTrue(cut >= 8 && cut <= title.length() - 6);
        assertTrue(measure.getAdvanceBetween(cut, title.length()) <= width);
    }

    @Test void mixedFontPreviewsStayInTheCardAndShowTheDistinctTitleSuffix(@TempDir Path home) throws Exception {
        try (var s = new ResearchSession(home, home.resolve("profile"), false)) {
            press(s, "pool");
            s.execute("add_topic", JSON.createObjectNode().put("title", "Chess").put("question", "Compare"));
            int[] outside = s.render().getRGB(820, 333, 260, 168, null, 0, 260);
            int[] heading = null;
            for (String suffix : List.of("Part I", "Part II")) {
                s.execute("add_topic", JSON.createObjectNode()
                        .put("title", "Chess " + "♟".repeat(100) + suffix)
                        .put("question", "Compare " + "🌿".repeat(100) + suffix));
                assertArrayEquals(outside, s.render().getRGB(820, 333, 260, 168, null, 0, 260));
                int[] next = s.render().getRGB(320, 332, 492, 72, null, 0, 492);
                if (heading != null) assertFalse(Arrays.equals(heading, next));
                heading = next;
            }
        }
    }

    @Test void similarHeadingsStayDistinctWhenRemovingAndRestoringTheLastCard(@TempDir Path home) throws Exception {
        String common = "A classification of the boundary cases of a family of weighted trees ".repeat(3);
        String one = common + "— Part I";
        String two = common + "— Part II";
        try (var s = new ResearchSession(home, home.resolve("profile"), false)) {
            press(s, "pool");
            s.execute("add_topic", JSON.createObjectNode().put("title", one).put("question", "Case one"));
            s.execute("add_topic", JSON.createObjectNode().put("title", two).put("question", "Case two"));
            int[] heading = s.render().getRGB(320, 332, 492, 72, null, 0, 492);
            press(s, "next");
            assertFalse(Arrays.equals(heading, s.render().getRGB(320, 332, 492, 72, null, 0, 492)));
            assertEquals(one, s.cards.get(s.selected).title());
            assertFalse(visible(s, "next"));
            press(s, "trash");
            assertEquals(two, s.cards.get(s.selected).title());
            assertFalse(visible(s, "previous"));
            assertThrows(IllegalArgumentException.class, () -> s.execute("add_topic",
                    JSON.createObjectNode().put("title", one).put("question", "Another question")));
            press(s, "trash");
            press(s, "trash_view");
            press(s, "next");
            assertEquals(one, s.cards.get(s.selected).title());
            press(s, "restore");
            assertEquals(two, s.cards.get(s.selected).title());
            assertFalse(visible(s, "next"));
            press(s, "trash_view");
            assertEquals(one, s.cards.get(s.selected).title());
            assertEquals("Case one", s.cards.get(s.selected).question());
        }
    }

    @Test void fullCardKeepsParagraphsAndUnbrokenSymbols(@TempDir Path home) throws Exception {
        String question = "First paragraph\n\n\n\n\nSecond paragraph " + "𝔽".repeat(2000);
        String preview = StudioPool.preview(question);
        assertTrue(preview.startsWith("First paragraph Second paragraph "));
        assertTrue(preview.endsWith("𝔽…"));
        assertTrue(preview.length() < 260);
        try (var s = new ResearchSession(home, home.resolve("profile"), false)) {
            press(s, "pool");
            assertTrue(visible(s, "add"));
            assertFalse(visible(s, "start"));
            s.execute("add_topic", JSON.createObjectNode().put("title", "T".repeat(230)).put("question", question));
            assertEquals(question, s.cards.getFirst().question());
            s.execute("ui_click", JSON.createObjectNode().put("x", 193).put("y", 448));
            assertEquals(ResearchSession.Screen.CARD, s.screen);
            assertTrue(visible(s, "card_next"));
            press(s, "card_close");
            assertTrue(visible(s, "start"));
        }
    }

    @Test void frontShowsConditionsAndKeepsManualGlassAfterReview(@TempDir Path home) throws Exception {
        try (var s = new ResearchSession(home, home.resolve("profile"), false)) {
            var canvas = new StudioCanvas();
            s.screen = ResearchSession.Screen.POOL;
            s.cards = List.of(deferred("D", "Check small trees", true));
            canvas.paint(s);
            assertEquals("建议暂缓", StudioPool.status(s.cards.getFirst()));
            assertNotNull(canvas.find("start"));
            assertEquals("card_detail", canvas.hit(535, 365));
            assertEquals("card_detail", canvas.hit(763, 315));
            int[] glass = canvas.frame.getRGB(111, 336, 173, 105, null, 0, 173);
            int[] condition = canvas.frame.getRGB(407, 565, 407, 40, null, 0, 407);

            s.cards = List.of(deferred("冻结", "Search related work", true));
            canvas.paint(s);
            assertNull(canvas.find("start"));
            assertArrayEquals(glass, canvas.frame.getRGB(111, 336, 173, 105, null, 0, 173));
            assertFalse(Arrays.equals(condition, canvas.frame.getRGB(407, 565, 407, 40, null, 0, 407)));

            s.cards = List.of(deferred("D", "Search related work", false));
            canvas.paint(s);
            assertFalse(Arrays.equals(glass, canvas.frame.getRGB(111, 336, 173, 105, null, 0, 173)));
            assertFalse(Arrays.equals(condition, canvas.frame.getRGB(407, 565, 407, 40, null, 0, 407)));
        }
    }

    @Test void thePoolAndReaderShareTheCurrentFaceAndRetainFrozenStatus(@TempDir Path home) throws Exception {
        try (var session = new ResearchSession(home, home.resolve("profile"), false)) {
            var canvas = new StudioCanvas();
            var reference = new StudioCanvas();
            session.cardSkin = StudioCardSkin.PLAN;
            for (String badge : List.of("A", "B", "C", "D", "X", "冻结")) {
                boolean manual = badge.equals("X");
                var card = deferred(manual ? "A" : badge, "核对条件", manual);
                session.cards = List.of(card);
                session.screen = ResearchSession.Screen.POOL;
                canvas.paint(session);
                assertEquals(!badge.equals("冻结"), canvas.find("start") != null);
                assertArt(canvas, reference, session.cardSkin, card, false);
                session.screen = ResearchSession.Screen.CARD;
                canvas.paint(session);
                assertArt(canvas, reference, session.cardSkin, card, true);
                assertEquals(badge, card.badge());
            }
        }
    }

    @Test void allSkinsApplyToEmptyPoolsTrashAndDetailsWithoutMovingTheToolbar(@TempDir Path home) throws Exception {
        try (var s = new ResearchSession(home, home.resolve("profile"), false)) {
            var canvas = new StudioCanvas();
            var reference = new StudioCanvas();
            var backs = new HashSet<Integer>();
            var faces = new HashSet<Integer>();
            var card = new Card("id", "Trees", "Which trees?", "", "", "B", false, true, "", "", "", "", "review");
            for (var skin : StudioCardSkin.values()) {
                s.screen = ResearchSession.Screen.POOL;
                s.cardSkin = skin;
                s.trash = false;
                s.cards = List.of();
                canvas.paint(s);
                var entry = canvas.find("card_skins");
                assertFalse(entry.nativeOnly());
                var hit = new Rectangle(entry.x(), entry.y(), entry.w(), entry.h());
                assertEquals("card_skins", canvas.hit((int) hit.getCenterX(), (int) hit.getCenterY()));
                for (var other : canvas.controls) {
                    if (other != entry) assertFalse(hit.intersects(other.x(), other.y(), other.w(), other.h()));
                }
                assertTrue(backs.add(assertArt(canvas, reference, skin, null, false)), skin.name());
                s.trash = true;
                canvas.paint(s);
                assertArt(canvas, reference, skin, null, false);
                s.cards = List.of(card);
                canvas.paint(s);
                assertTrue(faces.add(assertArt(canvas, reference, skin, card, false)), skin.name());
                assertEquals("card_detail", canvas.hit(193, 448));
                assertNotNull(canvas.find("restore"));
                assertNull(canvas.find("start"));
                s.screen = ResearchSession.Screen.CARD;
                canvas.paint(s);
                assertArt(canvas, reference, skin, card, true);
                assertNull(canvas.find("start"));
            }
            assertEquals(10, faces.size());
            assertEquals(10, backs.size());
        }
    }

    // The top card must be undistorted and uncovered by either of the two layers behind it.
    private static int assertArt(StudioCanvas canvas, StudioCanvas reference, StudioCardSkin skin,
                                 Card card, boolean detail) {
        int cx = detail ? 193 : 198, cy = detail ? 349 : 448;
        double scale = detail ? 1 : .875;
        reference.g = reference.frame.createGraphics();
        try {
            var g = reference.g;
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            g.translate(cx, cy);
            g.scale(scale, scale);
            g.translate(-112, -139);
            if (card == null) StudioCardArt.back(reference, skin, 0, 0);
            else StudioCardArt.face(reference, skin, card, 0, 0);
        } finally {
            reference.g.dispose();
        }
        int[] actual = canvas.frame.getRGB(cx - 65, cy - 65, 130, 165, null, 0, 130);
        assertArrayEquals(reference.frame.getRGB(cx - 65, cy - 65, 130, 165, null, 0, 130), actual, skin.name());
        return Arrays.hashCode(actual);
    }

    private static Card deferred(String grade, String condition, boolean manual) {
        return new Card("id", "Trees", "Which trees?", "", "", grade, manual, false, "",
                "", "Possible overlap", condition, "review");
    }

    @Test void reusableOnlyUntilTrashedFrozenOrLinked(@TempDir Path home) throws Exception {
        var frozen = new Card("id", "Title", "Question", "", "", "冻结", true, false, "", "", "", "", "");
        assertEquals("暂缓开题", StudioPool.status(frozen));
        try (var s = new ResearchSession(home, home.resolve("profile"), false)) {
            press(s, "pool");
            s.execute("add_topic", JSON.createObjectNode().put("title", "Trees").put("question", "Count leaves."));
            assertEquals("可复用", StudioPool.status(s.cards.getFirst()));
            press(s, "trash");
            assertFalse(visible(s, "start"));
            press(s, "trash_view");
            assertEquals("已丢弃", StudioPool.status(s.cards.getFirst()));
            assertFalse(visible(s, "start"));
            press(s, "restore");
            assertFalse(visible(s, "restore"));
            press(s, "trash_view");
            press(s, "start");
            String original = s.paper.id();
            press(s, "pool");
            press(s, "deck_row_0");
            assertEquals("已开题", StudioPool.status(s.cards.getFirst()));
            assertFalse(visible(s, "trash"));
            press(s, "start");
            assertEquals(original, s.paper.id());
            assertEquals(1, s.state().get("papers").asInt());
        }
    }

    private static void press(ResearchSession session, String id) {
        session.execute("press", JSON.createObjectNode().put("id", id));
    }

    private static boolean visible(ResearchSession session, String id) {
        for (var control : session.state().get("controls")) if (id.equals(control.get("id").asText())) return true;
        return false;
    }
}
