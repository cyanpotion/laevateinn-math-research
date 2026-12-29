package com.xenoamess.cyan_potion.laevateinn.auditdesk;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.xenoamess.cyan_potion.laevateinn.auditdesk.ReviewHistory.Entry;
import com.xenoamess.cyan_potion.laevateinn.auditdesk.ReviewHistory.Reassessment;
import com.xenoamess.cyan_potion.laevateinn.auditdesk.ReviewHistory.Snapshot;
import com.xenoamess.cyan_potion.laevateinn.review.ReviewScorer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class ReviewReassessmentHistoryTest {
    private static final JsonMapper JSON = new JsonMapper();
    @TempDir Path profile;

    private static ReviewScorer.Result result(String paper, String revision, String id, String basis,
                                              String rules, String policy, String tool) {
        var input = new ReviewScorer.Input(paper, revision, id, basis,
                Map.of("depth", new BigDecimal("3.50")), Map.of(), Set.of("depth"));
        var score = new ReviewScorer.Score("composite", "quality", "质量",
                new BigDecimal("81.02456789012345678900"), new BigDecimal("81.0"));
        return new ReviewScorer.Result(input, rules, policy, tool, List.of(score), List.of(), List.of(), false);
    }

    private static Entry entry(int edition, String id) {
        String version = edition == 1 ? "旧" : "新";
        return new Entry(edition, result("P", "v" + edition, id, version, version, version, version),
                "第 " + edition + " 版意见\r\n保留原表\n");
    }

    private static Reassessment sheet(int previous, int current, String id) {
        return new Reassessment(previous, current, result("P", "v1", id, "新", "新", "新", "新"),
                "  前版独立复评\r\n复核位置=定理 2\n");
    }

    private ReviewHistory history() throws IOException {
        var history = new ReviewHistory(profile, "P");
        history.append(0, entry(1, "a"));
        history.append(1, entry(2, "b"));
        return history;
    }

    private Path file() {
        return profile.resolve("reviews/50.history");
    }

    private void writeArchive(String json) throws Exception {
        Files.createDirectories(file().getParent());
        var bytes = json.getBytes(UTF_8);
        try (var stream = Files.newOutputStream(file())) {
            stream.write(MessageDigest.getInstance("SHA-256").digest(bytes));
            stream.write(bytes);
        }
    }

    @Test
    void migratesOnlyOnWriteAndKeepsOriginalExactScoresAndFormsThroughLaterRounds() throws Exception {
        var original = List.of(entry(1, "a"), entry(2, "b"));
        writeArchive("{\"schema\":1,\"entries\":" + JSON.writeValueAsString(original) + "}");
        var legacy = Files.readAllBytes(file());
        var history = new ReviewHistory(profile, "P");
        var old = history.snapshot();
        assertEquals(new Snapshot(original, old.digest()), old);
        assertArrayEquals(legacy, Files.readAllBytes(file()));
        var first = sheet(1, 2, "independent");
        history.reassess(old, first);
        var saved = new ReviewHistory(profile, "P").snapshot();
        assertEquals(original, saved.entries());
        assertEquals(List.of(first), saved.reassessments());
        assertNotEquals(old.digest(), saved.digest());
        assertThrows(UnsupportedOperationException.class, () -> saved.reassessments().clear());
        assertThrows(IOException.class, () -> history.append(old, entry(2, "c")));
        assertThrows(IOException.class, () -> history.reassess(saved, sheet(1, 2, "another")));
        assertThrows(IOException.class, () -> history.append(2, entry(2, "independent")));
        assertEquals(saved, history.snapshot());

        history.append(saved, entry(2, "c"));
        var next = history.snapshot();
        assertThrows(IOException.class, () -> history.reassess(next, sheet(1, 3, "independent")));
        var second = sheet(1, 3, "other");
        history.reassess(next, second);
        history.append(3, entry(3, "d"));
        assertEquals(List.of(first, second), history.snapshot().reassessments());
        assertEquals(List.of(original.getFirst(), original.getLast(), entry(2, "c"), entry(3, "d")), history.read());
    }

    @Test
    void onlyLatestRoundAndLastReviewOfImmediatelyPrecedingEditionCanPair() throws Exception {
        var history = new ReviewHistory(profile, "P");
        history.append(0, entry(1, "a"));
        history.append(1, entry(1, "b"));
        history.append(2, entry(2, "c"));
        history.append(3, entry(2, "d"));
        var snapshot = history.snapshot();
        for (var invalid : List.of(sheet(0, 4, "x"), sheet(1, 4, "x"), sheet(2, 3, "x"),
                sheet(3, 4, "x"), sheet(4, 4, "x"), sheet(2, 5, "x"), sheet(2, 4, "a"))) {
            assertThrows(IOException.class, () -> history.reassess(snapshot, invalid));
        }
        assertEquals(snapshot, history.snapshot());
        history.reassess(snapshot, sheet(2, 4, "x"));
        history.append(4, entry(4, "e"));
        var gap = history.snapshot();
        var skipped = new Reassessment(4, 5, result("P", "v2", "y", "新", "新", "新", "新"), "原文");
        assertThrows(IOException.class, () -> history.reassess(gap, skipped));
    }

    @Test
    void rejectsForeignOrMismatchedSheetsAndForgedSnapshotsWithoutChangingArchive() throws Exception {
        var history = history();
        var snapshot = history.snapshot();
        for (var invalid : List.of(result("Q", "v1", "x", "新", "新", "新", "新"),
                result("P", "v2", "x", "新", "新", "新", "新"),
                result("P", "v1", "x", "旧", "新", "新", "新"),
                result("P", "v1", "x", "新", "旧", "新", "新"),
                result("P", "v1", "x", "新", "新", "旧", "新"),
                result("P", "v1", "x", "新", "新", "新", "旧"))) {
            assertThrows(IOException.class, () -> history.reassess(snapshot, new Reassessment(1, 2, invalid, "原文")));
        }
        var fake = new Snapshot(snapshot.entries(), snapshot.digest(), List.of(sheet(1, 2, "x")));
        assertThrows(IOException.class, () -> history.append(fake, entry(2, "c")));
        assertThrows(IOException.class, () -> history.reassess(snapshot, new Reassessment(1, 2, null, "原文")));
        assertThrows(IOException.class, () -> history.reassess(snapshot, new Reassessment(1, 2, sheet(1, 2, "x").result(), " ")));
        assertEquals(snapshot, history.snapshot());
    }

    @Test
    void strictSchemasValidateReassessmentsEvenWithARecomputedChecksum() throws Exception {
        var history = history();
        String entries = JSON.writeValueAsString(history.read());
        String sheet = JSON.writeValueAsString(sheet(1, 2, "x"));
        String valid = "{\"schema\":2,\"entries\":" + entries + ",\"reassessments\":[" + sheet + "]}";
        for (String json : List.of(valid.replace("\"schema\":2", "\"schema\":1"),
                "{\"schema\":2,\"entries\":" + entries + "}", valid.replace("\"schema\":2", "\"schema\":3"),
                valid.replace("\"schema\":2", "\"schema\":1,\"schema\":2"), valid + "{}",
                valid.replace("\"currentRound\":2", "\"currentRound\":2.9"),
                valid.replace("\"previousRound\":1", "\"previousRound\":\"1\""),
                valid.replace(sheet, sheet + "," + sheet), valid.replace(sheet, "null"),
                valid.replace(JSON.writeValueAsString(sheet(1, 2, "x").form()), "42"),
                valid.replace(sheet, JSON.writeValueAsString(sheet(1, 2, "b"))))) {
            writeArchive(json);
            var bytes = Files.readAllBytes(file());
            assertThrows(IOException.class, history::snapshot);
            assertThrows(IOException.class, () -> history.append(2, entry(2, "c")));
            assertArrayEquals(bytes, Files.readAllBytes(file()));
        }
    }

    @Test
    void largeReassessmentPreservesEarlierRoundsAndStillRequiresAnExactSnapshot() throws Exception {
        var history = history();
        var before = history.snapshot();
        var longForm = "字".repeat(5_600_000) + "最后的复核依据";
        var invalid = new Reassessment(1, 2, sheet(1, 2, "b").result(), longForm);
        assertThrows(IOException.class, () -> history.reassess(before, invalid));
        assertEquals(before, history.snapshot());
        var large = new Reassessment(1, 2, sheet(1, 2, "x").result(), longForm);
        history.reassess(before, large);
        var reopened = new ReviewHistory(profile, "P").snapshot();
        assertEquals(before.entries(), reopened.entries());
        assertEquals(List.of(large), reopened.reassessments());
        assertNotEquals(before.digest(), reopened.digest());
        assertThrows(IOException.class, () -> history.append(before, entry(2, "c")));
        assertEquals(reopened, history.snapshot());
    }

    @Test
    void concurrentAppendAndReassessmentBothRequireTheSameUnchangedSnapshot() throws Exception {
        var history = history();
        var snapshot = history.snapshot();
        var start = new CountDownLatch(1);
        var side = sheet(1, 2, "x");
        try (var writers = Executors.newVirtualThreadPerTaskExecutor()) {
            var pending = List.of(true, false).stream().map(main -> writers.submit(() -> {
                var other = new ReviewHistory(profile, "P");
                start.await();
                try {
                    if (main) other.append(snapshot, entry(2, "c"));
                    else other.reassess(snapshot, side);
                    return true;
                } catch (IOException conflict) {
                    return false;
                }
            })).toList();
            start.countDown();
            boolean main = pending.getFirst().get();
            assertNotEquals(main, pending.getLast().get());
            assertEquals(main ? 3 : 2, history.read().size());
            assertEquals(main ? List.of() : List.of(side), history.snapshot().reassessments());
        }
    }
}
