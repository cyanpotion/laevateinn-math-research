package com.xenoamess.cyan_potion.laevateinn.provider.workspace;

import com.xenoamess.cyan_potion.laevateinn.provider.workspace.ReviewCheckpoint.Sheet;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Executors;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class ReviewCheckpointTest {
    private static final String ID = "private-paper";
    private static final String ACCOUNT = UUID.randomUUID().toString();
    private static final String MODE = "DIRECT";
    private static final String BASIS = "b".repeat(64);
    private static final String OTHER = "a".repeat(64);
    private static final Instant START = Instant.parse("2026-01-02T03:04:05.123456789Z");
    private static final Sheet FIRST = new Sheet(UUID.randomUUID(), "  private 答复 𝔸\0\r\n下一行  ",
            List.of("private source", "private source", "网址\n🔬"), START, START.plusNanos(7));
    private static final Sheet SECOND = new Sheet(UUID.randomUUID(), "second private response", List.of(), START, START);
    @TempDir Path profile;

    private void save(String basis, Sheet sheet) throws IOException {
        ReviewCheckpoint.save(profile, ID, ACCOUNT, MODE, basis, sheet);
    }

    private Optional<Sheet> load(String basis, UUID request) throws IOException {
        return ReviewCheckpoint.load(profile, ID, ACCOUNT, MODE, basis, request);
    }

    private boolean clear(String basis, UUID request) throws IOException {
        return ReviewCheckpoint.clear(profile, ID, ACCOUNT, MODE, basis, request);
    }

    private Path record(Path root) throws IOException {
        try (var files = Files.list(root.resolve("review-checkpoints"))) {
            var slots = files.filter(path -> path.toString().endsWith(".bin")).toList();
            assertEquals(1, slots.size());
            return slots.getFirst();
        }
    }

    private void refused(Executable operation) {
        var failure = assertThrows(IOException.class, operation);
        assertNull(failure.getCause());
        assertEquals(0, failure.getSuppressed().length);
        for (var value : List.of("private", ID, ACCOUNT, MODE, BASIS, FIRST.request().toString(), profile.toString()))
            assertFalse(failure.toString().contains(value));
    }

    @Test void scoringAndBlindCitationEvidenceHaveDisjointSlotsEvenForTheSameRequest() throws Exception {
        save(BASIS, FIRST);
        assertTrue(ReviewCheckpoint.load(profile, ID, ACCOUNT, MODE, 6, BASIS, FIRST.request()).isEmpty());
        var blind = new Sheet(FIRST.request(), "blind", FIRST.sources(), FIRST.started(), FIRST.ended());
        ReviewCheckpoint.save(profile, ID, ACCOUNT, MODE, 6, BASIS, blind);
        assertEquals(blind, ReviewCheckpoint.load(profile, ID, ACCOUNT, MODE, 6, BASIS, FIRST.request()).orElseThrow());
        assertTrue(ReviewCheckpoint.load(profile, ID, UUID.randomUUID().toString(), MODE, 6, BASIS, FIRST.request()).isEmpty());
        assertTrue(ReviewCheckpoint.load(profile, ID, ACCOUNT, MODE + "2", 6, BASIS, FIRST.request()).isEmpty());
        assertTrue(ReviewCheckpoint.load(profile, ID, ACCOUNT, MODE, 6, "d".repeat(64), FIRST.request()).isEmpty());
        refused(() -> ReviewCheckpoint.save(profile, ID, ACCOUNT, MODE, 4, BASIS, blind));
        assertTrue(ReviewCheckpoint.clear(profile, ID, ACCOUNT, MODE, 6, BASIS, FIRST.request()));
        assertTrue(ReviewCheckpoint.load(profile, ID, ACCOUNT, MODE, 6, BASIS, FIRST.request()).isEmpty());
        assertEquals(FIRST, load(BASIS, FIRST.request()).orElseThrow());
    }

    @Test void opaqueSingleSlotKeepsExactTextSourcesAndNanosecondsOnlyForThisBinding() throws Exception {
        assertTrue(load(BASIS, FIRST.request()).isEmpty());
        assertTrue(Files.notExists(profile.resolve("review-checkpoints")));
        var sources = new ArrayList<>(FIRST.sources());
        var sheet = new Sheet(FIRST.request(), FIRST.text(), sources, FIRST.started(), FIRST.ended());
        sources.clear();
        save(BASIS, sheet);
        assertEquals(FIRST, load(BASIS, FIRST.request()).orElseThrow());
        assertThrows(UnsupportedOperationException.class, () -> sheet.sources().clear());
        var file = record(profile);
        var original = RecoveryFiles.fileKey(file);
        assertTrue(file.getFileName().toString().matches("[a-f0-9]{64}\\.bin"));
        var raw = new String(Files.readAllBytes(file), UTF_8);
        for (String value : List.of(ID, ACCOUNT, MODE, BASIS, FIRST.request().toString(), profile.toString()))
            assertFalse(raw.contains(value));
        assertEquals("ReviewCheckpoint.Sheet[private]", sheet.toString());
        assertTrue(load(OTHER, FIRST.request()).isEmpty());
        assertTrue(load(BASIS, SECOND.request()).isEmpty());
        assertTrue(ReviewCheckpoint.load(profile, ID + "-b", ACCOUNT, MODE, BASIS, FIRST.request()).isEmpty());
        assertTrue(ReviewCheckpoint.load(profile, ID, ACCOUNT, "CODEX", BASIS, FIRST.request()).isEmpty());
        assertTrue(ReviewCheckpoint.load(profile, ID, UUID.randomUUID().toString(), MODE, BASIS, FIRST.request()).isEmpty());
        assertEquals(original, RecoveryFiles.fileKey(file));

        var other = profile.resolve("other-private-profile");
        assertTrue(ReviewCheckpoint.load(other, ID, ACCOUNT, MODE, BASIS, FIRST.request()).isEmpty());
        assertTrue(Files.notExists(other));
        ReviewCheckpoint.save(other, ID, ACCOUNT, MODE, BASIS, FIRST);
        Files.write(record(other), Files.readAllBytes(file));
        refused(() -> ReviewCheckpoint.load(other, ID, ACCOUNT, MODE, BASIS, FIRST.request()));
        refused(() -> ReviewCheckpoint.save(other, ID, ACCOUNT, MODE, OTHER, SECOND));
        refused(() -> ReviewCheckpoint.clear(other, ID, ACCOUNT, MODE, BASIS, FIRST.request()));
    }

    @Test void staleClearsCannotRemoveTheReplacementAndAnExactClearErasesThePayload() throws Exception {
        save(BASIS, FIRST);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var stale = pool.submit(() -> clear(BASIS, FIRST.request()));
            var fresh = pool.submit(() -> { save(OTHER, SECOND); return null; });
            stale.get();
            fresh.get();
        }
        assertEquals(SECOND, load(OTHER, SECOND.request()).orElseThrow());
        assertTrue(load(BASIS, FIRST.request()).isEmpty());
        var file = record(profile);
        var original = RecoveryFiles.fileKey(file);
        assertFalse(clear(BASIS, SECOND.request()));
        assertFalse(clear(OTHER, FIRST.request()));
        assertEquals(original, RecoveryFiles.fileKey(file));
        assertTrue(clear(OTHER, SECOND.request()));
        assertTrue(load(OTHER, SECOND.request()).isEmpty());
        assertFalse(clear(OTHER, SECOND.request()));
        assertTrue(Files.readString(file, UTF_8).matches("review-checkpoint-v1\\t[a-f0-9]{64}\\t[a-f0-9]{64}\\n"));
        save(BASIS, FIRST);
        assertEquals(FIRST, load(BASIS, FIRST.request()).orElseThrow());
    }

    @Test void invalidInputAndFileAliasesNeverReplaceAnExistingRecord() throws Exception {
        save(BASIS, FIRST);
        var file = record(profile);
        var original = Files.readAllBytes(file);
        refused(() -> save("A".repeat(64), SECOND));
        refused(() -> load("private", FIRST.request()));
        refused(() -> clear(BASIS, null));
        refused(() -> ReviewCheckpoint.save(profile, ID, "private", MODE, BASIS, FIRST));
        refused(() -> ReviewCheckpoint.save(profile, ID + "\0", ACCOUNT, MODE, BASIS, FIRST));
        refused(() -> ReviewCheckpoint.save(profile, ID, ACCOUNT, "\ud800", BASIS, FIRST));
        refused(() -> save(BASIS, new Sheet(FIRST.request(), "private\ud800", List.of(), START, START)));
        refused(() -> save(BASIS, new Sheet(FIRST.request(), "private", List.of("\ud800"), START, START)));
        refused(() -> save(BASIS, new Sheet(FIRST.request(), "private", List.of(), START, START.minusNanos(1))));
        Files.createLink(profile.resolve("private-link"), file);
        refused(() -> load(BASIS, FIRST.request()));
        refused(() -> save(OTHER, SECOND));
        refused(() -> clear(BASIS, FIRST.request()));
        assertArrayEquals(original, Files.readAllBytes(file));
    }

    @Test void brokenLengthsTruncationAndInvalidUtf8AreRejectedEvenOnARequestMiss() throws Exception {
        save(BASIS, FIRST);
        var file = record(profile);
        byte[] original = Files.readAllBytes(file);
        String key = file.getFileName().toString().replace(".bin", "");
        int body = ("review-checkpoint-v1\t" + key + "\t").length() + 65;
        byte[] length = original.clone(), malformed = original.clone();
        ByteBuffer.wrap(length).putInt(body, Integer.MAX_VALUE);
        malformed[malformed.length - 1] = (byte) 0xff;
        for (byte[] changed : List.of(length, malformed)) {
            var digest = MessageDigest.getInstance("SHA-256");
            digest.update((key + "\n").getBytes(UTF_8));
            digest.update(changed, body, changed.length - body);
            ByteBuffer.wrap(changed).position(body - 65).put(HexFormat.of().formatHex(digest.digest()).getBytes(UTF_8));
        }
        for (byte[] data : List.of(new byte[0], Arrays.copyOf(original, original.length - 1), length, malformed)) {
            Files.write(file, data);
            refused(() -> load(BASIS, FIRST.request()));
            refused(() -> load(OTHER, SECOND.request()));
            refused(() -> clear(BASIS, FIRST.request()));
            refused(() -> save(OTHER, SECOND));
            assertArrayEquals(data, Files.readAllBytes(file));
        }
    }

    @Test void completeSheetIsNotLimitedByTheOrdinaryProfileQuotaOrASourceCount() throws Exception {
        var sheet = new Sheet(FIRST.request(), "x".repeat(16 * 1024 * 1024 + 1),
                Collections.nCopies(10_001, "source"), START, START.plusSeconds(1));
        save(BASIS, sheet);
        assertEquals(sheet, load(BASIS, sheet.request()).orElseThrow());
    }
}
