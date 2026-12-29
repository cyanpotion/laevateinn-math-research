package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Event;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Evidence;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Type;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.awt.Color;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.io.IOException;
import java.nio.file.Path;
import java.time.ZonedDateTime;
import java.util.Arrays;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

final class StudioDecorationsTest {
    private static final Rectangle BLACKBOARD = new Rectangle(70, 78, 400, 112);

    private static int[] paint(int books, int accepted, int published, int zoneOne) {
        var art = new BufferedImage(1440, 900, BufferedImage.TYPE_INT_ARGB);
        var g = art.createGraphics();
        try {
            StudioDecorations.paint(g, books, accepted, published, zoneOne);
        } finally {
            g.dispose();
        }
        return ((DataBufferInt) art.getRaster().getDataBuffer()).getData();
    }

    private static int[] paint(StudioCareer career, Notebook notebook) throws IOException {
        career.refresh(notebook);
        var art = new BufferedImage(1440, 900, BufferedImage.TYPE_INT_ARGB);
        var g = art.createGraphics();
        try {
            career.decorate(g);
        } finally {
            g.dispose();
        }
        return ((DataBufferInt) art.getRaster().getDataBuffer()).getData();
    }

    @Test void unverifiedResultsAndSupersededEvidenceNeverKeepASouvenir(@TempDir Path profile) throws IOException {
        var notebook = new Notebook(profile, profile);
        var career = new StudioCareer(profile);
        var submissions = new SubmissionLedger(profile);
        var id = UUID.randomUUID();
        submissions.open(new SubmissionLedger.Registration(id, "local", "Test Journal", "Article"),
                new Event(UUID.randomUUID(), Type.SUBMITTED, null, new SubmissionLedger.Delivery(1, "", ""),
                        null, null, null));
        var pending = Event.decision(UUID.randomUUID(), Type.ACCEPTED, null, new Evidence("example", false));
        submissions.record(id, pending);
        int[] blank = paint(career, notebook);
        assertTrue(Arrays.stream(blank).allMatch(pixel -> pixel == 0));
        var accepted = Event.decision(UUID.randomUUID(), Type.ACCEPTED, null, new Evidence("example", true));
        submissions.correct(id, pending.id(), accepted, "checked");
        var letter = paint(career, notebook);
        assertFalse(Arrays.equals(blank, letter));
        var ranking = new SubmissionLedger.Ranking("Test", "Math", 2025, 1, new Evidence("rank", true));
        var article = new SubmissionLedger.Article("https://example.invalid/issue", "", ranking);
        var issue = new Event(UUID.randomUUID(), Type.PUBLISHED, ZonedDateTime.parse("2025-09-04T00:00Z"),
                null, null, new Evidence("article", true), article);
        submissions.record(id, issue);
        var medal = paint(career, notebook);
        assertArrayEquals(paint(0, 1, 1, 1), medal);
        assertFalse(Arrays.equals(letter, medal));
        var unranked = new Event(UUID.randomUUID(), Type.PUBLISHED, issue.at(), null, null, issue.evidence(), null);
        submissions.correct(id, issue.id(), unranked, "rank withdrawn");
        var frameOnly = paint(career, notebook);
        assertFalse(Arrays.equals(medal, frameOnly));
        assertFalse(Arrays.equals(letter, frameOnly));
        submissions.correct(id, unranked.id(), Event.decision(UUID.randomUUID(), Type.PUBLISHED,
                issue.at(), null), "withdraw evidence");
        assertArrayEquals(letter, paint(career, notebook));
        assertArrayEquals(blank, paint(0, 0, 0, 1));
    }

    @Test void aFullShelfStaysAboveTheTitleAndOutsideAllRoomControls(@TempDir Path home) throws IOException {
        var pixels = paint(100, 82, 42, 12);
        int visible = 0;
        for (int i = 0; i < pixels.length; i++) {
            if (pixels[i] == 0) continue;
            assertTrue(BLACKBOARD.contains(i % 1440, i / 1440));
            visible++;
        }
        assertTrue(visible > 10000);
        try (var session = new ResearchSession(home, home.resolve("profile"), false)) {
            var canvas = new StudioCanvas();
            canvas.paint(session);
            for (var button : canvas.controls) {
                assertFalse(BLACKBOARD.intersects(button.x(), button.y(), button.w(), button.h()), button.id());
            }
        }
        assertFalse(Arrays.equals(pixels, paint(99, 82, 42, 12)));
        assertFalse(Arrays.equals(pixels, paint(100, 82, 42, 13)));
        assertArrayEquals(pixels, paint(100, 82, 42, 12));
    }

    @Test void honorsClippingAndLeavesCallerStateIntact() {
        var art = new BufferedImage(1440, 900, BufferedImage.TYPE_INT_ARGB);
        var g = art.createGraphics();
        try {
            g.setColor(Color.GREEN);
            g.translate(9, 4);
            g.setClip(85, 101, 12, 52);
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
            var transform = g.getTransform();
            var clip = g.getClipBounds();
            var hints = g.getRenderingHints();
            StudioDecorations.paint(g, 1000, 1000, 1000, 1000);
            assertEquals(Color.GREEN, g.getColor());
            assertEquals(transform, g.getTransform());
            assertEquals(clip, g.getClipBounds());
            assertEquals(hints, g.getRenderingHints());
            assertNotEquals(0, art.getRGB(102, 133));
            assertEquals(0, art.getRGB(118, 133));
        } finally {
            g.dispose();
        }
    }
}
