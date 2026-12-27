package com.xenoamess.cyan_potion.laevateinn.refdesk;

import com.xenoamess.cyan_potion.laevateinn.bibliography.BibliographyIndex;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class ReferenceLedgerEdgeTest {
    @TempDir Path profile;

    @Test void repeatedLiteralKeysStayTogetherWhenTheirDisplayLabelsChangeAcrossEditions() throws IOException {
        var original = BibliographyIndex.scanText("\\cite{Group/A}\n\\cite{Group/A}");
        String digest = original.sha256().get("main.tex");
        String saved = SourceEvidence.parse(original, """
                L1:7 | 键_1 | 10.1234/item | p. 1 | first claim
                L2:7 | 键_2 | 10.1234/item | p. 2 | second claim
                """);
        ReferenceLedger.save(profile, "paper", 1, digest, "", saved);
        String prior = ReferenceLedger.read(profile, "paper", 1, digest);
        assertFalse(prior.contains("Group/A"));
        String status = SourceEvidence.status(original, prior);
        assertTrue(status.contains("疑似重复来源 0 处"), status);

        var revision = BibliographyIndex.scanText("\\cite{Group/B}\n\\cite{Group/A}");
        String next = revision.sha256().get("main.tex");
        assertEquals("", ReferenceLedger.read(profile, "paper", 2, next));
        assertEquals("", ReferenceLedger.read(profile, "paper", 1, next));
        String comparison = SourceEvidence.recheck(original, prior, revision);
        assertTrue(comparison.contains("L1:7、L2:7 → L2:7"), comparison);
        assertFalse(comparison.contains("Group/") || comparison.contains("claim"));
    }

    @Test void aLiteralKeyMatchingAnotherKeysDisplayLabelStillCountsAsADifferentSourceKey() throws IOException {
        var index = BibliographyIndex.scanText("\\cite{Group/A}\n\\cite{键_1}");
        String records = SourceEvidence.parse(index, """
                L1:7#2 | 键_1 | 10.1234/item | p. 2 | another claim
                L2:7 | 键_1 | https://doi.org/10.1234/item | p. 3 | other work
                """);
        String status = SourceEvidence.status(index, records);
        assertTrue(status.contains("疑似重复来源 1 处"), status);
        assertTrue(status.contains("L2:7  不同键"), status);
        assertFalse(status.contains("Group/") || status.contains("键_1") || status.contains("item"));
    }

    @Test void missingOriginalDoesNotPermitAnOpenEditorToRecreateOldEvidence() throws IOException {
        String digest = "a".repeat(64);
        ReferenceLedger.save(profile, "paper", 1, digest, "", "first");
        String baseline = ReferenceLedger.read(profile, "paper", 1, digest);
        Path record;
        try (var files = Files.newDirectoryStream(profile.resolve("reference-desk"), "*.txt")) {
            record = files.iterator().next();
        }
        ReferenceLedger.save(profile, "paper", 2, digest, "", "second");
        Files.delete(record);
        assertThrows(IOException.class, () -> ReferenceLedger.save(profile, "paper", 1, digest, baseline, "stale"));
        assertFalse(Files.exists(record));
        assertEquals("second", ReferenceLedger.read(profile, "paper", 2, digest));
    }
}
