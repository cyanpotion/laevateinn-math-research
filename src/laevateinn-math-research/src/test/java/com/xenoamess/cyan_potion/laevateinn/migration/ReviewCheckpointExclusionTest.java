package com.xenoamess.cyan_potion.laevateinn.migration;

import com.xenoamess.cyan_potion.laevateinn.provider.workspace.ReviewCheckpoint;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class ReviewCheckpointExclusionTest {
    @Test void excludeByDirectoryAndRecognizeRenamedFilesAndSplitGitBlobs(@TempDir Path root) throws IOException {
        var profile = root.resolve("profile");
        var sheet = new ReviewCheckpoint.Sheet(UUID.randomUUID(), "private answer", List.of(), Instant.EPOCH, Instant.EPOCH);
        ReviewCheckpoint.save(profile, "paper", UUID.randomUUID().toString(), "DIRECT", "a".repeat(64), sheet);
        byte[] record;
        try (var files = Files.list(profile.resolve("review-checkpoints"))) {
            record = Files.readAllBytes(files.filter(f -> f.toString().endsWith(".bin")).findFirst().orElseThrow());
        }
        assertTrue(ProfileRecords.named(Path.of("Review-Checkpoints")));
        assertTrue(ProfileRecords.contains("40000 Review-Checkpoints\0"));
        assertFalse(ProfileRecords.named(Path.of("review-checkpoints-notes")));
        assertFalse(ProfileRecords.contains("A note on review-checkpoint-v1"));
        var scanner = new CollectionHistory.CredentialCheck();
        scanner.accept(record, 12);
        var tail = Arrays.copyOfRange(record, 12, record.length);
        assertEquals(CollectionMigration.PRIVATE, assertThrows(IOException.class,
                () -> scanner.accept(tail, tail.length)).getMessage());
        var old = root.resolve("old");
        var paper = Files.createDirectories(old.resolve("papers/Entry"));
        Files.writeString(paper.resolve("main.tex"), "A proof");
        Files.write(paper.resolve("renamed.txt"), record);
        Files.writeString(Files.createDirectory(paper.resolve("Review-Checkpoints")).resolve("partial.txt"), "torn");
        var preview = LegacyPreview.scan(old).papers().getFirst();
        assertTrue(preview.issues().contains(LegacyPreview.Issue.PRIVATE_OMITTED));
        assertEquals(List.of("main.tex"), preview.items().stream().map(LegacyPreview.Item::path).toList());
    }
}
