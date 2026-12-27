package com.xenoamess.cyan_potion.laevateinn.storage;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

final class EvidencePathRecoveryTest {
    @TempDir Path shelf;

    @Test void caseAliasCannotOverwriteExternalChangesOnCaseInsensitiveVolumes() throws IOException {
        var store = new PaperStore(shelf);
        Path root = store.create("notes", "A tree").directory();
        String original = "research/Notes/Proof.txt";
        String alias = "research/Notes/proof.txt";
        store.saveEvidence("notes", original, "first".getBytes(UTF_8));
        assumeTrue(Files.exists(root.resolve(alias)) && Files.isSameFile(root.resolve(original), root.resolve(alias)));
        Files.writeString(root.resolve(original), "external changes");
        assertThrows(IOException.class, () -> store.saveEvidence("notes", alias, "next".getBytes(UTF_8)));
        assertThrows(IOException.class, () -> store.saveEvidence("notes", "research/notes/next.txt", new byte[0]));
        assertEquals("external changes", Files.readString(root.resolve(original)));
        assertFalse(Files.exists(root.resolve("research/Notes/next.txt")));
        assertFalse(Files.exists(root.resolve(".local/evidence-pending.json")));
    }
}
