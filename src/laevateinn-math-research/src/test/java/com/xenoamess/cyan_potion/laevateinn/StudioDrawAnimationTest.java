package com.xenoamess.cyan_potion.laevateinn;

import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.Arrays;
import java.util.HashSet;

import static org.junit.jupiter.api.Assertions.*;

final class StudioDrawAnimationTest {
    private static int[] paint(StudioCanvas c, StudioCardSkin skin, long nanos, boolean reduced) {
        c.g = c.frame.createGraphics();
        try {
            c.g.setColor(Color.MAGENTA);
            c.g.fillRect(0, 0, 1440, 900);
            var original = c.g;
            var transform = original.getTransform();
            StudioDrawAnimation.paint(c, skin, nanos, reduced);
            assertSame(original, c.g);
            assertEquals(transform, c.g.getTransform());
            assertEquals(Color.MAGENTA, c.g.getColor());
            assertNull(c.g.getClip());
            return c.frame.getRGB(74, 211, 770, 349, null, 0, 770);
        } finally {
            c.g.dispose();
        }
    }

    @Test void everyLayerStaysInsideTheWaitingPanelWithoutChangingControls() throws IOException {
        var canvas = new StudioCanvas();
        canvas.area("cancel", 474, 584, 200, 50, true);
        var controls = java.util.List.copyOf(canvas.controls);
        for (long time : new long[]{0, 1_500_000_000L, 13_000_000_000L, Long.MAX_VALUE}) {
            paint(canvas, StudioCardSkin.CAMPUS, time, false);
            assertEquals(controls, canvas.controls);
            for (int y = 0; y < 900; y++) {
                for (int x = 0; x < 1440; x++) {
                    if (x >= 74 && x < 844 && y >= 211 && y < 560) continue;
                    if (canvas.frame.getRGB(x, y) != Color.MAGENTA.getRGB()) fail("Overdraw at " + x + "," + y);
                }
            }
        }
    }

    @Test void fullMotionLoopsAndReducedMotionHoldsTheOpenFan() throws IOException {
        var canvas = new StudioCanvas();
        var skin = StudioCardSkin.CAMPUS;
        var open = paint(canvas, skin, 0, false);
        var closed = paint(canvas, skin, 3_000_000_000L, false);
        assertFalse(Arrays.equals(open, closed));
        assertArrayEquals(open, paint(canvas, skin, 36_000_000_000L, false));
        assertArrayEquals(closed, paint(canvas, skin, 3_603_000_000_000L, false));
        assertArrayEquals(open, paint(canvas, skin, 3_000_000_000L, true));
        assertArrayEquals(open, paint(canvas, skin, Long.MAX_VALUE, true));
    }

    @Test void everySkinShowsTheRealBackInTheCenterWithoutAnyGrade() throws IOException {
        var canvas = new StudioCanvas();
        var seen = new HashSet<Integer>();
        for (var skin : StudioCardSkin.values()) {
            assertTrue(seen.add(Arrays.hashCode(paint(canvas, skin, 0, false))), skin.name());
            var expected = new BufferedImage(96, 112, BufferedImage.TYPE_INT_ARGB_PRE);
            var g = expected.createGraphics();
            try {
                g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                g.translate(48, 56);
                g.scale(0.70, 0.70);
                StudioSkinAtlas.draw(g, skin, "", -112, -139);
            } finally {
                g.dispose();
            }
            int opaque = 0;
            for (int y = 0; y < 112; y++) {
                for (int x = 0; x < 96; x++) {
                    int pixel = expected.getRGB(x, y);
                    if (pixel >>> 24 != 255) continue;
                    int actual = canvas.frame.getRGB(459 - 48 + x, 370 - 56 + y);
                    if (pixel != actual) assertEquals(pixel, actual, skin.name());
                    opaque++;
                }
            }
            assertTrue(opaque > 8_000);
        }
    }
}
