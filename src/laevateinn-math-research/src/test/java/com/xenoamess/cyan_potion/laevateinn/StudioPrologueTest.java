package com.xenoamess.cyan_potion.laevateinn;

import org.junit.jupiter.api.Test;

import java.awt.Rectangle;
import java.awt.image.DataBufferInt;
import java.io.IOException;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

final class StudioPrologueTest {
    private static final Set<String> READING = Set.of("prologue_skip", "prologue_next");
    private static final Set<String> CHOICE = Set.of("prologue_skip", "prologue_pool", "prologue_explain");

    @Test void everyLineCanBeSkippedAndTheChoiceWaitsForInput() throws IOException {
        var c = new StudioCanvas();
        var story = new StudioPrologue();
        var frames = new HashSet<Integer>();
        for (int i = 1; i <= 12; i++) {
            assertEquals(i < 12 ? READING : CHOICE, paint(c, story));
            assertTrue(frames.add(frameHash(c)));
            story.next();
        }
        int choice = frameHash(c);
        assertEquals(CHOICE, paint(c, story));
        assertEquals(choice, frameHash(c));
    }

    @Test void lessonEndsAtThePoolOrRoomAndReplayRestoresTheOpening() throws IOException {
        var c = new StudioCanvas();
        var story = new StudioPrologue();
        assertEquals(READING, paint(c, story));
        int first = frameHash(c);
        for (int i = 1; i < 12; i++) story.next();
        assertEquals(CHOICE, paint(c, story));
        story.explain();
        var frames = new HashSet<Integer>();
        for (int i = 1; i <= 4; i++) {
            assertEquals(i < 4 ? READING : Set.of("prologue_pool", "prologue_skip"), paint(c, story));
            assertTrue(frames.add(frameHash(c)));
            story.next();
        }
        story.restart();
        assertEquals(READING, paint(c, story));
        assertEquals(first, frameHash(c));
    }

    private static int frameHash(StudioCanvas c) {
        return Arrays.hashCode(((DataBufferInt) c.frame.getRaster().getDataBuffer()).getData());
    }

    private static Set<String> paint(StudioCanvas c, StudioPrologue story) {
        c.controls.clear();
        c.g = c.frame.createGraphics();
        try {
            c.g.clearRect(0, 0, c.frame.getWidth(), c.frame.getHeight());
            story.paint(c);
        } finally {
            c.g.dispose();
        }
        var ids = new HashSet<String>();
        for (var control : c.controls) {
            assertTrue(ids.add(control.id()));
            assertFalse(control.nativeOnly());
            var bounds = new Rectangle(control.x(), control.y(), control.w(), control.h());
            assertTrue(c.frame.getRaster().getBounds().contains(bounds));
            assertEquals(control.id(), c.hit(control.x() + control.w() / 2, control.y() + control.h() / 2));
        }
        return ids;
    }
}
