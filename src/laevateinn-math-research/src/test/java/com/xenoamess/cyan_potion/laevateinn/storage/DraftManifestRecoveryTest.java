package com.xenoamess.cyan_potion.laevateinn.storage;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

final class DraftManifestRecoveryTest {
    @TempDir Path shelf;

    @Test void failedCommitPreservesTheExactPriorManifestEvenIfItsFormattingDiffers() throws IOException {
        var store = new PaperStore(shelf);
        Path root = store.create("notes", "A tree").directory();
        store.saveDraft("notes", "original", null);
        Path manifest = root.resolve("paper.json");
        // A shelf moved between systems can have different JSON whitespace and line endings.
        String compact = Files.readString(manifest).replaceAll("\\R\\s*", "") + "\n";
        Files.writeString(manifest, compact);
        new PaperGit(root).commit("Carry over an earlier manifest", List.of("paper.json"));

        Path lock = Files.createFile(root.resolve(".git/refs/heads/master.lock"));
        assertThrows(IOException.class, () -> store.saveDraft("notes", 1, "candidate", null));
        Files.delete(lock);

        var reopened = new PaperStore(shelf);
        assertTrue(PaperStore.previousCommitIntact(root));
        assertFalse(PaperStore.committedDraft(root));
        assertEquals(compact, Files.readString(root.resolve(".local/save-pending.json")));
        assertEquals("original", reopened.readVersion("notes", 1));
        assertThrows(IOException.class, () -> reopened.readVersion("notes", 2));
        assertEquals("candidate", Files.readString(root.resolve("editions/v002/main.tex")));
    }
}
