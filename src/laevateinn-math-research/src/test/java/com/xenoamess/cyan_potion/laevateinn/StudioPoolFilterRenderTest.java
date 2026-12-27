package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Card;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.awt.Rectangle;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

final class StudioPoolFilterRenderTest {
    @Test void emptyViewsKeepTheirControlsAndDistinguishNoMatchesFromNoCards(@TempDir Path home) throws Exception {
        try (var s = new ResearchSession(home, home.resolve("player"), false)) {
            var c = new StudioCanvas();
            s.screen = ResearchSession.Screen.POOL;
            for (boolean trash : List.of(false, true)) {
                s.trash = trash;
                s.poolTotal = 0;
                s.topicFilter = StudioTopicFilter.ALL;
                c.paint(s);
                assertFilterControls(c, false);
                int[] empty = heading(c);

                s.topicFilter = StudioTopicFilter.parse("关键词=Trees");
                c.paint(s);
                assertFilterControls(c, true);
                assertArrayEquals(empty, heading(c));
                int[] zero = counts(c);

                s.poolTotal = 29;
                c.paint(s);
                assertFilterControls(c, true);
                assertFalse(Arrays.equals(zero, counts(c)));
                assertFalse(Arrays.equals(empty, heading(c)));
                for (String id : List.of("card_detail", "start", "previous", "next", "restore", "trash")) {
                    assertNull(c.find(id), id);
                }
            }
        }
    }

    @Test void filteredCountsDoNotDisplaceTheCardOrBlockPagingAndActions(@TempDir Path home) throws Exception {
        try (var s = new ResearchSession(home, home.resolve("player"), false)) {
            var c = new StudioCanvas();
            s.screen = ResearchSession.Screen.POOL;
            s.topicFilter = StudioTopicFilter.parse("关键词=Trees");
            s.selected = 1;
            for (boolean trash : List.of(false, true)) {
                s.trash = trash;
                s.poolTotal = 20;
                s.cards = List.of(card("a", trash), card("b", trash), card("c", trash));
                c.paint(s);
                assertFilterControls(c, true);
                for (String id : List.of("previous", "next", "card_detail", trash ? "restore" : "start")) {
                    assertNotNull(c.find(id), id);
                }
                assertEquals("card_detail", c.hit(193, 448));
                assertEquals(trash ? "restore" : "start", c.hit(721, 668));
                int[] three = counts(c);
                int[] title = heading(c);
                s.cards = s.cards.subList(0, 2);
                c.paint(s);
                assertFalse(Arrays.equals(three, counts(c)));
                assertArrayEquals(title, heading(c));
                assertNull(c.find("next"));

                s.progress = "正在整理选题";
                c.paint(s);
                assertFilterControls(c, true);
                assertNull(c.find("draw_10"));
                assertNull(c.find("reveal_replay"));
                s.progress = "";
            }
        }
    }

    private static Card card(String id, boolean trash) {
        return new Card(id, "Trees " + id, "Which trees?", "", "", "A", false, trash, "", "", "", "", "batch");
    }

    private static int[] counts(StudioCanvas c) {
        return c.frame.getRGB(87, 159, 515, 34, null, 0, 515);
    }

    private static int[] heading(StudioCanvas c) {
        return c.frame.getRGB(320, 332, 492, 72, null, 0, 492);
    }

    private static void assertFilterControls(StudioCanvas c, boolean active) {
        assertNotNull(c.find("trash_view"));
        assertTrue(c.find("topic_filter").nativeOnly());
        assertEquals(active, c.find("clear_topic_filter") != null);
        if (active) assertFalse(c.find("clear_topic_filter").nativeOnly());
        for (String id : List.of("topic_filter", "clear_topic_filter")) {
            var control = c.find(id);
            if (control == null) continue;
            var bounds = new Rectangle(control.x(), control.y(), control.w(), control.h());
            assertTrue(new Rectangle(87, 110, 748, 90).contains(bounds));
            assertEquals(id, c.hit(control.x() + control.w() / 2, control.y() + control.h() / 2));
            for (var other : c.controls) {
                if (other != control) assertFalse(bounds.intersects(other.x(), other.y(), other.w(), other.h()), other.id());
            }
        }
    }
}
