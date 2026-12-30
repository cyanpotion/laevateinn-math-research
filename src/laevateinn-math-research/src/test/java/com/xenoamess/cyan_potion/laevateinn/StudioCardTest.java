package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Card;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.awt.Font;
import java.awt.Rectangle;
import java.awt.font.TextAttribute;
import java.awt.font.TextLayout;
import java.io.IOException;
import java.nio.file.Path;
import java.text.BreakIterator;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StudioCardTest {
    @Test
    void finalConditionRemainsReadableAfterAnExactPageBreak() throws IOException {
        var c = new StudioCanvas();
        assertEquals(1, paint(c, card("正文\r\n".repeat(7) + "末行", "证据", "条件"), 0));
        assertEquals(2, c.controls.size());
        assertFalse(c.find("start").nativeOnly());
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
        assertEquals(4, c.controls.size());
        assertFalse(c.find("start").nativeOnly());
        assertEquals(pages, paint(c, card, pages - 1));
        assertNull(c.find("card_next"));
    }

    @Test
    void titlesAttributionsAndBatchTailsSurviveWrappingAsWholeCharacters() throws IOException {
        String title = "𝔽 上的数列 ".repeat(90) + "题尾";
        String source = "https://example.org/" + "🧑‍🔬q".repeat(300) + "/TAIL";
        var card = new Card("one", title, "问题", "图论", source, "B", true, false, "Paper",
                "证据", "前作".repeat(300), "复评", "HISTORY");
        var canvas = new StudioCanvas();
        var g = canvas.frame.createGraphics();
        try {
            var lines = StudioCard.layout(g, new Font("Microsoft YaHei", Font.PLAIN, 20), card);
            assertTrue(lines.size() > 28);
            assertWrapped(lines, "题名", title);
            assertWrapped(lines, "来源", source);
            assertWrapped(lines, "审核批次", "HISTORY");
            assertWrapped(lines, "关联论文", "Paper");
            if (new Font(Font.DIALOG, Font.BOLD, 23).canDisplayUpTo(title) < 0) {
                assertEquals(-1, lines.getFirst().font().canDisplayUpTo(title));
            }
        } finally {
            g.dispose();
        }
        int last = paint(canvas, card, 0) - 1;
        paint(canvas, card, last);
        assertNull(canvas.find("card_next"));
        assertFalse(canvas.find("card_prev").nativeOnly());
    }

    private static void assertWrapped(List<StudioCard.Line> lines, String label, String original) {
        var boundaries = BreakIterator.getCharacterInstance(Locale.ROOT);
        boundaries.setText(original);
        var rebuilt = new StringBuilder();
        for (var line : lines) {
            if (!line.label().equals(label)) continue;
            assertEquals(rebuilt.isEmpty(), line.first());
            rebuilt.append(line.text());
            assertTrue(boundaries.isBoundary(rebuilt.length()));
        }
        assertEquals(original, rebuilt.toString());
    }

    @Test
    void anUnavailableSymbolAtTheEndCannotHideEarlierMathOrSourceGlyphs() throws IOException {
        var canvas = new StudioCanvas();
        var g = canvas.frame.createGraphics();
        try {
            var body = new Font("Microsoft YaHei", Font.PLAIN, 20);
            var fallback = new Font(Font.DIALOG, Font.PLAIN, 20);
            String math = "∀𝔽 → ℝ, ⌈x⌉ ≥ x. ".repeat(120);
            // A pasted attribution can include an emoji that neither installed face supports.
            String question = math + "🧑‍🔬";
            String source = "𝔽 " + "https://example.org/study/".repeat(95) + "🧑‍🔬";
            for (String grade : List.of("A", "B", "C", "D", "F", "待评", "冻结")) {
                var card = new Card("one", "题名", question, "图论", source, grade, grade.equals("待评"), false,
                        "", "查证原文", "与已知结果重合，须核对条件", "核对边界", "batch");
                var lines = StudioCard.layout(g, body, card);
                assertWrapped(lines, "研究问题", question);
                assertWrapped(lines, "来源", source);
                assertWrapped(lines, "取舍依据", card.reason());
                for (var row : lines) {
                    if (!row.label().equals("研究问题") && !row.label().equals("来源")) continue;
                    var styled = StudioCard.styled(row.font(), row.text());
                    var chars = styled.getIterator();
                    for (int i = 0; i < row.text().length();) {
                        int cp = row.text().codePointAt(i);
                        chars.setIndex(i);
                        Font face = (Font) chars.getAttribute(TextAttribute.FONT);
                        if (body.canDisplay(cp) || fallback.canDisplay(cp)) {
                            assertTrue(face.canDisplay(cp), () -> "Missing U+" + Integer.toHexString(cp));
                        }
                        i += Character.charCount(cp);
                    }
                    var paragraph = new TextLayout(styled.getIterator(), g.getFontRenderContext());
                    assertTrue(paragraph.getVisibleAdvance() <= 842);
                }
                paint(canvas, card, 1);
                assertEquals(!grade.equals("冻结"), canvas.find("start") != null);
            }
        } finally {
            g.dispose();
        }
    }

    @Test
    void profileSettingsAndCardDetailsUseSeparateHitTargets(@TempDir Path home) throws IOException {
        try (var session = new ResearchSession(home, home.resolve("profile"), false)) {
            var c = new StudioCanvas();
            session.screen = ResearchSession.Screen.POOL;
            c.paint(session);
            assertTrue(c.find("weights").nativeOnly());
            assertFalse(c.find("card_skins").nativeOnly());
            assertNull(c.find("card_detail"));
            checkBounds(c, new Rectangle(0, 0, 1440, 900));
            session.cards = List.of(card("问题", "证据", "条件"));
            c.paint(session);
            assertFalse(c.find("card_detail").nativeOnly());
            checkBounds(c, new Rectangle(0, 0, 1440, 900));
            session.trash = true;
            c.paint(session);
            assertFalse(c.find("card_detail").nativeOnly());
            assertNull(c.find("weights"));
            assertNull(c.find("card_skins"));
            assertNull(c.find("start"));
        }
    }

    @Test
    void deferralsKeepActualReviewNotesAheadOfLongQuestions() throws IOException {
        var canvas = new StudioCanvas();
        for (String grade : List.of("D", "冻结")) {
            var card = new Card("one", "题名", "问题\n".repeat(40), "图论", "来源", grade, true, false, "",
                    "前作原文", "已有相似结果", "补充边界例子", "review");
            assertEquals("X", card.badge());
            assertTrue(StudioCard.guidance(card).contains("复评"));
            var g = canvas.frame.createGraphics();
            try {
                var lines = StudioCard.layout(g, new Font(Font.DIALOG, Font.PLAIN, 20), card);
                assertEquals("已有相似结果", lines.get(2).text());
                assertEquals("补充边界例子", lines.get(3).text());
                assertWrapped(lines, "取舍依据", card.reason());
                assertWrapped(lines, "复评条件", card.condition());
                assertWrapped(lines, "证据", card.evidence());
            } finally {
                g.dispose();
            }
            int last = paint(canvas, card, 0) - 1;
            assertTrue(last > 0);
            for (int page : List.of(0, last)) {
                paint(canvas, card, page);
                assertEquals(grade.equals("D"), canvas.find("start") != null);
            }
        }
    }

    @Test
    void recoveredFRetainsItsRiskAndOriginalReasonOnTheManualOpeningPath() throws IOException {
        var canvas = new StudioCanvas();
        var card = new Card("rescued", "树的高度", "原问题\n".repeat(36), "图论", "文献", "F", false, false,
                "", "前作原文", "T1 与前作的重合情况待核", "逐条核对假设", "batch");
        assertTrue(StudioCard.guidance(card).contains("风险"));
        assertTrue(StudioCard.guidance(card).contains("手动开题"));
        assertEquals(card.reason(), StudioCard.reviewReason(card));
        var g = canvas.frame.createGraphics();
        try {
            var lines = StudioCard.layout(g, new Font(Font.DIALOG, Font.PLAIN, 20), card);
            assertEquals(card.reason(), lines.get(2).text());
            assertEquals(card.condition(), lines.get(3).text());
            assertWrapped(lines, "证据", card.evidence());
            assertWrapped(lines, "审核批次", card.batchId());
        } finally {
            g.dispose();
        }
        int pages = paint(canvas, card, 0, true);
        assertTrue(pages > 1);
        for (int page : List.of(0, pages - 1)) {
            paint(canvas, card, page, true);
            assertNull(canvas.find("start"));
            assertNull(canvas.find("trash"));
            assertFalse(canvas.find("card_close").nativeOnly());
            assertFalse(canvas.find("discard_rescue").nativeOnly());
            paint(canvas, card, page);
            assertNull(canvas.find("discard_rescue"));
            assertFalse(canvas.find("start").nativeOnly());
        }
        var trash = new Card(card.id(), card.title(), card.question(), card.field(), card.source(), "F", false, true,
                "", card.evidence(), card.reason(), card.condition(), card.batchId());
        paint(canvas, trash, 0);
        assertNull(canvas.find("start"));
    }

    @Test
    void detailOpensTheSameLocalPaperAndTrashCannotStartOne(@TempDir Path home) throws Exception {
        try (var session = new ResearchSession(home, home.resolve("profile"), false)) {
            press(session, "pool");
            session.execute("add_topic", JSON.createObjectNode().put("title", "Trees")
                    .put("question", "Count the leaves of a tree.\n".repeat(22)));
            press(session, "trash");
            press(session, "trash_view");
            press(session, "card_detail");
            assertThrows(IllegalArgumentException.class, () -> press(session, "start"));
            assertEquals(0, session.state().get("papers").asInt());
            press(session, "card_close");
            press(session, "restore");
            press(session, "trash_view");
            press(session, "card_detail");
            press(session, "card_next");
            var button = session.state().path("controls").valueStream()
                    .filter(c -> "start".equals(c.path("id").asText())).findFirst().orElseThrow();
            session.execute("ui_click", JSON.createObjectNode().put("x", button.get("x").asInt())
                    .put("y", button.get("y").asInt()));
            assertEquals("DESK", session.state().get("screen").asText());
            String original = session.paper.id();
            press(session, "pool");
            press(session, "deck_row_0");
            press(session, "card_detail");
            press(session, "start");
            assertEquals(original, session.paper.id());
            assertEquals(1, session.state().get("papers").asInt());
        }
    }

    private static void press(ResearchSession session, String id) {
        assertTrue(session.execute("press", JSON.createObjectNode().put("id", id)).path("ok").asBoolean(), id);
    }

    private static Card card(String question, String evidence, String condition) {
        return new Card("one", "题名", question, "图论", "手录", "B", true, false, "",
                evidence, "复评", condition, "");
    }

    private static int paint(StudioCanvas c, Card card, int page) {
        return paint(c, card, page, false);
    }

    private static int paint(StudioCanvas c, Card card, int page, boolean discards) {
        c.controls.clear();
        c.g = c.frame.createGraphics();
        try {
            c.g.clearRect(0, 0, 1440, 900);
            int pages = StudioCard.paint(c, card, page, StudioCardSkin.CAMPUS, discards);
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
