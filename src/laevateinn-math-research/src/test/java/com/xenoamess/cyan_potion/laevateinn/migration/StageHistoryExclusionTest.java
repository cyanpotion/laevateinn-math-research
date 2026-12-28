package com.xenoamess.cyan_potion.laevateinn.migration;

import com.xenoamess.cyan_potion.laevateinn.provider.workspace.StageHistory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class StageHistoryExclusionTest {
    @Test void excludeCoordinatorHistoryByDirectoryGitTreeAndSplitHeader(@TempDir Path root) throws IOException {
        var profile = root.resolve("profile");
        StageHistory.append(profile, "paper", 6, "local", "DIRECT", "review", "v2",
                "citation report", "context\n".repeat(4096));
        byte[] record;
        try (var files = Files.list(profile.resolve("stage-history"))) {
            record = Files.readAllBytes(files.filter(f -> f.toString().endsWith(".bin")).findFirst().orElseThrow());
        }
        assertTrue(ProfileRecords.named(Path.of("Stage-History")));
        assertTrue(ProfileRecords.contains("40000 Stage-History\0"));
        assertFalse(ProfileRecords.named(Path.of("stage-history-notes")));
        assertFalse(ProfileRecords.contains("A note on stage-history-v1"));
        var scanner = new CollectionHistory.CredentialCheck();
        scanner.accept(record, 12);
        var tail = Arrays.copyOfRange(record, 12, record.length);
        var rejected = assertThrows(IOException.class, () -> scanner.accept(tail, tail.length));
        assertEquals(CollectionMigration.PRIVATE, rejected.getMessage());

        var old = root.resolve("old");
        var paper = Files.createDirectories(old.resolve("papers/Entry"));
        Files.writeString(paper.resolve("main.tex"), "A proof");
        Files.write(paper.resolve("renamed.txt"), record);
        Files.writeString(Files.createDirectory(paper.resolve("Stage-History")).resolve("partial.txt"), "torn");
        var preview = LegacyPreview.scan(old).papers().getFirst();
        assertTrue(preview.issues().contains(LegacyPreview.Issue.PRIVATE_OMITTED));
        assertEquals(List.of("main.tex"), preview.items().stream().map(LegacyPreview.Item::path).toList());
    }
}
