package com.xenoamess.cyan_potion.laevateinn.auditdesk;

import com.xenoamess.cyan_potion.laevateinn.auditdesk.ReviewHistory.Entry;
import com.xenoamess.cyan_potion.laevateinn.review.ReviewScorer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReviewHistoryTest {
    @TempDir Path profile;

    private static Entry entry(String paper, String id) {
        var input = new ReviewScorer.Input(paper, "source-1", id, "共同依据", Map.of("depth", new BigDecimal("3.5")),
                Collections.singletonMap("novelty", null), Set.of("depth"));
        var result = new ReviewScorer.Result(input, "rules", "policy", "tool",
                List.of(new ReviewScorer.Score("composite", "quality", "质量", new BigDecimal("81.025"),
                                new BigDecimal("81.0")),
                        new ReviewScorer.Score("verified_contribution", "novelty", "新颖性", null, null)),
                List.of("新颖性"), List.of("证据基准不同"), false);
        return new Entry(1, result, "核查第三节\n第 2 项仍缺依据。");
    }

    @Test
    void readingNeverCreatesFilesAndRestoresExactScoreAndOriginalForm() throws IOException {
        var root = profile.resolve("guest");
        var history = new ReviewHistory(root, "Draft");
        assertTrue(history.read().isEmpty());
        assertFalse(Files.exists(root));
        var first = entry("Draft", "a");
        var second = new Entry(2, entry("Draft", "b").result(), "文".repeat(21845) + "\n");
        history.append(0, first);
        history.append(1, second);
        assertEquals(List.of(first, second), new ReviewHistory(root, "Draft").read());
        assertThrows(UnsupportedOperationException.class, () -> history.read().clear());
        assertTrue(new ReviewHistory(root, "draft").read().isEmpty());
        assertTrue(new ReviewHistory(profile, "Draft").read().isEmpty());
    }

    @Test
    void roundTripsACollectedReviewBeyondTheLegacyFileAndJsonStringLimits() throws IOException {
        var history = new ReviewHistory(profile, "P");
        var first = entry("P", "one");
        var second = new Entry(2, entry("P", "two").result(), "Evidence at section 1. ".repeat(910_000));
        assertTrue(second.comments().length() > 20_000_000);
        history.append(0, first);
        history.append(1, second);
        var loaded = new ReviewHistory(profile, "P").read();
        assertEquals(2, loaded.size());
        assertEquals(first, loaded.getFirst());
        assertTrue(second.equals(loaded.getLast()));
    }

    @Test
    void staleCountsDuplicateReviewsAndForeignEntriesNeverReplaceEarlierRounds() throws IOException {
        var history = new ReviewHistory(profile, "P");
        var first = entry("P", "one");
        history.append(0, first);
        assertThrows(IOException.class, () -> history.append(0, entry("P", "two")));
        assertThrows(IOException.class, () -> history.append(1, first));
        assertThrows(IOException.class, () -> history.append(1, entry("Q", "two")));
        assertThrows(IOException.class, () -> history.append(1, new Entry(0, entry("P", "two").result(), "")));
        assertEquals(List.of(first), history.read());
        var later = new Entry(3, entry("P", "later").result(), "第三版");
        history.append(1, later);
        assertThrows(IOException.class, () -> history.append(2, entry("P", "reordered")));
        assertEquals(List.of(first, later), history.read());
    }

    @Test
    void rechecksTheExactReviewedSnapshotWhenCommittingAfterScoring() throws IOException {
        var history = new ReviewHistory(profile, "P");
        var original = entry("P", "one");
        history.append(history.snapshot(), original);
        var reviewed = history.snapshot();
        var replacement = new Entry(1, original.result(), "同一轮的另一条意见");
        var archive = profile.resolve("reviews/50.history");
        Files.move(archive, profile.resolve("prior.history"));
        history.append(0, replacement);
        var next = entry("P", "two");
        assertThrows(IOException.class, () -> history.append(reviewed, next));
        assertEquals(List.of(replacement), history.read());
        history.append(history.snapshot(), next);
        assertEquals(List.of(replacement, next), history.read());
    }

    @Test
    void parallelEditorsWithTheSameStartingPointCanSaveOnlyOneRound() throws Exception {
        var start = new CountDownLatch(1);
        var history = new ReviewHistory(profile, "P");
        var entries = List.of(entry("P", "one"), entry("P", "two"));
        try (var writers = Executors.newVirtualThreadPerTaskExecutor()) {
            var pending = entries.stream().map(entry -> writers.submit(() -> {
                start.await();
                try {
                    new ReviewHistory(profile, "P").append(0, entry);
                    return true;
                } catch (IOException conflict) {
                    return false;
                }
            })).toList();
            start.countDown();
            boolean first = pending.getFirst().get();
            assertEquals(!first, pending.getLast().get());
            assertEquals(List.of(entries.get(first ? 0 : 1)), history.read());
        }
    }

    @Test
    void rejectsDamagedFilesAndFilesCopiedFromAnotherPaper() throws IOException {
        var history = new ReviewHistory(profile, "P");
        history.append(0, entry("P", "one"));
        var file = profile.resolve("reviews/50.history");
        Files.copy(file, file.resolveSibling("51.history"));
        assertThrows(IOException.class, new ReviewHistory(profile, "Q")::read);
        byte[] damaged = Files.readAllBytes(file);
        damaged[0] ^= 1;
        Files.write(file, damaged);
        assertThrows(IOException.class, history::read);
        assertThrows(IOException.class, () -> history.append(1, entry("P", "two")));
        assertArrayEquals(damaged, Files.readAllBytes(file));
    }

    @Test
    void invalidIdsAndObstructedDirectoriesAreRejected() throws IOException {
        assertThrows(IllegalArgumentException.class, () -> new ReviewHistory(profile, "../Q"));
        var folder = Files.writeString(profile.resolve("reviews"), "keep");
        var history = new ReviewHistory(profile, "P");
        assertThrows(IOException.class, history::read);
        assertThrows(IOException.class, () -> history.append(0, entry("P", "one")));
        assertEquals("keep", Files.readString(folder));
    }
}
