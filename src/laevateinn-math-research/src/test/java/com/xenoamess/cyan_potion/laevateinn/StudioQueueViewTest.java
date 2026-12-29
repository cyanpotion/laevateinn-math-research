package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.StudioQueueView.Page;
import com.xenoamess.cyan_potion.laevateinn.StudioQueueView.Row;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Card;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.awt.Rectangle;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

final class StudioQueueViewTest {
    @Test void poolOnlyOffersEligibleCardsEvenWhenFiltering(@TempDir Path home) throws Exception {
        try (var s = new ResearchSession(home, home.resolve("player"), false)) {
            var c = new StudioCanvas();
            s.screen = ResearchSession.Screen.POOL;
            s.topicFilter = StudioTopicFilter.parse("关键词=Trees");
            s.poolTotal = 9999;
            c.paint(s);
            assertNotNull(c.find("queue_open"));
            assertNull(c.find("queue_add"));
            for (var state : List.of("A", "D", "冻结", "已开题", "已丢弃")) {
                s.trash = state.equals("已丢弃");
                boolean linked = state.equals("已开题");
                s.cards = List.of(new Card("id", "Trees", "Question", "", "", linked || s.trash ? "A" : state,
                        false, s.trash, linked ? "p" : "", "", "", "", "batch"));
                c.paint(s);
                assertEquals(!s.trash, c.find("queue_open") != null);
                assertEquals(state.equals("A") || state.equals("D"), c.find("queue_add") != null);
                assertNotNull(c.find("clear_topic_filter"));
                for (var control : c.controls) {
                    if (control.id().startsWith("queue_")) check(c, control.id(), false);
                }
            }
        }
    }

    @Test void anEnqueuedCardOffersTheQueueInsteadOfDuplicateEnrollment(@TempDir Path home) throws Exception {
        try (var s = new ResearchSession(home, home.resolve("player"), false)) {
            var c = new StudioCanvas();
            s.screen = ResearchSession.Screen.POOL;
            s.notebook.topics().add("Trees", "Which trees?");
            s.refreshQueueCards();
            c.paint(s);
            assertNotNull(c.find("queue_add"));
            s.queue.act("queue_add");
            c.paint(s);
            assertNull(c.find("queue_add"));
            assertNotNull(c.find("queue_open"));
            s.queue.act("queue_open");
            c.paint(s);
            assertNull(c.find("queue_open"));
            assertNull(c.find("card_detail"));
            assertNull(c.find("queue_add_all"));
            assertNotNull(c.find("queue_back"));
            assertNotNull(c.find("queue_start"));
        }
    }

    @Test void anEmptyPageAllowsReturningRefreshingAndAddingOnlyAvailableSelections() throws Exception {
        var c = new StudioCanvas();
        for (boolean available : List.of(false, true)) {
            draw(c, new Page(List.of(), 0, 0, 64, false, available, false));
            assertEquals(available, c.find("queue_add_all") != null);
            for (String absent : List.of("queue_prev", "queue_next", "queue_edit", "queue_start", "queue_pause")) {
                assertNull(c.find(absent), absent);
            }
        }
    }

    @Test void fiveRowPagesUseLocalLinksAndKeepPaperAccessDuringHighConcurrency() throws Exception {
        var c = new StudioCanvas();
        var rows = new ArrayList<Row>();
        for (int i = 0; i < 11; i++) {
            rows.add(new Row("Trees " + i, "X", 70, "本机待核对", i == 6 || i == 9 || i == 10));
        }
        var page = new Page(rows, 1, 0, 64, false, true, true);
        rows.clear();
        draw(c, page);
        assertNotNull(c.find("queue_prev"));
        assertNotNull(c.find("queue_next"));
        assertNotNull(c.find("queue_start"));
        assertNotNull(c.find("queue_edit"));
        assertNotNull(c.find("queue_add_all"));
        assertNull(c.find("queue_pause"));
        assertEquals(List.of("queue_paper_1", "queue_paper_4"), papers(c));

        draw(c, new Page(page.rows(), 1, 64, 8, true, true, true));
        assertNotNull(c.find("queue_pause"));
        assertEquals(List.of("queue_paper_1", "queue_paper_4"), papers(c));
        for (String absent : List.of("queue_add_all", "queue_edit", "queue_start")) assertNull(c.find(absent));
        int[] load = c.frame.getRGB(103, 177, 390, 38, null, 0, 390);
        draw(c, new Page(page.rows(), 1, 63, 8, true, false, false));
        assertFalse(Arrays.equals(load, c.frame.getRGB(103, 177, 390, 38, null, 0, 390)));

        draw(c, new Page(page.rows(), 2, 0, 8, false, false, false));
        assertEquals(List.of("queue_paper_0"), papers(c));
        assertNotNull(c.find("queue_prev"));
        assertNull(c.find("queue_next"));
        assertNull(c.find("queue_start"));
    }

    @Test void longMixedTitlesKeepDistinctEndingsAndStayClearOfPaperButtons() throws Exception {
        var c = new StudioCanvas();
        for (String title : List.of("A classification ".repeat(21), "♟𝔽".repeat(600))) {
            int[] first = null;
            int[] button = null;
            for (String suffix : List.of("Case I", "Case II")) {
                var item = new Row(title + suffix, "B", 100, "正在研究".repeat(200), true);
                draw(c, new Page(List.of(item), 0, 1, 64, true, false, false));
                int[] heading = c.frame.getRGB(164, 236, 519, 32, null, 0, 519);
                int[] right = c.frame.getRGB(686, 236, 149, 68, null, 0, 149);
                if (first != null) {
                    assertFalse(Arrays.equals(first, heading));
                    assertArrayEquals(button, right);
                }
                first = heading;
                button = right;
            }
        }
    }

    @Test void unlimitedParallelismShowsTheRunningCountWithoutANegativeCapacity() throws Exception {
        var canvas = new StudioCanvas();
        var page = new Page(List.of(new Row("Trees", "A", 70, "等待开题", false)), 0, 101, -1, true, false, false);
        assertEquals("研究室并行 101 篇   ·   并行篇数不限", page.load());
        draw(canvas, page);
        assertNotNull(canvas.find("queue_pause"));
        var bounded = new Page(page.rows(), 0, 4, 12, false, true, true);
        assertEquals("研究室并行 4 篇   ·   上限 12 篇", bounded.load());
        draw(canvas, bounded);
        assertNotNull(canvas.find("queue_add_all"));
    }

    private static List<String> papers(StudioCanvas c) {
        return c.controls.stream().map(StudioCanvas.Control::id).filter(id -> id.startsWith("queue_paper_")).toList();
    }

    private static void draw(StudioCanvas c, Page page) {
        c.controls.clear();
        c.g = c.frame.createGraphics();
        try {
            c.g.clearRect(0, 0, c.frame.getWidth(), c.frame.getHeight());
            StudioQueueView.paint(c, page);
        } finally {
            c.g.dispose();
        }
        assertNotNull(c.find("queue_refresh"));
        assertNotNull(c.find("queue_back"));
        for (var button : c.controls) {
            check(c, button.id(), button.id().equals("queue_edit") || button.id().equals("queue_start"));
        }
    }

    private static void check(StudioCanvas c, String id, boolean nativeOnly) {
        var button = c.find(id);
        assertEquals(nativeOnly, button.nativeOnly(), id);
        var area = new Rectangle(button.x(), button.y(), button.w(), button.h());
        assertTrue(new Rectangle(42, 98, 838, 638).contains(area));
        assertEquals(id, c.hit((int) area.getCenterX(), (int) area.getCenterY()));
        for (var other : c.controls) {
            if (other != button) assertFalse(area.intersects(other.x(), other.y(), other.w(), other.h()), other.id());
        }
    }
}
