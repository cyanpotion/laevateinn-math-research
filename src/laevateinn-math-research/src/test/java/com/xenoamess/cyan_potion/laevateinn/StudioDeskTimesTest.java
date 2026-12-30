package com.xenoamess.cyan_potion.laevateinn;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static com.xenoamess.cyan_potion.laevateinn.StudioDeskTimes.read;
import static com.xenoamess.cyan_potion.laevateinn.StudioDeskTimes.record;
import static java.nio.charset.StandardCharsets.US_ASCII;
import static org.junit.jupiter.api.Assertions.*;

class StudioDeskTimesTest {
    private static final String PAPER = "Private_Paper-1";
    private static final String MESSAGE = "56eef317-d0aa-4268-ab91-edcf20bebf9d";
    private static final Instant FIRST = Instant.parse("2026-11-04T12:34:56.123456789Z");
    @TempDir Path home;
    private Path profile;
    private Path collection;

    @BeforeEach void setup() throws IOException {
        profile = home.resolve("玩家");
        collection = Files.createDirectory(home.resolve("论文集"));
    }

    private Path onlyRecord() throws IOException {
        try (var files = Files.list(profile.resolve("desk-times"))) {
            var records = files.filter(file -> !file.endsWith(".profile.lock")).toList();
            assertEquals(1, records.size());
            return records.getFirst();
        }
    }

    @Test void noInferredHistoryAndRetriesLeaveTheOriginalTimeAndFileUntouched() throws IOException {
        assertTrue(read(profile, collection, PAPER).isEmpty());
        assertFalse(Files.exists(profile));
        record(profile, collection, PAPER, MESSAGE, FIRST);
        var snapshot = read(profile, collection, PAPER);
        assertEquals(Map.of(MESSAGE, FIRST), snapshot);
        assertThrows(UnsupportedOperationException.class, snapshot::clear);
        Path file = onlyRecord();
        assertTrue(file.getFileName().toString().matches("[0-9a-f]{64}\\.tsv"));
        String data = Files.readString(file);
        assertTrue(data.lines().findFirst().orElseThrow().matches("v1\t[0-9a-f]{64}"));
        assertEquals(MESSAGE + "\t" + FIRST + "\n", data.substring(data.indexOf('\n') + 1));
        Files.setLastModifiedTime(file, FileTime.from(Instant.parse("2020-01-01T00:00:00Z")));
        var stamp = Files.getLastModifiedTime(file);
        record(profile, collection, PAPER, MESSAGE, FIRST.plusSeconds(30));
        record(profile, collection, PAPER, MESSAGE, FIRST.minusSeconds(30));
        assertEquals(stamp, Files.getLastModifiedTime(file));
        assertEquals(data, Files.readString(file));
        record(profile, collection, PAPER, "another", FIRST.minusNanos(1));
        assertEquals(Map.of(MESSAGE, FIRST), snapshot);
        assertEquals(Map.of(MESSAGE, FIRST, "another", FIRST.minusNanos(1)), read(profile, collection, PAPER));
        try (var files = Files.list(collection)) {
            assertTrue(files.findAny().isEmpty());
        }
    }

    @Test void theSameMessageIdIsIndependentAcrossProfilesCollectionsAndPapers() throws IOException {
        Path other = home.resolve("other");
        Path shelf = Files.createDirectory(home.resolve("another"));
        record(profile, collection, PAPER, MESSAGE, FIRST);
        Path original = onlyRecord();
        Path copied = Files.createDirectories(other.resolve("desk-times")).resolve(original.getFileName());
        Files.copy(original, copied);
        assertTrue(read(other, collection, PAPER).isEmpty());
        record(other, collection, PAPER, MESSAGE, FIRST.plusSeconds(1));
        record(profile, shelf, PAPER, MESSAGE, FIRST.plusSeconds(2));
        record(profile, collection, "private_paper-1", MESSAGE, FIRST.plusSeconds(3));
        assertEquals(FIRST, read(profile, collection.resolve("."), PAPER).get(MESSAGE));
        assertEquals(FIRST.plusSeconds(1), read(other, collection, PAPER).get(MESSAGE));
        assertEquals(FIRST.plusSeconds(2), read(profile, shelf, PAPER).get(MESSAGE));
        assertEquals(FIRST.plusSeconds(3), read(profile, collection, "private_paper-1").get(MESSAGE));
        try (var files = Files.list(original.getParent())) {
            Path otherFile = files.filter(f -> f.toString().endsWith(".tsv") && !f.equals(original))
                    .findFirst().orElseThrow();
            Files.write(original, Files.readAllBytes(otherFile));
        }
        assertThrows(IOException.class, () -> read(profile, collection, PAPER));
        assertThrows(IOException.class, () -> record(profile, collection, PAPER, MESSAGE, FIRST));
    }

    @Test void invalidInputsNeverCreateARecord() throws IOException {
        for (String invalid : List.of("", "../paper", "x\ty", "id\n", "玩家正文", "x".repeat(97))) {
            assertThrows(IOException.class, () -> read(profile, collection, invalid));
            assertThrows(IOException.class, () -> record(profile, collection, invalid, MESSAGE, FIRST));
            assertThrows(IOException.class, () -> record(profile, collection, PAPER, invalid, FIRST));
        }
        assertThrows(IOException.class, () -> record(profile, collection, PAPER, MESSAGE, null));
        assertThrows(IOException.class, () -> record(profile, collection, PAPER, MESSAGE, Instant.MAX));
        assertThrows(IOException.class, () -> record(profile, home.resolve("missing"), PAPER, MESSAGE, FIRST));
        assertThrows(IOException.class, () -> record(profile.resolve("../x"), collection, PAPER, MESSAGE, FIRST));
        assertThrows(IOException.class, () -> record(collection, collection, PAPER, MESSAGE, FIRST));
        assertFalse(Files.exists(profile));
        assertFalse(Files.exists(collection.resolve("desk-times")));
    }

    @Test void corruptionAndMalformedRowsAreNeverOverwritten() throws IOException {
        record(profile, collection, PAPER, MESSAGE, FIRST);
        Path file = onlyRecord();
        String data = Files.readString(file);
        var broken = new ArrayList<>(List.of("", data.stripTrailing(), data.replace("v1\t", "v2\t"),
                data.replace(FIRST.toString(), FIRST.plusSeconds(1).toString())));
        String scope = file.getFileName().toString().replace(".tsv", "");
        for (String body : List.of("x\tbad\n", "x\t" + Instant.MIN + "\n", "x\t2026-01-01T00:00:00.000Z\n",
                "x\t" + FIRST + "\textra\n",
                ("x\t" + FIRST + "\n").repeat(2), "../x\t" + FIRST + "\n")) {
            String checksum = StudioReadTools.hash((scope + "\n" + body).getBytes(US_ASCII));
            broken.add("v1\t" + checksum + "\n" + body);
        }
        for (String invalid : broken) {
            Files.writeString(file, invalid);
            assertThrows(IOException.class, () -> read(profile, collection, PAPER));
            assertThrows(IOException.class, () -> record(profile, collection, PAPER, "next", FIRST));
            assertEquals(invalid, Files.readString(file));
        }
    }

    @Test void concurrentWindowsPreserveEveryDistinctReceipt() throws Exception {
        record(profile, collection, PAPER, MESSAGE, FIRST);
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var tasks = new ArrayList<Future<Void>>();
            for (int i = 1; i <= 8; i++) {
                int index = i;
                tasks.add(workers.submit(() -> {
                    record(profile, collection, PAPER, "id-" + index, FIRST.plusNanos(index));
                    record(profile, collection, PAPER, MESSAGE, FIRST.plusNanos(index));
                    return null;
                }));
            }
            for (var task : tasks) task.get(20, TimeUnit.SECONDS);
        }
        var saved = read(profile, collection, PAPER);
        assertEquals(9, saved.size());
        assertEquals(FIRST, saved.get(MESSAGE));
        for (int i = 1; i <= 8; i++) assertEquals(FIRST.plusNanos(i), saved.get("id-" + i));
    }
}
