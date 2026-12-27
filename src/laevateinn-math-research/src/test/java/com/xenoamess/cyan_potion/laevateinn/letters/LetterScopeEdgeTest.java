package com.xenoamess.cyan_potion.laevateinn.letters;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

final class LetterScopeEdgeTest {
    @TempDir Path root;

    @Test void reviewingTheOriginalAfterSwitchingPapersAndEditionsExcludesOnlyItsQuotedTitle() throws IOException {
        var profile = root.resolve("profile");
        var notebook = new Notebook(root, profile);
        String a = notebook.start(notebook.topics().add("A", "First question").id(), "stable").id();
        String b = notebook.start(notebook.topics().add("B", "Another question").id(), "stable").id();
        for (String id : List.of(a, b)) {
            notebook.saveDraft(id, "On Theorem 7", "Intro\nTheorem 7. If A holds, then B holds.");
        }
        String header = LetterDesk.template(notebook, a, 1, root, profile).lines().findFirst().orElseThrow();
        String form = header + "\nPlease consider \"On Theorem 7\".\nWe prove Theorem 7.";
        String saved = LetterDesk.save(notebook, a, 1, root, profile, form);
        String original = LetterDesk.template(notebook, a, 1, root, profile);
        notebook.saveDraft(a, "Revised", "Theorem 7. A different statement.");
        assertThrows(IOException.class, () -> LetterDesk.save(notebook, b, 1, root, profile, form));
        assertThrows(IOException.class, () -> LetterDesk.save(notebook, a, 2, root, profile, form));

        var reopened = new Notebook(root, profile);
        assertEquals("", LetterDesk.excerpt(reopened, b, 1, root, profile));
        assertEquals("", LetterDesk.excerpt(reopened, a, 2, root, profile));
        String review = LetterDesk.report(reopened, a, 1, root, profile);
        assertEquals(saved, review);
        assertFalse(review.contains("附信第 1 行"), review);
        assertTrue(review.contains("附信第 2 行第 1 句，请对照正文第 2 行。标题行含条件标记"), review);
        assertEquals(original, LetterDesk.template(reopened, a, 1, root, profile));
    }

    @Test void invisibleTextCannotReplaceADraftOrSupplyAnExcerptAfterRestore() throws IOException {
        var profile = root.resolve("profile");
        var notebook = new Notebook(root, profile);
        String id = notebook.start(notebook.topics().add("Title", "Question").id(), "stable").id();
        notebook.saveDraft(id, "A test", "A short paper.");
        String form = LetterDesk.template(notebook, id, 1, root, profile);
        LetterDesk.save(notebook, id, 1, root, profile, form.replace("[Target journal]", "Test\u00a0Journal"));
        String saved = LetterDesk.template(notebook, id, 1, root, profile);
        String header = saved.lines().findFirst().orElseThrow();
        for (String blank : List.of("\u00a0\u202f", "\ufeff\u200b", "\t\u00a0 \n\u200b")) {
            assertThrows(IOException.class, () -> LetterDesk.save(notebook, id, 1, root, profile, header + "\n" + blank));
        }
        assertEquals(saved, LetterDesk.template(notebook, id, 1, root, profile));

        Path file;
        try (var files = Files.list(profile.resolve("letters"))) {
            file = files.filter(p -> p.toString().endsWith(".txt")).findFirst().orElseThrow();
        }
        String damaged = "\ufeff\u00a0";
        Files.writeString(file, damaged);
        assertEquals("", LetterDesk.excerpt(notebook, id, 1, root, profile));
        assertThrows(IOException.class, () -> LetterDesk.report(notebook, id, 1, root, profile));
        assertEquals(damaged, Files.readString(file));
    }
}
