package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Card;
import org.junit.jupiter.api.Test;

import java.awt.AlphaComposite;
import java.awt.Color;
import java.awt.Font;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

final class StudioCardArtTest {
    private static final int W = 224, H = 278;

    private static Card card(String grade, boolean manual, String title, String question, String field,
                             String reason, String condition) {
        return new Card("test", title, question, field, "", grade, manual, false, "", "",
                reason, condition, "");
    }

    private static Card basic(String title) {
        // The vertical and horizontal title comparisons need identical art even during warmup.
        return card("A", false, title, "最长路径会如何增长？", "未归类", "", "");
    }

    private static int[] face(StudioCanvas canvas, StudioCardSkin skin, Card card) {
        var image = new BufferedImage(W, H, BufferedImage.TYPE_INT_ARGB);
        canvas.g = image.createGraphics();
        try {
            if (card == null) StudioCardArt.back(canvas, skin, 0, 0);
            else StudioCardArt.face(canvas, skin, card, 0, 0);
        } finally {
            canvas.g.dispose();
        }
        return image.getRGB(0, 0, W, H, null, 0, W);
    }

    private static int changes(int[] a, int[] b, Rectangle region) {
        int count = 0;
        for (int y = region.y; y < region.y + region.height; y++) {
            for (int x = region.x; x < region.x + region.width; x++) {
                if (a[y * W + x] != b[y * W + x]) count++;
            }
        }
        return count;
    }

    @Test void allTenStylesUseActualQuestionReasonAndConditionWithoutMovingTheTitle() throws IOException {
        var c = new StudioCanvas();
        String title = "公平集券机制的任意概率反转与指定胜负次序及其离散";
        assertEquals(10, StudioCardSkin.values().length);
        for (var skin : StudioCardSkin.values()) {
            var card = card("D", false, title + "结构", "Question", "", "Reason", "Condition");
            var original = face(c, skin, card);
            var question = face(c, skin, card("D", false, card.title(), "Other", "", "Reason", "Condition"));
            var reason = face(c, skin, card("D", false, card.title(), "Question", "", "Other", "Condition"));
            var condition = face(c, skin, card("D", false, card.title(), "Question", "", "Reason", "Other"));
            var body = new Rectangle(10, 183, W - 20, 51);
            var note = new Rectangle(10, 234, W - 20, 33);
            assertTrue(changes(original, question, body) > 10, skin.name());
            assertTrue(changes(original, reason, body) > 10, skin.name());
            assertTrue(changes(original, condition, note) > 10, skin.name());
            assertEquals(0, changes(original, condition, body), skin.name());
            assertEquals(0, changes(original, question, note), skin.name());
            var ending = face(c, skin, card("D", false, title + "边界", "Question", "", "Reason", "Condition"));
            assertFalse(Arrays.equals(original, ending), skin.name());
        }
    }

    @Test void manualOriginAndStatusSurviveReassessmentAndOnlyNonManualFreezesUseTheBack() throws IOException {
        var manual = card("待评", true, "随机树", "问题", "", "", "");
        var reviewed = card("A", true, "随机树", "问题", "", "", "");
        var deferred = card("D", true, "随机树", "问题", "", "缺少样本\n评分表", "补齐上界");
        var frozen = card("冻结", true, "随机树", "问题", "", "", "");
        assertEquals("手录 · 待评", StudioCardArt.copy(manual).note());
        assertEquals("手录 · 复评 A", StudioCardArt.copy(reviewed).note());
        assertEquals("暂缓 · 缺少样本", StudioCardArt.copy(deferred).reason());
        assertTrue(StudioCardArt.copy(deferred).note().contains("再议"));
        assertTrue(StudioCardArt.copy(deferred).note().contains("补齐上界"));
        assertEquals("手录 · 冻结", StudioCardArt.copy(frozen).note());
        var c = new StudioCanvas();
        for (var skin : StudioCardSkin.values()) {
            var first = face(c, skin, manual);
            var next = face(c, skin, reviewed);
            assertEquals(0, changes(first, next, new Rectangle(0, 0, W, 232)));
            assertFalse(Arrays.equals(first, next), skin.name());
            assertEquals(0, changes(first, face(c, skin, frozen), new Rectangle(0, 0, W, 232)));
            var back = face(c, skin, null);
            var locked = face(c, skin, card("冻结", false, "随机树", "问题", "", "", ""));
            assertEquals(0, changes(back, locked, new Rectangle(0, 0, W, 88)));
            assertTrue(changes(back, locked, new Rectangle(14, 89, 196, 100)) > 1000);
            assertEquals(0, changes(back, locked, new Rectangle(0, 190, W, H - 190)));
        }
    }

    @Test void inkUsesTheLeftMarginForHanAndHorizontalTypeForMathAndMixedText() throws IOException {
        var c = new StudioCanvas();
        var skin = StudioCardSkin.INK;
        var shortName = face(c, skin, basic("随机树的高度"));
        var longName = face(c, skin, basic("带指定路径的随机树高度及其极限分布"));
        var formula = face(c, skin, basic("随机树 (n) 的高度 H(n)"));
        var english = face(c, skin, basic("Height of random trees"));
        assertTrue(changes(shortName, longName, new Rectangle(38, 17, 26, 142)) > 20);
        assertEquals(0, changes(shortName, longName, new Rectangle(68, 0, W - 68, 196)));
        assertEquals(0, changes(formula, english, new Rectangle(0, 0, W, 145)));
        assertTrue(changes(formula, english, new Rectangle(15, 146, 195, 45)) > 20);
    }

    @Test void oversizeGraphemesRespectBoundsAndTheCallersGraphicsAndControls() throws IOException {
        var c = new StudioCanvas();
        var image = new BufferedImage(300, 350, BufferedImage.TYPE_INT_ARGB);
        var g = image.createGraphics();
        c.g = g;
        c.area("reader", 2, 1, 16, 20, false);
        try {
            g.translate(5, 7);
            g.setColor(Color.ORANGE);
            g.setClip(1, 2, 282, 317);
            g.setComposite(AlphaComposite.SrcOver.derive(.8f));
            var clip = g.getClipBounds();
            var composite = g.getComposite();
            var hints = g.getRenderingHints();
            var transform = g.getTransform();
            var font = g.getFont();
            String text = "👩‍🔬e\u0301𝛂𠀀".repeat(120);
            for (var skin : StudioCardSkin.values()) {
                StudioCardArt.back(c, skin, 15, 16);
                StudioCardArt.face(c, skin, card("B", false, text, text, text, "", ""), 15, 16);
                assertSame(g, c.g);
                assertEquals(clip, g.getClipBounds());
                assertEquals(composite, g.getComposite());
                assertEquals(hints, g.getRenderingHints());
                assertEquals(transform, g.getTransform());
                assertEquals(font, g.getFont());
                assertEquals(Color.ORANGE, g.getColor());
            }
            assertEquals(1, c.controls.size());
            assertNotEquals(0, image.getRGB(89, 89));
            var area = new Rectangle(20, 23, W, H);
            for (int y = 0; y < image.getHeight(); y++) {
                for (int x = 0; x < image.getWidth(); x++) {
                    if (!area.contains(x, y)) assertEquals(0, image.getRGB(x, y));
                }
            }
        } finally {
            g.dispose();
        }
    }

    @Test void twoLineQuestionsAreBalancedWithoutSeparatingCombinedCharacters() {
        var g = new BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB).createGraphics();
        try {
            var metrics = g.getFontMetrics(new Font(Font.MONOSPACED, Font.PLAIN, 13));
            for (String glyph : new String[]{"树", "e\u0301", "👩‍🔬"}) {
                var question = glyph.repeat(16);
                int width = metrics.stringWidth(glyph.repeat(15));
                var initial = StudioReveal.wrap(question, metrics, width, 2);
                var rows = StudioCardArt.balance(question, metrics, width, initial);
                assertEquals(2, rows.lines().size());
                assertEquals(question, String.join("", rows.lines()));
                assertTrue(rows.lines().getLast().length() >= glyph.length() * 6);
                for (String row : rows.lines()) assertEquals("", row.replace(glyph, ""));
            }
        } finally {
            g.dispose();
        }
    }
}
