package com.xenoamess.cyan_potion.laevateinn.career;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class ShelfLedgerRecoveryTest {
    @Test void restoringAnIncompatibleLedgerCannotAwardOrRewriteCompletions(@TempDir Path root) throws IOException {
        var notebook = new Notebook(root, root.resolve("profile"));
        Path profile = root.resolve("profile");
        var career = new Career(profile);
        var ledger = new ShelfLedger(profile);
        var file = Files.createDirectories(profile.resolve("career")).resolve("shelf.json");
        String original = """
                {"schema":1,"completions":[{"paperId":"old","targetId":"target","edition":3,
                  "observedOn":"2025-01-01","skipped":[4]}]}
                """;
        var next = new Career.Completion("new", "other", 1, "2025-02-01", Set.of());
        for (var damaged : List.of(original.replace("\"schema\":1", "\"schema\":1.1"),
                original.replace("\"schema\":1", "\"schema\":\"1\""),
                original.replace("\"edition\":3", "\"edition\":-0.5"),
                original.replace("[4]", "[4.9]"), original.replace("\"old\"", "true"))) {
            Files.writeString(file, damaged);
            assertThrows(IOException.class, () -> career.refresh(notebook));
            assertThrows(IOException.class, () -> ledger.merge(List.of(next)));
            assertEquals(damaged, Files.readString(file));
        }
        Files.writeString(file, original);
        var restored = new Career(profile).refresh(notebook);
        assertEquals(1, restored.completed());
        assertEquals(1, restored.skipped());
        assertEquals("old", restored.completions().getFirst().paperId());
        assertEquals(2, ledger.merge(List.of(next)).size());
        assertEquals(2, new Career(profile).refresh(notebook).completed());
    }
}
