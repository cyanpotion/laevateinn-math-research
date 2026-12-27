package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Card;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.awt.Color;
import java.awt.Rectangle;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

class StudioPoolTest {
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
            int[] glass = canvas.frame.getRGB(100, 310, 190, 275, null, 0, 190);
            int[] condition = canvas.frame.getRGB(407, 565, 407, 40, null, 0, 407);

            s.cards = List.of(deferred("冻结", "Search related work", true));
            canvas.paint(s);
            assertNull(canvas.find("start"));
            assertArrayEquals(glass, canvas.frame.getRGB(100, 310, 190, 275, null, 0, 190));
            assertFalse(Arrays.equals(condition, canvas.frame.getRGB(407, 565, 407, 40, null, 0, 407)));

            s.cards = List.of(deferred("D", "Search related work", false));
            canvas.paint(s);
            assertFalse(Arrays.equals(glass, canvas.frame.getRGB(100, 310, 190, 275, null, 0, 190)));
            assertFalse(Arrays.equals(condition, canvas.frame.getRGB(407, 565, 407, 40, null, 0, 407)));
        }
    }

    @Test void thePoolAndReaderUseTheSameCenteredMarkAndRetainFrozenStatus(@TempDir Path home) throws Exception {
        try (var session = new ResearchSession(home, home.resolve("profile"), false)) {
            var canvas = new StudioCanvas();
            for (String badge : List.of("A", "B", "C", "D", "X", "冻结")) {
                boolean manual = badge.equals("X");
                var card = deferred(manual ? "A" : badge, "核对条件", manual);
                session.cards = List.of(card);
                session.screen = ResearchSession.Screen.POOL;
                canvas.paint(session);
                assertEquals(!badge.equals("冻结"), canvas.find("start") != null);
                int[] front = canvas.frame.getRGB(193 - 23, 448 - 22, 47, 45, null, 0, 47);
                var strokes = new Rectangle(0, 0, -1, -1);
                int foil = new Color(0xF8E3AA).getRGB();
                for (int i = 0; i < front.length; i++) {
                    if (front[i] == foil) strokes.add(i % 47 - 23, i / 47 - 22);
                }
                assertFalse(strokes.isEmpty(), badge);
                assertEquals(0, strokes.getCenterX(), 3, badge);
                assertEquals(0, strokes.getCenterY(), 3, badge);
                session.screen = ResearchSession.Screen.CARD;
                canvas.paint(session);
                assertArrayEquals(front, canvas.frame.getRGB(193 - 23, 349 - 22, 47, 45, null, 0, 47), badge);
                assertEquals(badge, card.badge());
            }
        }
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
