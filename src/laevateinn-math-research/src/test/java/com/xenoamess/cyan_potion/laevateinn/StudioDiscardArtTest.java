package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Card;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

final class StudioDiscardArtTest {
    private static final int WIDTH = 224, HEIGHT = 278;

    private static BufferedImage resource(String key) throws IOException {
        try (var stream = StudioDiscardArtTest.class.getResourceAsStream("/art/topic-cards/" + key + ".png")) {
            assertNotNull(stream, key);
            var image = ImageIO.read(stream);
            assertNotNull(image, key);
            return image;
        }
    }

    private static int[] paint(Consumer<Graphics2D> draw) {
        var image = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_INT_ARGB);
        var g = image.createGraphics();
        try {
            draw.accept(g);
        } finally {
            g.dispose();
        }
        return image.getRGB(0, 0, WIDTH, HEIGHT, null, 0, WIDTH);
    }

    private static int[] tile(StudioCardSkin skin, String badge) {
        return paint(g -> StudioSkinAtlas.draw(g, skin, badge, 0, 0));
    }

    @Test void eachSkinLoadsItsOwnDiscardAndKeepsAllSixOriginalTiles() throws IOException {
        assertEquals(10, StudioCardSkin.values().length);
        for (var skin : StudioCardSkin.values()) {
            var discard = resource("discard/" + skin.key());
            assertEquals(WIDTH, discard.getWidth(), skin.key());
            assertEquals(HEIGHT, discard.getHeight(), skin.key());
            assertTrue(discard.getColorModel().hasAlpha(), skin.key());
            var expected = paint(g -> g.drawImage(discard, 0, 0, null));
            assertArrayEquals(expected, tile(skin, "F"), skin.key());

            var sheet = resource(skin.key());
            int column = 0;
            for (String badge : List.of("A", "B", "C", "D", "X", "")) {
                int offset = column++ * WIDTH;
                var original = paint(g -> g.drawImage(sheet, -offset, 0, null));
                assertArrayEquals(original, tile(skin, badge), skin.key() + badge);
                assertFalse(Arrays.equals(original, expected), skin.key() + badge);
            }
            assertArrayEquals(expected, tile(skin, "F"), skin.key());
        }
    }

    private static int[] face(StudioCanvas canvas, StudioCardSkin skin, String title, String detail) {
        var card = new Card("test", title, detail, detail, "", "F", false, false, "", "",
                detail, detail, "fixture");
        assertEquals(new StudioCardArt.Copy("", "", "F 废牌"), StudioCardArt.copy(card));
        return paint(g -> {
            canvas.g = g;
            StudioCardArt.face(canvas, skin, card, 0, 0);
        });
    }

    private static int changes(int[] a, int[] b, int top, int bottom) {
        int count = 0;
        for (int i = top * WIDTH; i < bottom * WIDTH; i++) {
            if (a[i] != b[i]) count++;
        }
        return count;
    }

    @Test void onlyTheTitleAndFixedFooterAreDrawnBelowTheIllustration() throws IOException {
        var canvas = new StudioCanvas();
        for (var skin : StudioCardSkin.values()) {
            var base = tile(skin, "F");
            var shortTitle = face(canvas, skin, "随机树的高度", "待核细节");
            var longTitle = face(canvas, skin, "A second question on random trees and their limiting height", "");
            assertArrayEquals(shortTitle, face(canvas, skin, "随机树的高度", "不同的评审说明"), skin.key());
            assertEquals(0, changes(base, shortTitle, 0, 145), skin.key());
            assertEquals(0, changes(base, longTitle, 0, 145), skin.key());
            assertTrue(changes(base, shortTitle, 145, 231) > 20, skin.key());
            assertTrue(changes(shortTitle, longTitle, 145, 231) > 20, skin.key());
            assertTrue(changes(base, shortTitle, 231, 268) > 20, skin.key());
            assertEquals(0, changes(shortTitle, longTitle, 231, HEIGHT), skin.key());
        }
    }
}
