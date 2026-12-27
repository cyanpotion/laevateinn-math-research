package com.xenoamess.cyan_potion.laevateinn;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class StudioRevisionPlanTest {
    @Test void titleInsertDeleteAndMultilineMathCanBeDecidedIndependently() {
        String display = "Display\n\\[\nx=1\n\\]";
        String original = "Before\nA\n\nRemove\n\nB\n\nOld\n\nC";
        String candidate = "After\nA\n\nB\n\n" + display + "\n\nC\n\nNew";
        var plan = new StudioRevisionPlan(original, candidate);
        assertEquals(4, plan.size());
        assertEquals(0, plan.current().saved().number());
        plan.choose(false);
        assertEquals("Remove", plan.input());
        assertNull(plan.current().proposed());
        plan.choose(true);
        assertEquals(display, plan.input());
        assertTrue(plan.remember(display.replace("1", "2")));
        plan.choose(true);
        assertNull(plan.current().saved());
        plan.choose(false);
        assertEquals("Before\nA\n\nB\n\nDisplay\n\\[\nx=2\n\\]\n\nC", plan.merged());
        plan.undo();
        plan.undo();
        assertEquals(display.replace("1", "2"), plan.input());
        assertThrows(IllegalStateException.class, plan::merged);
        plan.choose(false);
        plan.choose(true);
        assertEquals("Before\nA\n\nB\n\nOld\n\nC\n\nNew", plan.merged());
    }

    @Test void repeatedParagraphsKeepTheirOrderWithLeadingAndTrailingInsertions() {
        String original = "Title\nA\r\n\r\nB\r\n\r\nA";
        String candidate = "Title\nFirst\r\n\r\nA\r\n\r\nB\r\n\r\nA\r\n\r\nLast";
        var plan = new StudioRevisionPlan(original, candidate);
        assertEquals(2, plan.size());
        plan.choose(true);
        plan.choose(false);
        assertEquals("Title\nFirst\r\n\r\nA\r\n\r\nB\r\n\r\nA", plan.merged());
        var reverse = new StudioRevisionPlan(candidate, original);
        assertEquals(2, reverse.size());
        reverse.choose(true);
        assertTrue(reverse.remember("Rewritten"));
        reverse.choose(false);
        assertEquals(original + "\r\n\r\nRewritten", reverse.merged());
    }

    @Test void acceptingOrRejectingEverythingPreservesTheSelectedDraftExactly() {
        String[] drafts = {"T\nA", "T\nA\n\nB", "Title\nB\r\n\r\nA\n\nB", "T\nA\n \nC\n\nA\n\nB\n"};
        for (String saved : drafts) for (String proposed : drafts) {
            for (boolean accept : new boolean[]{true, false}) {
                var plan = new StudioRevisionPlan(saved, proposed);
                while (plan.done() < plan.size()) plan.choose(accept);
                assertEquals(accept ? proposed : saved, plan.merged());
            }
        }
    }

    @Test void largeInputsAreBoundedAndUnchangedParagraphsAreNeverPrompts() {
        assertEquals(0, new StudioRevisionPlan("Title\nA\n\nB", "Title\nA\n \nB").size());
        String before = "Title\n" + "Equal\n\n".repeat(2_000) + "Original.";
        var plan = new StudioRevisionPlan(before, before.replace("Original.", "Another."));
        assertEquals(1, plan.size());
        assertFalse(plan.remember("a".repeat(2_010_001)));
        assertEquals("Another.", plan.input());
        assertThrows(IllegalArgumentException.class, () -> new StudioRevisionPlan(before,
                "Title\n" + "New\n\n".repeat(20_001) + "Last."));
    }
}
