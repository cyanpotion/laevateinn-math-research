package com.xenoamess.cyan_potion.laevateinn.storage;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

final class PaperCommitRecoveryTest {
    @TempDir Path shelf;

    @Test void retryDoesNotReplaceTheRestoredDraftWhileItsBranchIsLocked() throws IOException {
        var store = new PaperStore(shelf);
        Path root = store.create("notes", "A tree").directory();
        store.saveDraft("notes", "original", null);
        Path manifest = root.resolve("paper.json");
        byte[] before = Files.readAllBytes(manifest);
        // The process stopped after reserving the save, before installing the new edition.
        Path marker = Files.copy(manifest, root.resolve(".local/save-pending.json"));
        Path lock = Files.createFile(root.resolve(".git/refs/heads/master.lock"));
        var reopened = new PaperStore(shelf);
        assertFalse(PaperStore.previousCommitIntact(root));
        assertThrows(IOException.class, () -> reopened.saveDraft("notes", 1, "next", null));
        assertArrayEquals(before, Files.readAllBytes(manifest));
        assertArrayEquals(before, Files.readAllBytes(marker));
        assertEquals("original", reopened.readDraft("notes"));
        assertFalse(Files.exists(root.resolve("editions/v002")));

        Files.delete(lock);
        assertTrue(PaperStore.previousCommitIntact(root));
        assertEquals(2, reopened.saveDraft("notes", 1, "next", null).versions().size());
        assertFalse(Files.exists(marker));
        assertEquals("next", reopened.readVersion("notes", 2));
    }

    @Test void equivalentJsonCannotRetireAnUnverifiedDraftReservation() throws IOException {
        var store = new PaperStore(shelf);
        Path root = store.create("notes", "A tree").directory();
        store.saveDraft("notes", "original", null);
        String changed = Files.readString(root.resolve("paper.json")) + "\n";
        Path marker = Files.writeString(root.resolve(".local/save-pending.json"), changed);
        var reopened = new PaperStore(shelf);
        assertFalse(PaperStore.previousCommitIntact(root));
        assertThrows(IOException.class, () -> reopened.saveDraft("notes", 1, "next", null));
        assertEquals(changed, Files.readString(marker));
        assertEquals("original", reopened.readVersion("notes", 1));
        assertFalse(Files.exists(root.resolve("editions/v002")));
    }

    @Test void retryKeepsTheFirstEvidenceReservationUntilTheBranchIsAvailable() throws IOException {
        var store = new PaperStore(shelf);
        Path root = store.create("notes", "A tree").directory();
        String name = "research/notes.txt";
        byte[] next = "new evidence".getBytes(UTF_8);
        Path marker = Files.writeString(Files.createDirectory(root.resolve(".local")).resolve("evidence-pending.json"),
                "{\"relative\":\"" + name + "\",\"sha256\":\"-\"}");
        Path lock = Files.createFile(root.resolve(".git/refs/heads/master.lock"));
        var reopened = new PaperStore(shelf);
        assertThrows(IOException.class, () -> reopened.saveEvidence("notes", name, next));
        assertTrue(Files.exists(marker));
        assertFalse(Files.exists(root.resolve(name)));

        Files.delete(lock);
        reopened.saveEvidence("notes", name, next);
        assertFalse(Files.exists(marker));
        assertArrayEquals(next, reopened.readCommittedEvidence("notes", name, next.length).orElseThrow());
    }
}
