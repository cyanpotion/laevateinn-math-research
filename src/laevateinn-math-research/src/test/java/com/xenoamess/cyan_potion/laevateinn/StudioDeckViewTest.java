package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Batch;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Card;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Inventory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.awt.Rectangle;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

final class StudioDeckViewTest {
    private final StudioDeck deck = new StudioDeck();
    private StudioCanvas canvas;

    @BeforeEach void open() throws IOException {
        canvas = new StudioCanvas();
        canvas.g = canvas.frame.createGraphics();
        canvas.g.setBackground(new Color(0, true));
    }

    @AfterEach void close() { canvas.g.dispose(); }

    @Test void sixRowsShareThePaperWithTabsAndOnlyAvailablePagingActions() {
        var cards = IntStream.range(0, 13).mapToObj(i -> card("题目 " + i, "A", false)).toList();
        deck.open(new Inventory(cards, List.of()), "", StudioTopicFilter.ALL);
        for (int page = 0; page < 3; page++) {
            draw(StudioCardSkin.CAMPUS);
            assertEquals(page > 0, canvas.find("deck_prev") != null);
            assertEquals(page < 2, canvas.find("deck_next") != null);
            int count = page == 2 ? 1 : 6;
            for (int i = 0; i < count; i++) {
                var row = canvas.find("deck_row_" + i);
                assertNotNull(row);
                assertEquals(row.id(), canvas.hit(row.x() + 10, row.y() + row.h() / 2));
                assertEquals(row.id(), canvas.hit(row.x() + row.w() - 12, row.y() + row.h() / 2));
            }
            assertNull(canvas.find("deck_row_" + count));
            deck.move(1);
        }
    }

    @Test void activeDrawAndPendingRevealLeaveAllSixFilteredEntriesAndBothPageButtonsReachable() {
        var cards = IntStream.range(0, 13).mapToObj(i -> card("三角形 " + i, "B", false)).toList();
        deck.open(new Inventory(cards, List.of()), "", StudioTopicFilter.parse("关键词=三角形"));
        deck.move(1);
        draw(StudioCardSkin.CAMPUS);
        var first = canvas.find("deck_row_0");
        var last = canvas.find("deck_row_5");
        assertNotNull(first);
        assertNotNull(last);
        for (var label : List.of("查看抽卡", "查看进度", "查看结果", "")) {
            draw(StudioCardSkin.CAMPUS, false, label);
            assertEquals(first, canvas.find("deck_row_0"));
            assertEquals(last, canvas.find("deck_row_5"));
            assertNotNull(canvas.find("deck_prev"));
            assertNotNull(canvas.find("deck_next"));
            assertNotNull(canvas.find("deck_clear"));
            assertTrue(canvas.find("add").y() < first.y());
            assertTrue(canvas.find("queue_open").y() >= last.y() + last.h());
        }
    }

    @Test void emptyCatalogueEmptySectionAndEmptySearchHaveDistinctGuidanceAndNoStaleRows() {
        deck.open(new Inventory(List.of(), List.of()), "", StudioTopicFilter.ALL);
        draw(StudioCardSkin.CAMPUS);
        var empty = body();
        open(card("二分图", "A", false));
        deck.select(StudioDeck.Tab.TRASH);
        draw(StudioCardSkin.CAMPUS);
        var section = body();
        assertFalse(Arrays.equals(empty, section));
        assertNull(canvas.find("deck_row_0"));
        deck.select(StudioDeck.Tab.ALL);
        deck.filter(StudioTopicFilter.parse("关键词=二分图"));
        draw(StudioCardSkin.CAMPUS);
        assertNotNull(canvas.find("deck_row_0"));
        deck.filter(StudioTopicFilter.parse("关键词=三角形"));
        draw(StudioCardSkin.CAMPUS);
        assertNull(canvas.find("deck_row_0"));
        assertNull(canvas.find("deck_next"));
        assertNull(canvas.find("deck_prev"));
        assertFalse(Arrays.equals(empty, body()));
        assertFalse(Arrays.equals(section, body()));
    }

    @Test void onlyLegacyPendingCardsNeedATabAndFilteringDoesNotHideIt() {
        var pending = card("二分图", "待核", false);
        var batch = new Batch("draw", 1, "", "", 0, List.of(), List.of(), "",
                Map.of(), Map.of(), List.of(pending));
        deck.open(new Inventory(List.of(), List.of(batch)), "", StudioTopicFilter.ALL);
        deck.select(StudioDeck.Tab.PENDING);
        draw(StudioCardSkin.CAMPUS);
        assertEquals(pending, deck.rows().getFirst().card());
        assertNotNull(canvas.find("deck_tab_pending"));
        deck.filter(StudioTopicFilter.parse("关键词=三角形"));
        draw(StudioCardSkin.CAMPUS);
        assertTrue(deck.rows().isEmpty());
        assertNotNull(canvas.find("deck_tab_pending"));
        deck.refresh(new Inventory(List.of(), List.of()));
        draw(StudioCardSkin.CAMPUS);
        assertNull(canvas.find("deck_tab_pending"));
        assertEquals(StudioDeck.Tab.ALL, deck.tab());
    }

    @Test void longTitlesWrapAndKeepTheDistinctiveSuffixClearOfMetadata() {
        String title = "在𝔽中考察图的顶点染色与不交圈覆盖  ".repeat(25);
        open(card("染色", "B", false));
        var first = canvas.find("deck_row_0");
        int w = first.w(), h = first.h();
        var shortTitle = row();
        open(card(title + "k = 1", "B", false));
        var one = row();
        open(card(title + "k = 2", "B", false));
        var two = row();

        int top = h, bottom = -1;
        boolean suffixVisible = false;
        for (int i = 0; i < one.length; i++) {
            if (one[i] != shortTitle[i]) {
                top = Math.min(top, i / w);
                bottom = Math.max(bottom, i / w);
                assertTrue(i % w < w * 3 / 4);
            }
            if (one[i] != two[i]) {
                assertTrue(i / w > h / 2);
                suffixVisible = true;
            }
        }
        assertTrue(bottom - top > h / 2);
        assertTrue(suffixVisible);
    }

    @Test void changingASkinSelectionOrManualAssessmentRepaintsTheRelevantPartOfTheEntry() {
        open(card("同一手录题", "待评", true));
        var original = row();
        var field = canvas.find("deck_row_0");
        int w = field.w();
        open(card("同一手录题", "A", true));
        var reviewed = row();
        assertFalse(Arrays.equals(original, reviewed));
        for (int i = 0; i < original.length; i++) {
            if (original[i] != reviewed[i]) assertTrue(i % w > w / 2, "A manual card keeps its X face");
        }
        draw(StudioCardSkin.PAPER);
        var paper = row();
        assertFalse(Arrays.equals(reviewed, paper));
        for (int i = 0; i < paper.length; i++) {
            if (paper[i] != reviewed[i]) assertTrue(i % w < w / 4);
        }
        deck.mark(deck.rows().getFirst().card());
        draw(StudioCardSkin.PAPER);
        assertFalse(Arrays.equals(paper, row()));
    }

    private static Card card(String title, String grade, boolean manual) {
        return new Card(title, title, "请证明。", "组合数学与代数图论".repeat(24), "", grade, manual, false,
                "", "", "", "", "");
    }

    private void open(Card card) {
        deck.open(new Inventory(List.of(card), List.of()), "", StudioTopicFilter.ALL);
        draw(StudioCardSkin.CAMPUS);
    }

    private void draw(StudioCardSkin skin) {
        draw(skin, true, "");
    }

    private void draw(StudioCardSkin skin, boolean canReplay, String drawLabel) {
        canvas.controls.clear();
        var g = canvas.g;
        g.clearRect(0, 0, canvas.frame.getWidth(), canvas.frame.getHeight());
        if (!drawLabel.isEmpty()) StudioDeckView.paint(canvas, deck, skin, canReplay, drawLabel);
        else if (!canReplay) StudioDeckView.paint(canvas, deck, skin, false);
        else StudioDeckView.paint(canvas, deck, skin);
        assertSame(g, canvas.g);
        assertNull(canvas.find("deck_back"));
        for (var id : List.of("deck_draw", "add", "deck_filter", "queue_open", "card_skins")) {
            assertNotNull(canvas.find(id), id);
        }
        assertEquals(canReplay, canvas.find("reveal_replay") != null);
        assertEquals(!drawLabel.isEmpty(), canvas.find("draw_view") != null);
        assertEquals(deck.filtered(), canvas.find("deck_clear") != null);
        for (var tab : StudioDeck.Tab.values()) {
            var target = canvas.find("deck_tab_" + tab.name().toLowerCase(Locale.ROOT));
            assertEquals(tab != StudioDeck.Tab.PENDING || deck.hasPending(), target != null, tab.name());
        }
        for (var target : canvas.controls) {
            assertEquals(List.of("deck_filter", "add", "draw_view").contains(target.id()), target.nativeOnly(), target.id());
            var bounds = new Rectangle(target.x(), target.y(), target.w(), target.h());
            assertTrue(new Rectangle(42, 98, 838, 638).contains(bounds), target.id());
            assertEquals(target.id(), canvas.hit(target.x() + target.w() / 2, target.y() + target.h() / 2));
            for (var other : canvas.controls) {
                if (other != target) assertFalse(bounds.intersects(other.x(), other.y(), other.w(), other.h()), other.id());
            }
        }
    }

    private int[] row() {
        var r = canvas.find("deck_row_0");
        return canvas.frame.getRGB(r.x(), r.y(), r.w(), r.h(), null, 0, r.w());
    }

    private int[] body() {
        var tabs = canvas.find("deck_tab_all");
        int y = tabs.y() + tabs.h();
        return canvas.frame.getRGB(tabs.x(), y, 740, 380, null, 0, 740);
    }
}
