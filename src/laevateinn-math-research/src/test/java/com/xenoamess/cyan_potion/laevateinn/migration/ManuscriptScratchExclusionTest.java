package com.xenoamess.cyan_potion.laevateinn.migration;

import com.xenoamess.cyan_potion.laevateinn.provider.workspace.ManuscriptScratch;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ManuscriptScratchExclusionTest {
    @Test void directoryRenamedBodyAndGitHistoryStayOutOfTransfers(@TempDir Path root) throws IOException {
        Path profile = root.resolve("profile");
        var scratch = new ManuscriptScratch(profile, "paper", "opening-paper", "local", "DIRECT", 1);
        scratch.save("An unfinished manuscript.");
        byte[] record;
        try (var files = Files.list(profile.resolve("manuscript-scratch"))) {
            record = Files.readAllBytes(files.filter(f -> f.toString().endsWith(".bin")).findFirst().orElseThrow());
        }
        assertTrue(ProfileRecords.named(Path.of("Manuscript-Scratch")));
        assertTrue(ProfileRecords.contains("40000 Manuscript-Scratch\0"));
        assertFalse(ProfileRecords.named(Path.of("manuscript-scratch.md")));
        assertFalse(ProfileRecords.contains("An article about manuscript-scratch-v1."));
        var scanner = new CollectionHistory.CredentialCheck();
        scanner.accept(record, 12);
        var tail = Arrays.copyOfRange(record, 12, record.length);
        var failure = assertThrows(IOException.class, () -> scanner.accept(tail, tail.length));
        assertEquals(CollectionMigration.PRIVATE, failure.getMessage());

        Path old = root.resolve("old");
        Path paper = Files.createDirectories(old.resolve("papers/Entry"));
        Files.writeString(paper.resolve("main.tex"), "Trees");
        Files.write(paper.resolve("renamed.txt"), record);
        Files.writeString(Files.createDirectory(paper.resolve("Manuscript-Scratch")).resolve("torn.txt"), "partial");
        var preview = LegacyPreview.scan(old).papers().getFirst();
        assertTrue(preview.issues().contains(LegacyPreview.Issue.PRIVATE_OMITTED));
        assertEquals(List.of("main.tex"), preview.items().stream().map(LegacyPreview.Item::path).toList());
    }
}
