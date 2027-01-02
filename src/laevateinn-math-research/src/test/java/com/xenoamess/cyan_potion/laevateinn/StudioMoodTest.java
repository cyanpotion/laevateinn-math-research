package com.xenoamess.cyan_potion.laevateinn;

import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;
import java.util.Arrays;
import java.util.HashSet;

import static org.junit.jupiter.api.Assertions.*;

class StudioMoodTest {
    @Test void everyExpressionHasItsOwnPortrait() {
        var seen = new HashSet<Integer>();
        for (var mood : StudioMood.values()) {
            var image = new BufferedImage(100, 100, BufferedImage.TYPE_INT_ARGB);
            var g = image.createGraphics();
            try {
                mood.paint(g, 4, 4, 92);
            } finally {
                g.dispose();
            }
            assertEquals(0, image.getRGB(6, 6));
            assertNotEquals(0, image.getRGB(50, 50));
            assertTrue(seen.add(Arrays.hashCode(image.getRGB(0, 0, 100, 100, null, 0, 100))), mood.name());
        }
        assertEquals(20, seen.size());
    }

    @Test void openingOfAnswerOnly() {
        assertEquals(StudioMood.INSIGHT, StudioMood.reply("我想到了一个反例！"));
        assertEquals(StudioMood.INSIGHT, StudioMood.reply("A COUNTEREXAMPLE to our conjecture."));
        assertEquals(StudioMood.SLEEPY, StudioMood.reply("Good night!"));
        assertEquals(StudioMood.ENCOURAGING, StudioMood.reply("别急。我们再试一次。"));
        assertEquals(StudioMood.LISTENING, StudioMood.reply("x".repeat(200) + " Good night!"));
        var chat = new StudioChat();
        assertEquals(StudioMood.LISTENING, StudioMood.chat(chat));
        chat.history = true;
        assertEquals(StudioMood.CALM, StudioMood.chat(chat));
    }
}
