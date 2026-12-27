package com.xenoamess.cyan_potion.laevateinn.storage;

import com.xenoamess.cyan_potion.laevateinn.migration.LegacyCopy;
import com.xenoamess.cyan_potion.laevateinn.migration.LegacyPreview;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

final class LegacyReadOnlyRecoveryTest {
    @TempDir Path home;

    @Test void missingHistoryFilesDoNotTurnAnImportedBaselineIntoAnEditablePaper() throws IOException {
        Path workspace = home.resolve("old");
        Path source = Files.createDirectories(workspace.resolve("papers/entry")).resolve("main.tex");
        Files.writeString(source, "Synthetic manuscript");
        var candidate = LegacyPreview.scan(workspace).papers().getFirst();
        var material = LegacyCopy.prepare(workspace, candidate);
        var store = new PaperStore(home.resolve("shelf"));
        byte[] workflow = "{}".getBytes(UTF_8);
        Path root = store.importLegacy("legacy", material, workflow).directory();
        Path ref = root.resolve(".git/refs/heads/master");
        String before = Files.readString(ref);
        Path history = root.resolve("research/legacy");
        Path saved = Files.move(history, home.resolve("removed history"));

        var reopened = new PaperStore(home.resolve("shelf"));
        assertThrows(IOException.class, () -> reopened.saveDraft("legacy", "replacement", null));
        assertThrows(IOException.class, () -> reopened.saveEvidence("legacy", "research/test.txt", workflow));
        assertFalse(Files.exists(root.resolve("research/test.txt")));
        assertEquals(before, Files.readString(ref));
        assertEquals("Synthetic manuscript", reopened.readDraft("legacy"));
        Files.move(saved, history);
        assertEquals(material.fingerprint(), reopened.readLegacy("legacy", workflow, true).orElseThrow().fingerprint());
    }
}
