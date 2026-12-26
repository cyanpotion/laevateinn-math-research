package com.xenoamess.cyan_potion.laevateinn;

import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.AlphaComposite;
import java.awt.Color;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

class StudioLightTest {
    private static BufferedImage render(BufferedImage art, int hour) {
        var image = new BufferedImage(1440, 900, BufferedImage.TYPE_INT_ARGB);
        var g = image.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.drawImage(art, 0, 0, 1440, 900, null);
            if (hour >= 0) StudioLight.paint(g, hour);
        } finally {
            g.dispose();
        }
        return image;
    }

    @Test void roomBackgroundChangesWithLocalTimeButLeavesTheFaceUntinted() throws IOException {
        BufferedImage art;
        try (var input = getClass().getResourceAsStream("/art/studio.png")) {
            assertNotNull(input);
            art = ImageIO.read(input);
        }
        var original = render(art, -1);
        int[] face = pixels(original, 886, 228, 237, 184);
        int[] last = null;
        for (int hour : new int[]{5, 9, 16, 19}) {
            var lit = render(art, hour);
            assertArrayEquals(face, pixels(lit, 886, 228, 237, 184));
            int[] window = pixels(lit, 1340, 30, 80, 220);
            assertFalse(Arrays.equals(last, window));
            assertFalse(Arrays.equals(pixels(original, 1340, 30, 80, 220), window));
            last = window;
        }
        assertArrayEquals(last, pixels(render(art, 0), 1340, 30, 80, 220));
        assertArrayEquals(last, pixels(render(art, 4), 1340, 30, 80, 220));
        var night = render(art, 23);
        assertTrue(brightness(night, 1340, 55) < brightness(original, 1340, 55));
        assertTrue(brightness(night, 1340, 55) < brightness(night, 1100, 808));
    }

    @Test void honorsClipAndPreservesTheCallersDrawingState() {
        var image = new BufferedImage(300, 160, BufferedImage.TYPE_INT_ARGB);
        var g = image.createGraphics();
        try {
            g.setColor(Color.MAGENTA);
            g.setComposite(AlphaComposite.SrcOver.derive(.7f));
            g.translate(10, 15);
            g.setClip(0, 0, 100, 100);
            var transform = g.getTransform();
            var composite = g.getComposite();
            var clip = g.getClipBounds();
            var hints = g.getRenderingHints();
            StudioLight.paint(g, 20);
            assertNotEquals(0, image.getRGB(50, 50));
            assertEquals(0, image.getRGB(9, 50));
            assertEquals(0, image.getRGB(110, 50));
            assertEquals(transform, g.getTransform());
            assertEquals(composite, g.getComposite());
            assertEquals(clip, g.getClipBounds());
            assertEquals(Color.MAGENTA, g.getPaint());
            assertEquals(hints, g.getRenderingHints());
        } finally {
            g.dispose();
        }
    }

    private static int[] pixels(BufferedImage image, int x, int y, int w, int h) {
        return image.getRGB(x, y, w, h, null, 0, w);
    }

    private static int brightness(BufferedImage image, int x, int y) {
        var color = new Color(image.getRGB(x, y));
        return color.getRed() + color.getGreen() + color.getBlue();
    }
}
