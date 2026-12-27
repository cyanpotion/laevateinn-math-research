package com.xenoamess.cyan_potion.laevateinn.migration;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.notebook.RevisionRecovery;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class RevisionRecoveryExclusionTest {
    @TempDir Path root;

    private void blocked(Notebook book, Path profile) {
        var target = root.resolve("copy");
        var failure = assertThrows(IOException.class,
                () -> CollectionMigration.preview(book.collection(), target, profile));
        assertEquals(CollectionMigration.PRIVATE, failure.getMessage());
        assertFalse(Files.exists(target));
    }

    @Test
    void misplacedFolderAndItsGitTreeBlockEvenAnIncompleteRecord() throws IOException {
        var profile = root.resolve("profile");
        var book = new Notebook(root, profile);
        var paper = book.start(book.topics().add("Trees", "How many edges?").id(), "stable");
        book.store().saveEvidence(paper.id(), "research/Revision-Recovery/torn.bin", new byte[]{1});
        blocked(book, profile);
        Files.move(paper.directory().resolve("research/Revision-Recovery"), root.resolve("detached"));
        blocked(book, profile);
    }

    @Test
    void actualRenamedRecordIsExcludedFromBothWorkingCopyAndOldGitObjects() throws IOException {
        var profile = root.resolve("profile");
        var book = new Notebook(root, profile);
        var paper = book.start(book.topics().add("Cycles", "How many vertices?").id(), "stable");
        String id = paper.id();
        book.saveDraft(id, "Cycles", "Let C be a cycle.");
        var revision = new Notebook.Draft("Cycles and paths", "A private revision of the first paragraph.");
        RevisionRecovery.save(book, id, 1, profile, revision);
        byte[] record;
        try (var files = Files.list(profile.resolve("revision-recovery"))) {
            record = Files.readAllBytes(files.filter(p -> p.toString().endsWith(".bin")).findFirst().orElseThrow());
        }
        for (int split : List.of(2, 14, 37)) {
            var scanner = new CollectionHistory.CredentialCheck();
            var tail = Arrays.copyOfRange(record, split, record.length);
            var failure = assertThrows(IOException.class, () -> {
                scanner.accept(record, split);
                scanner.accept(tail, tail.length);
            });
            assertEquals(CollectionMigration.PRIVATE, failure.getMessage());
        }
        Path misplaced = paper.directory().resolve("appendix.bin");
        Files.write(misplaced, record);
        blocked(book, profile);
        Files.writeString(misplaced, "Ordinary data");
        CollectionMigration.preview(book.collection(), root.resolve("copy"), profile);
        book.store().saveEvidence(id, "research/other.bin", record);
        book.store().saveEvidence(id, "research/other.bin", "Updated data".getBytes(UTF_8));
        blocked(book, profile);
        assertEquals(revision, RevisionRecovery.load(book, id, 1, profile).orElseThrow());
    }

    @Test
    void ordinaryAttachmentsAndUnrelatedBinaryHeadersRemainEligible() {
        assertFalse(ProfileRecords.named(Path.of("revision-recovery-notes")));
        assertFalse(ProfileRecords.named(Path.of("revision-recovery.md")));
        assertFalse(ProfileRecords.named(Path.of("a".repeat(64) + ".bin")));
        for (String text : List.of("40000 revision-recovery-notes\0", "Research notes about revision-recovery",
                "RVC1" + "d".repeat(32) + "Title\nBody", "RVC\001Short\nText",
                "RVC\001" + "d".repeat(32) + "no title separator",
                "RVC\001" + "d".repeat(32) + "\0\0binary\npayload")) {
            assertFalse(ProfileRecords.contains(text));
        }
    }
}
