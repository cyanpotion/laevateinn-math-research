package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.StudioDeskResume.Entry;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;

import static com.xenoamess.cyan_potion.laevateinn.StudioDeskResume.forget;
import static com.xenoamess.cyan_potion.laevateinn.StudioDeskResume.read;
import static com.xenoamess.cyan_potion.laevateinn.StudioDeskResume.remember;
import static com.xenoamess.cyan_potion.laevateinn.StudioExecution.Mode.CODEX;
import static com.xenoamess.cyan_potion.laevateinn.StudioExecution.Mode.DIRECT;
import static java.nio.charset.StandardCharsets.US_ASCII;
import static org.junit.jupiter.api.Assertions.*;

class StudioDeskResumeTest {
    private static final Instant START = Instant.parse("2026-12-30T20:00:00.123456789Z");
    private static final UUID OWNER = UUID.randomUUID();
    private static final Entry FIRST = new Entry("first-paper", OWNER, CODEX, 0, START);
    private static final Entry SECOND = new Entry("second_paper", OWNER, DIRECT, 100, START.plusSeconds(1));
    @TempDir Path profile;
    @TempDir Path shelf;

    @Test void aDeferredOpeningKeepsItsScopeBesideAnAlreadyRunningPaper() throws IOException {
        var pending = new Entry(FIRST.paperId(), OWNER, CODEX, 0, START, "a".repeat(64));
        remember(profile, shelf, SECOND);
        remember(profile, shelf, pending);
        assertEquals(List.of(SECOND, pending), read(profile, shelf));
        remember(profile, shelf, FIRST);
        assertEquals(List.of(SECOND, FIRST), read(profile, shelf));
        assertThrows(IllegalArgumentException.class, () -> new Entry("other", OWNER, CODEX, 70, START, "draft"));
    }

    @Test void oldProfilesDoNotEnrollPapersAndOnlyExplicitStartsSurviveRestart() throws IOException {
        Path absent = profile.resolve("empty");
        assertTrue(read(absent, shelf).isEmpty());
        assertFalse(Files.exists(absent));
        Files.createDirectory(shelf.resolve("old"));
        Files.writeString(profile.resolve("send-accounts.json"), "{\"old\":\"" + OWNER + "\"}");
        assertTrue(read(profile, shelf).isEmpty());
        assertFalse(Files.exists(profile.resolve("desk-resume")));

        remember(profile, shelf, FIRST);
        remember(profile, shelf, SECOND);
        Object original = RecoveryFiles.fileKey(index(profile));
        remember(profile, shelf, FIRST);
        assertEquals(original, RecoveryFiles.fileKey(index(profile)));
        var interrupted = read(profile, shelf);
        assertEquals(List.of(FIRST, SECOND), interrupted);
        assertThrows(UnsupportedOperationException.class, interrupted::clear);
        var next = new Entry(FIRST.paperId(), UUID.randomUUID(), DIRECT, 73, START.plusSeconds(2));
        remember(profile, shelf, next);
        assertEquals(List.of(next, SECOND), read(profile, shelf));
        forget(profile, shelf, next.paperId());
        forget(profile, shelf, next.paperId());
        assertEquals(List.of(SECOND), read(profile, shelf));
        forget(profile, shelf, SECOND.paperId());
        assertTrue(read(profile, shelf).isEmpty());
        assertEquals(1, Files.readAllLines(index(profile)).size());
    }

    @Test void onlyTheBoundIdentifiersAndStartSettingsAreStored() throws IOException {
        remember(profile, shelf, FIRST);
        Path path = index(profile);
        assertTrue(path.getFileName().toString().matches("[0-9a-f]{64}\\.tsv"));
        var lines = Files.readAllLines(path);
        assertEquals(2, lines.size());
        assertTrue(lines.getFirst().matches("v1\t[0-9a-f]{64}"));
        assertEquals("first-paper\t" + OWNER + "\tCODEX\t0\t" + START, lines.getLast());
    }

    @Test void profileAndCollectionAreBothBoundEvenIfAFileIsCopied(@TempDir Path other) throws IOException {
        Path anotherShelf = shelf.resolve("另一论文库");
        remember(profile, shelf, FIRST);
        byte[] original = Files.readAllBytes(index(profile));
        assertEquals(List.of(FIRST), read(profile.resolve("."), shelf.resolve("unused/..")));
        assertTrue(read(other, shelf).isEmpty());
        assertTrue(read(profile, anotherShelf).isEmpty());
        remember(other, shelf, SECOND);
        remember(profile, anotherShelf, SECOND);
        assertFalse(Files.exists(anotherShelf));
        assertEquals(List.of(FIRST), read(profile, shelf));
        assertEquals(List.of(SECOND), read(profile, anotherShelf));
        Files.write(index(other), original);
        assertThrows(IOException.class, () -> read(other, shelf));
        assertThrows(IOException.class, () -> remember(other, shelf, FIRST));
        assertThrows(IOException.class, () -> forget(other, shelf, SECOND.paperId()));
        assertArrayEquals(original, Files.readAllBytes(index(other)));
    }

    @Test void invalidSettingsAndOverlappingLocationsCannotCreateRecords() {
        for (String id : List.of("", "../bad", "a\tb", "a\nb", "x".repeat(97))) {
            assertThrows(IllegalArgumentException.class, () -> new Entry(id, OWNER, CODEX, 70, START));
            assertThrows(IOException.class, () -> forget(profile, shelf, id));
        }
        for (int goal : List.of(-1, 101)) {
            assertThrows(IllegalArgumentException.class, () -> new Entry("a", OWNER, CODEX, goal, START));
        }
        assertThrows(IllegalArgumentException.class, () -> new Entry("a", null, CODEX, 70, START));
        assertThrows(IllegalArgumentException.class, () -> new Entry("a", OWNER, null, 70, START));
        assertThrows(IllegalArgumentException.class, () -> new Entry("a", OWNER, CODEX, 70, null));
        assertThrows(IOException.class, () -> remember(profile, profile, FIRST));
        assertThrows(IOException.class, () -> remember(profile, profile.resolve("desk-resume"), FIRST));
        assertFalse(Files.exists(profile.resolve("desk-resume")));
    }

    @Test void damagedOrAmbiguousIndexIsNeverPartiallyResumedOrReplaced() throws IOException {
        remember(profile, shelf, FIRST);
        Path file = index(profile);
        String original = Files.readString(file);
        String scope = file.getFileName().toString().split("\\.")[0];
        String row = original.substring(original.indexOf('\n') + 1);
        Files.writeString(file, original.replace("\t0\t", "\t1\t"));
        assertThrows(IOException.class, () -> read(profile, shelf));
        for (String body : List.of(row + row, row.stripTrailing(), row.replace("CODEX", "UNKNOWN"),
                row.replace("\t0\t", "\t00\t"), row.replace("\t0\t", "\t101\t"),
                row.replace(OWNER.toString(), "1-1-1-1-1"), row.replace(START.toString(), "invalid"))) {
            byte[] bytes = (scope + "\0" + body).getBytes(US_ASCII);
            String hash = StudioReadTools.hash(bytes);
            String damaged = "v1\t" + hash + "\n" + body;
            Files.writeString(file, damaged);
            assertThrows(IOException.class, () -> read(profile, shelf));
            assertThrows(IOException.class, () -> remember(profile, shelf, SECOND));
            assertThrows(IOException.class, () -> forget(profile, shelf, FIRST.paperId()));
            assertEquals(damaged, Files.readString(file));
        }
    }

    @Test void parallelStartsDoNotLoseEachOther() throws Exception {
        var entries = IntStream.range(0, 12).mapToObj(i -> new Entry("paper" + i, OWNER, CODEX, i, START)).toList();
        try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            var writes = entries.stream().map(entry -> threads.submit(() -> {
                remember(profile, shelf, entry);
                return null;
            })).toList();
            for (var write : writes) write.get();
        }
        assertEquals(Set.copyOf(entries), Set.copyOf(read(profile, shelf)));
    }

    private static Path index(Path player) throws IOException {
        try (var files = Files.list(player.resolve("desk-resume"))) {
            var records = files.filter(path -> path.toString().endsWith(".tsv")).toList();
            assertEquals(1, records.size());
            return records.getFirst();
        }
    }
}
