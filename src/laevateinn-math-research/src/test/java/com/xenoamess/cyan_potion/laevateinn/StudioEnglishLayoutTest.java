package com.xenoamess.cyan_potion.laevateinn;

import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.awt.image.BufferedImage;

import static org.junit.jupiter.api.Assertions.*;

class StudioEnglishLayoutTest {
    @Test void longTitlesHintsAndLastRowsStayClearOfNeighboringButtons() throws Exception {
        var c = new StudioCanvas();
        c.language.texts().setLanguage("en");
        var surface = new BufferedImage(640, 144, BufferedImage.TYPE_INT_ARGB);
        c.g = surface.createGraphics();
        try {
            String title = "Check the references before submitting the revised manuscript ".repeat(4);
            c.boundedTitle(title, 0, 52, 32, 302, Color.BLACK);
            c.boundedText(title, 0, 112, 18, 302, Color.BLACK);
            for (int x = 303; x < surface.getWidth(); x++) {
                for (int y = 0; y < surface.getHeight(); y++) assertEquals(0, surface.getRGB(x, y));
            }
            var lines = c.wrap(title, 248, 20, 2);
            assertEquals(2, lines.size());
            assertTrue(lines.getLast().endsWith("…"));
            for (String line : lines) assertTrue(c.width(line, 20) <= 248);
            assertEquals("", c.fitLabel(title, 20, 1));
            assertFalse(c.fitLabel("𝒙".repeat(30), 20, 115).contains("\uFFFD"));
        } finally {
            c.g.dispose();
        }
    }
}
