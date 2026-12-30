package com.xenoamess.cyan_potion.laevateinn.career;

import com.xenoamess.cyan_potion.laevateinn.career.AchievementLedger.Unlock;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.*;

class AchievementLedgerTest {
    private static final Instant FIRST = Instant.parse("2026-12-30T16:30:00.123456789Z");
    private static final String ORIGINAL = """
            {"schema":1,"achievements":[
              {"id":"future.v2-new_badge","unlockedAt":"2026-12-30T16:30:00.123456789Z","backfilled":true}]}
            """;

    @Test void readingAndEmptyObservationsLeaveAnAbsentProfileUntouched(@TempDir Path root) throws IOException {
        Path profile = root.resolve("absent");
        var ledger = new AchievementLedger(profile);
        assertTrue(ledger.read().isEmpty());
        assertTrue(ledger.unlock(Set.of(), FIRST, true).isEmpty());
        assertFalse(Files.exists(profile));
    }

    @Test void firstRegistrationAndBackfillSurviveReopenAndClockRollback(@TempDir Path profile) throws IOException {
        var local = OffsetDateTime.parse("2026-12-31T00:30:00.123456789+08:00");
        var first = new AchievementLedger(profile).unlock(Set.of("FIRST_PAPER"), local.toInstant(), true);
        assertEquals(Map.of("FIRST_PAPER", new Unlock(FIRST, true)), first);
        Path file = profile.resolve("career/achievements.json");
        var saved = ShelfLedger.JSON.readTree(Files.readAllBytes(file));
        assertEquals(1, saved.path("schema").intValue());
        assertEquals("FIRST_PAPER", saved.at("/achievements/0/id").textValue());
        assertEquals(FIRST.toString(), saved.at("/achievements/0/unlockedAt").textValue());
        assertTrue(saved.at("/achievements/0/backfilled").booleanValue());
        var reopened = new AchievementLedger(profile);
        var second = reopened.unlock(Set.of("FIRST_PAPER", "GOLD_CARD"), FIRST.minusSeconds(90));
        assertEquals(Map.of("FIRST_PAPER", new Unlock(FIRST, true),
                "GOLD_CARD", new Unlock(FIRST.minusSeconds(90), false)), second);
        assertEquals(second, new AchievementLedger(profile).read());
        assertEquals(1, first.size());
        assertThrows(UnsupportedOperationException.class, second::clear);
    }

    @Test void unknownIdentifiersSurviveAndRepeatedUnlocksNeedNoWriteAccess(@TempDir Path profile)
            throws IOException {
        Path career = Files.createDirectory(profile.resolve("career"));
        Path file = Files.writeString(career.resolve("achievements.json"), ORIGINAL);
        Files.setLastModifiedTime(file, FileTime.from(Instant.EPOCH));
        var before = Files.getLastModifiedTime(file);
        var ledger = new AchievementLedger(profile);
        var expected = Map.of("future.v2-new_badge", new Unlock(FIRST, true));
        assertEquals(expected, ledger.read());
        assertEquals(expected, ledger.unlock(expected.keySet(), FIRST.plusSeconds(120)));
        assertEquals(before, Files.getLastModifiedTime(file));
        assertEquals(ORIGINAL, Files.readString(file));
        Path lock = career.resolve(".profile.lock");
        assertFalse(Files.exists(lock));
        // Deny the write path deterministically, even when the test runs with elevated privileges.
        Files.createDirectory(lock);
        assertEquals(expected, ledger.unlock(expected.keySet(), FIRST));
        assertThrows(IOException.class, () -> ledger.unlock(Set.of("ACCEPTED"), FIRST));
        assertEquals(ORIGINAL, Files.readString(file));
        Files.delete(lock);
        var updated = ledger.unlock(Set.of("ACCEPTED"), FIRST, false);
        assertEquals(expected.get("future.v2-new_badge"), updated.get("future.v2-new_badge"));
        assertEquals(updated, new AchievementLedger(profile).read());
    }

    @Test void invalidBatchDoesNotPartiallyUnlock(@TempDir Path root) throws IOException {
        Path profile = root.resolve("absent");
        var ledger = new AchievementLedger(profile);
        for (String invalid : List.of("", " ", "../other", "bad\nid", "x..y")) {
            assertThrows(IllegalArgumentException.class, () -> ledger.unlock(Set.of("GOLD_CARD", invalid), FIRST));
        }
        assertFalse(Files.exists(profile));
    }

    @Test void malformedOrNewerRecordsAreNeverReplaced(@TempDir Path profile) throws IOException {
        Path file = Files.createDirectory(profile.resolve("career")).resolve("achievements.json");
        var ledger = new AchievementLedger(profile);
        String entry = ORIGINAL.substring(ORIGINAL.indexOf("{\"id\""), ORIGINAL.indexOf(']'));
        for (String damaged : List.of("", "null", "{", ORIGINAL + "{}", ORIGINAL.replace("1,", "2,"),
                ORIGINAL.replace("1,", "\"1\","), ORIGINAL.replace("1,", "1.1,"),
                ORIGINAL.replace("1,", "1,\"schema\":1,"), ORIGINAL.replace(entry, entry + "," + entry),
                ORIGINAL.replace(entry, "null"), ORIGINAL.replace("future.v2-new_badge", "../bad"),
                ORIGINAL.replace("\"future.v2-new_badge\"", "42"), ORIGINAL.replace("true", "\"true\""),
                ORIGINAL.replace(",\"backfilled\":true", ""), ORIGINAL.replace("true", "null"),
                ORIGINAL.replace("true", "true,\"extra\":0"), ORIGINAL.replace("12-30T", "02-30T"),
                ORIGINAL.replace("Z\"", "\""), ORIGINAL.replace("Z\"", "+05:00\""))) {
            Files.writeString(file, damaged);
            assertThrows(IOException.class, ledger::read);
            assertThrows(IOException.class, () -> ledger.unlock(Set.of("ACCEPTED"), FIRST));
            assertEquals(damaged, Files.readString(file));
        }
    }

    @Test void simultaneousWindowsMergeDifferentIdsAndAgreeOnTheSharedFirstObservation(@TempDir Path profile)
            throws Exception {
        int writers = 8;
        var start = new CountDownLatch(1);
        var results = new ArrayList<Future<Map<String, Unlock>>>();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < writers; i++) {
                int n = i;
                results.add(pool.submit(() -> {
                    var window = new AchievementLedger(profile);
                    start.await();
                    return window.unlock(Set.of("shared", "badge_" + n), FIRST.plusSeconds(n), n % 2 == 0);
                }));
            }
            start.countDown();
            for (var result : results) result.get();
        }
        var saved = new AchievementLedger(profile).read();
        assertEquals(writers + 1, saved.size());
        for (int i = 0; i < writers; i++) {
            assertEquals(new Unlock(FIRST.plusSeconds(i), i % 2 == 0), saved.get("badge_" + i));
            assertEquals(saved.get("shared"), results.get(i).get().get("shared"));
        }
        assertTrue(saved.entrySet().stream().anyMatch(entry ->
                entry.getKey().startsWith("badge_") && entry.getValue().equals(saved.get("shared"))));
    }
}
