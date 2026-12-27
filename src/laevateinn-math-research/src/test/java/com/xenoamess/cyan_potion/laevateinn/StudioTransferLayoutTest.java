package com.xenoamess.cyan_potion.laevateinn;

import org.junit.jupiter.api.Test;

import java.awt.RenderingHints;
import java.io.IOException;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

final class StudioTransferLayoutTest {
    @Test void fallbackGlyphsKeepAliasesDistinctAndClearOfTheArrowAndPortrait() throws IOException {
        var c = new StudioCanvas();
        paint(c, "甲", "乙");
        var arrow = strip(c, 428, 494);
        var margin = strip(c, 844, c.frame.getWidth());

        // The logical fallback can render these symbols much wider than the CJK font's missing glyph.
        String from = "🌻".repeat(15);
        String to = "⟺".repeat(15);
        paint(c, from + "A", to + "B");
        assertArrayEquals(arrow, strip(c, 428, 494), "transfer arrow");
        assertArrayEquals(margin, strip(c, 844, c.frame.getWidth()), "portrait");
        var original = strip(c, 172, 428);
        var recipient = strip(c, 588, 844);

        paint(c, from + "B", to + "A");
        assertFalse(Arrays.equals(original, strip(c, 172, 428)), "source suffix");
        assertFalse(Arrays.equals(recipient, strip(c, 588, 844)), "recipient suffix");
    }

    private static int[] strip(StudioCanvas c, int left, int right) {
        return c.frame.getRGB(left, 176, right - left, 48, null, 0, right - left);
    }

    private static void paint(StudioCanvas c, String from, String to) {
        c.g = c.frame.createGraphics();
        try {
            c.g.clearRect(0, 0, c.frame.getWidth(), c.frame.getHeight());
            c.g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            c.g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            new StudioTransferPanel("交接讨论", "第 1 位 · " + from, "第 2 位 · " + to,
                    "只读讨论", "原问题", false).paint(c);
        } finally {
            c.g.dispose();
        }
    }
}
