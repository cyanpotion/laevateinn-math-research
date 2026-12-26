package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

final class StudioCareerTest {
    @TempDir Path root;

    @Test void onlyRefreshReadsTheProfileAndUpdatesTheBadges() throws IOException {
        var profile = root.resolve("profile");
        var page = new StudioCareer(profile);
        var pending = paint(page);
        assertFalse(Files.exists(profile));
        var notebook = new Notebook(root, profile);
        page.refresh(notebook);
        var empty = paint(page);
        assertFalse(Arrays.equals(pending, empty));

        var submission = new SubmissionLedger(profile);
        UUID id = UUID.randomUUID();
        var sent = new SubmissionLedger.Event(UUID.randomUUID(), SubmissionLedger.Type.SUBMITTED, null,
                new SubmissionLedger.Delivery(1, "", ""), null, null, null);
        submission.open(new SubmissionLedger.Registration(id, "p", "Test journal", "Article"), sent);
        var accepted = SubmissionLedger.Event.decision(UUID.randomUUID(), SubmissionLedger.Type.ACCEPTED, null,
                new SubmissionLedger.Evidence("local receipt", true));
        submission.record(id, accepted);
        assertArrayEquals(empty, paint(page));
        page.refresh(notebook);
        var unlocked = paint(page);
        assertNotEquals(empty[470 * 1440 + 511], unlocked[470 * 1440 + 511]);

        Files.writeString(profile.resolve("submissions/ledger.json"), "broken");
        assertArrayEquals(unlocked, paint(page));
        assertThrows(IOException.class, () -> page.refresh(notebook));
        assertArrayEquals(pending, paint(page));
    }

    @Test void explicitSkipsUpdateAffectionShelfAndFirstAchievementOnlyOnce() throws IOException {
        var page = new StudioCareer(root);
        var notebook = new Notebook(root, root);
        var card = notebook.topics().add("Test", "Open question");
        String id = notebook.start(card.id(), "").id();
        page.refresh(notebook);
        var started = paint(page);
        var run = notebook.run(id).orElseThrow();
        for (int step = 1; step <= 7; step++) {
            for (int i = 0; i < run.limit(); i++) {
                run = run.dispatch("v1", "rules");
                run = run.finish(run.pending().id(), StepReport.unverified("v1", "Open"));
            }
            run = run.skip();
        }
        notebook.saveRun(id, run);
        assertArrayEquals(started, paint(page));
        page.refresh(notebook);
        var finished = paint(page);
        assertNotEquals(started[363 * 1440 + 106], finished[363 * 1440 + 106]);
        for (int left : new int[]{117, 303, 490, 677}) {
            boolean changed = false;
            for (int y = 240; y <= 280; y++) {
                int start = y * 1440 + left;
                changed |= !Arrays.equals(started, start, start + 140, finished, start, start + 140);
            }
            assertTrue(changed);
        }
        page.refresh(notebook);
        assertArrayEquals(finished, paint(page));
    }

    private static int[] paint(StudioCareer page) throws IOException {
        var canvas = new StudioCanvas();
        BufferedImage image = canvas.frame;
        canvas.g = image.createGraphics();
        try {
            canvas.g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            page.paint(canvas);
        } finally {
            canvas.g.dispose();
        }
        assertEquals(1, canvas.controls.size());
        var button = canvas.find("career_refresh");
        assertNotNull(button);
        assertFalse(button.nativeOnly());
        assertEquals(button.id(), canvas.hit(button.x() + button.w() / 2, button.y() + button.h() / 2));
        var panel = new Rectangle(58, 115, 808, 599);
        assertTrue(panel.contains(button.x(), button.y(), button.w(), button.h()));
        int[] pixels = image.getRGB(0, 0, image.getWidth(), image.getHeight(), null, 0, image.getWidth());
        for (int i = 0; i < pixels.length; i++) {
            if (pixels[i] != 0) assertTrue(panel.contains(i % image.getWidth(), i / image.getWidth()));
        }
        return pixels;
    }
}
