package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Card;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.awt.Rectangle;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StudioCardTest {
    @Test
    void finalConditionRemainsReadableAfterAnExactPageBreak() throws IOException {
        var c = new StudioCanvas();
        assertEquals(1, paint(c, card("正文\r\n".repeat(7) + "末行", "证据", "条件"), 0));
        assertEquals(1, c.controls.size());
        assertEquals("card_close", c.controls.getFirst().id());

        String question = "正文\r\n".repeat(8) + "末行";
        var card = card(question, "证据", "原条件");
        assertEquals(2, paint(c, card, -1));
        assertNull(c.find("card_prev"));
        assertFalse(c.find("card_next").nativeOnly());
        assertEquals(2, paint(c, card, Integer.MAX_VALUE));
        assertNull(c.find("card_next"));
        assertFalse(c.find("card_prev").nativeOnly());

        int[] before = c.frame.getRGB(506, 130, 840, 38, null, 0, 840);
        paint(c, card(question, "证据", "重新查证第 5 个引理"), 1);
        assertFalse(Arrays.equals(before, c.frame.getRGB(506, 130, 840, 38, null, 0, 840)));
    }

    @Test
    void unbrokenUrlsAndMultilingualEvidenceHaveInteriorPages() throws IOException {
        var c = new StudioCanvas();
        var card = card("𝔽 上的曲线\n\n问题二", "https://example.org/" + "abc123".repeat(900), "请核对全文");
        int pages = paint(c, card, 1);
        assertTrue(pages > 2);
        assertEquals(3, c.controls.size());
        assertEquals(pages, paint(c, card, pages - 1));
        assertNull(c.find("card_next"));
    }

    @Test
    void profileSettingsAndCardDetailsUseSeparateHitTargets(@TempDir Path home) throws IOException {
        try (var session = new ResearchSession(home, home.resolve("profile"), false)) {
            var c = new StudioCanvas();
            session.screen = ResearchSession.Screen.POOL;
            c.paint(session);
            assertTrue(c.find("weights").nativeOnly());
            assertNull(c.find("card_detail"));
            session.cards = List.of(card("问题", "证据", "条件"));
            c.paint(session);
            assertFalse(c.find("card_detail").nativeOnly());
            checkBounds(c, new Rectangle(0, 0, 1440, 900));
            session.trash = true;
            c.paint(session);
            assertFalse(c.find("card_detail").nativeOnly());
            assertNull(c.find("weights"));
            assertNull(c.find("start"));
        }
    }

    private static Card card(String question, String evidence, String condition) {
        return new Card("one", "题名", question, "图论", "手录", "B", true, false, "",
                evidence, "复评", condition, "");
    }

    private static int paint(StudioCanvas c, Card card, int page) {
        c.controls.clear();
        c.g = c.frame.createGraphics();
        try {
            c.g.clearRect(0, 0, 1440, 900);
            int pages = StudioCard.paint(c, card, page);
            assertTrue(c.controls.stream().noneMatch(StudioCanvas.Control::nativeOnly));
            checkBounds(c, new Rectangle(48, 100, 1344, 638));
            return pages;
        } finally {
            c.g.dispose();
        }
    }

    private static void checkBounds(StudioCanvas c, Rectangle bounds) {
        for (var button : c.controls) {
            var box = new Rectangle(button.x(), button.y(), button.w(), button.h());
            assertTrue(bounds.contains(box));
            for (var other : c.controls) {
                if (button != other) assertFalse(box.intersects(other.x(), other.y(), other.w(), other.h()));
            }
        }
    }
}
