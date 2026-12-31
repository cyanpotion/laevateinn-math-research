package com.xenoamess.cyan_potion.laevateinn.budget;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.zip.CRC32C;

import static com.xenoamess.cyan_potion.laevateinn.budget.BudgetLog.UNLIMITED;
import static com.xenoamess.cyan_potion.laevateinn.budget.BudgetVolumes.ROWS;
import static com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.*;
import static org.junit.jupiter.api.Assertions.*;

final class BudgetVolumesTest {
    @TempDir Path profile;
    private static final String PAPER = "p".repeat(96), MODEL = "m".repeat(96);
    private static final UUID OWNER = UUID.randomUUID();
    private static final Clock CLOCK = Clock.fixed(Instant.EPOCH.plusSeconds(5), ZoneOffset.UTC);
    private static final Usage DONE = new Usage(Outcome.COMPLETED, 3, 2);
    private static final Usage UNKNOWN = new Usage(Outcome.UNKNOWN, -1, -1);

    private Path head() {
        return profile.resolve("research-budget/requests.bin");
    }

    private List<Path> volumes() throws IOException {
        try (var files = Files.list(head().getParent())) {
            return files.filter(path -> path.getFileName().toString().startsWith("requests-volume-")).sorted().toList();
        }
    }

    private static Request post(int i) {
        return BudgetLog.request(OWNER, PAPER, 4, false, MODEL, new UUID(1, i));
    }

    private static ArrayList<Receipt> history(int count) {
        var rows = new ArrayList<Receipt>();
        for (int i = 0; i < count; i++) {
            var start = i < ROWS ? Instant.EPOCH : Instant.EPOCH.plusSeconds(1);
            rows.add(new Receipt(post(i), start, Instant.EPOCH.plusSeconds(3), DONE));
        }
        return rows;
    }

    @Test void beyondSixteenMiBReplaysIntervalsReconnectsAndLimitsOnceAcrossAllVolumes() throws Exception {
        int n = ROWS * 4 + 1;
        var rows = history(n);
        rows.set(ROWS - 1, new Receipt(post(ROWS - 1), Instant.EPOCH, Instant.EPOCH.plusSeconds(1), UNKNOWN));
        rows.set(ROWS, new Receipt(post(ROWS), Instant.EPOCH.plusSeconds(1), Instant.EPOCH.plusSeconds(4), DONE,
                UUID.fromString(post(ROWS - 1).requestId())));
        var limit = new Limits(1, n + 1, Duration.ofMinutes(1));
        var log = new BudgetLog(UUID.randomUUID(), UNLIMITED, Map.of(PAPER, limit), rows);
        log.replace(profile, BudgetLog.load(profile));
        var archived = volumes();
        assertEquals(4, archived.size());
        long size = 0;
        for (var volume : archived) {
            assertTrue(Files.size(volume) < 16 * 1024 * 1024);
            size += Files.size(volume);
        }
        assertTrue(size > 16 * 1024 * 1024);
        var loaded = BudgetLog.load(profile);
        assertEquals(log, loaded);
        var budget = new ResearchBudget(loaded.room(), loaded.receipts(), CLOCK);
        budget.bind(PAPER, post(0).owner());
        budget.limit(Scope.paper(PAPER), loaded.papers().get(PAPER));
        var expected = new Summary(0, n, 0, 1, Duration.ofSeconds(4), (n - 1) * 3L, (n - 1) * 2L, 1, 1);
        for (var scope : List.of(Scope.ROOM, Scope.paper(PAPER), Scope.registration(OWNER), Scope.workspace("unreported"))) {
            assertEquals(expected, budget.summary(scope));
        }
        assertEquals(Reason.DUPLICATE, assertThrows(Denied.class, () -> budget.begin(post(0))).reason());
        var ticket = budget.begin(post(n));
        var checkpoint = new BudgetLog(log.revision(), log.room(), log.papers(), budget.checkpoint());
        checkpoint.replace(profile, loaded);
        assertEquals(archived, volumes());
        assertEquals(UNKNOWN, BudgetLog.load(profile).receipts().getLast().usage());
        assertTrue(ticket.finish(DONE));
        assertTrue(budget.settle(post(ROWS - 1), DONE));
        assertFalse(budget.settle(post(ROWS - 1), DONE));
        var resolved = new BudgetLog(log.revision(), log.room(), log.papers(), budget.checkpoint());
        resolved.replace(profile, checkpoint);
        assertEquals(archived.size() + 1, volumes().size());
        assertThrows(IOException.class, () -> checkpoint.replace(profile, loaded));
        var current = BudgetLog.load(profile);
        assertEquals(resolved, current);
        var restored = new ResearchBudget(current.room(), current.receipts(), CLOCK);
        assertEquals((n + 1) * 3L, restored.summary(Scope.ROOM).inputTokens());
        restored.bind(PAPER, post(0).owner());
        restored.limit(Scope.paper(PAPER), current.papers().get(PAPER));
        assertEquals(Reason.REQUESTS, assertThrows(Denied.class, () -> restored.begin(post(n + 1))).reason());
    }

    @Test void missingOrChangedArchiveCannotBeRecreatedFromMemoryOrResetUsage() throws Exception {
        var rows = history(ROWS + 1);
        var initial = BudgetLog.load(profile);
        var original = new BudgetLog(UUID.randomUUID(), UNLIMITED, Map.of(), rows);
        original.replace(profile, initial);
        byte[] index = Files.readAllBytes(head());
        Path archive = volumes().getFirst();
        byte[] bytes = Files.readAllBytes(archive);
        rows.add(new Receipt(post(ROWS + 1), CLOCK.instant(), CLOCK.instant(), UNKNOWN));
        var next = new BudgetLog(original.revision(), original.room(), original.papers(), rows);
        Files.delete(archive);
        assertThrows(IOException.class, () -> BudgetLog.load(profile));
        assertThrows(IOException.class, () -> next.replace(profile, original));
        assertFalse(Files.exists(archive));
        byte[] damaged = bytes.clone();
        damaged[0] ^= 1;
        Files.write(archive, damaged);
        assertThrows(IOException.class, () -> BudgetLog.load(profile));
        assertThrows(IOException.class, () -> next.replace(profile, original));
        assertArrayEquals(damaged, Files.readAllBytes(archive));
        assertArrayEquals(index, Files.readAllBytes(head()));
        Files.write(archive, bytes);
        Files.delete(head());
        assertThrows(IOException.class, () -> BudgetLog.load(profile));
        assertThrows(IOException.class, () -> next.replace(profile, initial));
        Files.write(head(), index);
        next.replace(profile, BudgetLog.load(profile));
        assertEquals(next, BudgetLog.load(profile));
    }

    @Test void conflictingRequestIdInAnotherVolumeCannotInvalidateTheLastCheckpoint() throws Exception {
        var rows = history(ROWS);
        var log = new BudgetLog(UUID.randomUUID(), UNLIMITED, Map.of(), rows);
        log.replace(profile, BudgetLog.load(profile));
        assertTrue(volumes().isEmpty());
        rows.add(new Receipt(post(0), CLOCK.instant(), CLOCK.instant(), UNKNOWN));
        var duplicate = new BudgetLog(log.revision(), log.room(), log.papers(), rows);
        assertThrows(IOException.class, () -> duplicate.replace(profile, log));
        assertEquals(log, BudgetLog.load(profile));
        assertTrue(volumes().isEmpty());
        rows.set(ROWS, new Receipt(post(ROWS), CLOCK.instant(), CLOCK.instant(), UNKNOWN,
                UUID.fromString(post(ROWS - 1).requestId())));
        var next = new BudgetLog(log.revision(), log.room(), log.papers(), rows);
        next.replace(profile, log);
        assertEquals(1, volumes().size());
        assertEquals(next, BudgetLog.load(profile));
    }

    @Test void largeV1PoliciesUpgradeAndInterruptedArchiveStagingDoesNotPublishTheNextSnapshot() throws Exception {
        var policies = new TreeMap<String, Limits>();
        for (int i = 0; i <= ROWS; i++) policies.put("p" + i, new Limits(1, i, Duration.ofMinutes(2)));
        var revision = UUID.randomUUID();
        var bytes = new ByteArrayOutputStream();
        try (var out = new DataOutputStream(bytes)) {
            out.writeInt(0x52425101);
            out.writeLong(revision.getMostSignificantBits());
            out.writeLong(revision.getLeastSignificantBits());
            for (int i = 0; i < 3; i++) out.writeInt(Integer.MAX_VALUE);
            out.writeInt(policies.size());
            for (var entry : policies.entrySet()) {
                out.writeUTF(entry.getKey());
                out.writeInt(1);
                out.writeInt(entry.getValue().requests());
                out.writeInt(2);
            }
            out.writeInt(0);
            var crc = new CRC32C();
            crc.update(bytes.toByteArray());
            out.writeInt((int) crc.getValue());
        }
        Files.createDirectories(head().getParent());
        Files.write(head(), bytes.toByteArray());
        var old = BudgetLog.load(profile);
        assertEquals(policies, old.papers());
        var next = new BudgetLog(revision, UNLIMITED, policies, history(1));
        next.replace(profile, old);
        assertEquals(next, BudgetLog.load(profile));
        var archived = volumes();
        assertEquals(1, archived.size());
        // Simulate a crash after the volume was persisted but before the head was replaced.
        Files.write(head(), bytes.toByteArray());
        assertEquals(old, BudgetLog.load(profile));
        next.replace(profile, old);
        assertEquals(archived, volumes());
        assertEquals(next, BudgetLog.load(profile));
    }
}
