package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Batch;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Card;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Inventory;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

final class StudioCardPortraitTest {
    private static final int W = StudioSkinAtlas.WIDTH, H = StudioSkinAtlas.HEIGHT;

    private static Card card(String subject, String grade, boolean manual) {
        return new Card("topic", "一类有限序列的计数与递推", "试求上界。", "未归类", "", grade,
                manual, false, "", subject.isEmpty() ? "" : "[math." + subject + "] 文献", "", "", "");
    }

    @BeforeAll static void portraitsReady() {
        StudioSubjectArt.warmup();
        assertTimeoutPreemptively(Duration.ofSeconds(30), () -> {
            for (String subject : List.of("CO", "NT")) {
                var card = card(subject, "A", false);
                while (StudioSubjectArt.portrait(card) == null) Thread.sleep(10);
            }
        });
    }

    @Test void eachSkinKeepsItsPrintedRatingFrameVerticalTitleAndLowerText() {
        for (var skin : StudioCardSkin.values()) {
            for (String grade : List.of("A", "B", "C", "D", "F")) {
                int[] plain = face(skin, card("", grade, false));
                int[] illustrated = face(skin, card("CO", grade, false));
                int changes = 0;
                for (int i = 0; i < plain.length; i++) {
                    if (plain[i] == illustrated[i]) continue;
                    int x = i % W, y = i / W;
                    boolean protectedArea = switch (skin) {
                        case INK -> x < 65 || x >= 166 && y < 51;
                        case GLASS -> y >= 102;
                        case CHALK -> y < 55;
                        default -> x < 51 && y < 58;
                    };
                    if (protectedArea || x < 6 || x >= W - 6 || y < 6 || y >= 145)
                        fail(skin + " " + grade + " at " + x + "," + y);
                    changes++;
                }
                assertTrue(changes > 3000, skin + " " + grade);
            }
        }
    }

    @Test void aSettledRevealShowsTheSamePortraitAsTheSingleCard() throws IOException {
        var c = new StudioCanvas();
        c.g = c.frame.createGraphics();
        try {
            for (String subject : List.of("CO", "NT")) {
                var card = card(subject, "A", false);
                // Five cards leave the middle one at native scale. Smaller groups are enlarged.
                var cards = List.of(card("", "B", false), card("", "C", false), card,
                        card("", "D", false), card("", "待评", true));
                var batch = new Batch("draw", 5, "", "", 5, cards, List.of(), "", Map.of(), Map.of());
                var reveal = new StudioReveal(batch, 0, true);
                reveal.paint(c, reveal.durationNanos() * 85 / 100);
                int[] expected = face(StudioCardSkin.CAMPUS, card);
                int left = (c.frame.getWidth() - W) / 2;
                int top = 449 - H / 2;
                var image = c.frame.getRGB(left, top, W, H, null, 0, W);
                for (int y = 25; y < 115; y++)
                    assertTrue(Arrays.equals(expected, y * W + 80, y * W + 160,
                            image, y * W + 80, y * W + 160), subject + " row " + y);
            }
        } finally {
            c.g.dispose();
        }
    }

    @Test void theDeckAndTheDetailCaptionFollowTheSubjectAndKeepUnillustratedCardsIntact() throws IOException {
        var c = new StudioCanvas();
        c.g = c.frame.createGraphics();
        try {
            c.g.setBackground(new Color(0, true));
            var first = card("CO", "A", false);
            var second = card("NT", "A", false);
            assertFalse(Arrays.equals(row(c, first), row(c, second)));
            assertFalse(Arrays.equals(caption(c, first), caption(c, second)));
            for (String grade : List.of("待核", "冻结", "A")) {
                boolean manual = "A".equals(grade);
                var original = card("", grade, manual);
                var tagged = card("CO", grade, manual);
                assertArrayEquals(face(StudioCardSkin.CAMPUS, original), face(StudioCardSkin.CAMPUS, tagged));
                assertArrayEquals(row(c, original), row(c, tagged));
                assertArrayEquals(caption(c, original), caption(c, tagged));
            }
        } finally {
            c.g.dispose();
        }
    }

    private static int[] face(StudioCardSkin skin, Card card) {
        var image = new BufferedImage(W, H, BufferedImage.TYPE_INT_ARGB);
        var g = image.createGraphics();
        try {
            StudioCardArt.face(g, skin, card, 0, 0);
        } finally {
            g.dispose();
        }
        return image.getRGB(0, 0, W, H, null, 0, W);
    }

    private static int[] row(StudioCanvas c, Card card) {
        var deck = new StudioDeck();
        deck.open(new Inventory(List.of(card), List.of()), "", StudioTopicFilter.ALL);
        c.controls.clear();
        c.g.clearRect(0, 0, c.frame.getWidth(), c.frame.getHeight());
        StudioDeckView.paint(c, deck, StudioCardSkin.CAMPUS);
        var row = c.find("deck_row_0");
        return c.frame.getRGB(row.x(), row.y(), 96, row.h(), null, 0, 96);
    }

    private static int[] caption(StudioCanvas c, Card card) {
        c.controls.clear();
        c.g.clearRect(0, 0, c.frame.getWidth(), c.frame.getHeight());
        StudioCard.paint(c, card, 0, StudioCardSkin.CAMPUS);
        return c.frame.getRGB(80, 497, 230, 25, null, 0, 230);
    }
}
