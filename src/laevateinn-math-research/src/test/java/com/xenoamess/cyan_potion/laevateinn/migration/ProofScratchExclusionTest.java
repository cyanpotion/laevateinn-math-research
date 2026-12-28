package com.xenoamess.cyan_potion.laevateinn.migration;

import com.xenoamess.cyan_potion.laevateinn.provider.workspace.ProofScratch;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ProofScratchExclusionTest {
    @Test void localDraftIsExcludedEvenWhenRenamedOrInHistory(@TempDir Path root) throws IOException {
        var profile = root.resolve("profile");
        var scratch = new ProofScratch(profile, "paper", "v1", "local", "DIRECT");
        var draft = new ProofScratch.Draft("-- a pending statement to review\n".repeat(4096),
                "theorem A : True := by trivial");
        scratch.save(draft);
        assertEquals(draft, scratch.load().orElseThrow());
        byte[] record;
        try (var files = Files.list(profile.resolve("proof-scratch"))) {
            record = Files.readAllBytes(files.filter(p -> p.toString().endsWith(".bin")).findFirst().orElseThrow());
        }
        assertTrue(ProfileRecords.named(Path.of("Proof-Scratch")));
        assertTrue(ProfileRecords.contains("40000 Proof-Scratch\0"));
        assertFalse(ProfileRecords.named(Path.of("proof-scratch-notes")));
        assertFalse(ProfileRecords.contains("Research notes about proof-scratch-v1"));
        var scanner = new CollectionHistory.CredentialCheck();
        scanner.accept(record, 14);
        byte[] tail = Arrays.copyOfRange(record, 14, record.length);
        var failure = assertThrows(IOException.class, () -> scanner.accept(tail, tail.length));
        assertEquals(CollectionMigration.PRIVATE, failure.getMessage());

        Path old = root.resolve("old");
        Path paper = Files.createDirectories(old.resolve("papers/Entry"));
        Files.writeString(paper.resolve("main.tex"), "Trees");
        Files.write(paper.resolve("renamed.txt"), record);
        Files.writeString(Files.createDirectory(paper.resolve("Proof-Scratch")).resolve("torn.txt"), "partial");
        var preview = LegacyPreview.scan(old).papers().getFirst();
        assertTrue(preview.issues().contains(LegacyPreview.Issue.PRIVATE_OMITTED));
        assertEquals(List.of("main.tex"), preview.items().stream().map(LegacyPreview.Item::path).toList());
    }
}
