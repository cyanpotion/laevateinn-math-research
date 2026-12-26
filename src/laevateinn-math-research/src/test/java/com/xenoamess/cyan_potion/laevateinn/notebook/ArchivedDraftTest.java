package com.xenoamess.cyan_potion.laevateinn.notebook;

import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class ArchivedDraftTest {
    @TempDir Path home;

    @Test
    void discussionCannotPrefillAnEarlierEditionOrAnotherPapersWorkingNotes() throws IOException {
        var book = new Notebook(home, home.resolve("profile"));
        String id = book.start(book.topics().add("Paths", "How long?").id(), "").id();
        var first = book.saveDraft(id, 0, "A path", "A path has n vertices.\r\nThe edges form a chain.");
        String older = book.store().readVersion(id, 1);
        String body = "A path has n vertices.\r\n\r\nThus it has n − 1 edges.\nCheck n = 1.";
        book.saveDraft(id, 1, "A path", body);
        String latest = book.store().readVersion(id, 2);
        var working = first.directory().resolve("manuscript/main.tex");
        var foreign = DraftSource.write(new Notebook.Draft("Other paper", "PRIVATE unrelated notes."));
        for (String swapped : java.util.List.of(older, foreign, latest.replace("\r\n", "\n"))) {
            Files.writeString(working, swapped);
            var error = assertThrows(IOException.class, () -> book.draft(id));
            assertFalse(error.getMessage().contains("PRIVATE"));
            assertEquals(body, book.draft(id, 2).orElseThrow().body());
            assertThrows(IOException.class, () -> book.saveDraft(id, 2, "A path", "Proposed revision."));
            assertEquals(swapped, Files.readString(working));
            assertEquals(2, book.store().open(id).versions().size());
        }
        Files.writeString(working, latest);
        assertEquals(body, book.draft(id).orElseThrow().body());
        Files.writeString(book.store().open(id).versions().getLast().source(), older);
        assertThrows(IOException.class, () -> book.draft(id));
        assertThrows(IOException.class, () -> book.saveDraft(id, 2, "A path", "Proposed revision."));
        assertEquals(latest, Files.readString(working));
        assertEquals(2, book.store().open(id).versions().size());
    }

    @Test
    void readsExactlyOneVerifiedEditionWithoutConsultingTheWorkingCopy() throws IOException {
        var book = new Notebook(home, home.resolve("profile"));
        String id = book.start(book.topics().add("Topic", "Question?").id(), "").id();
        assertTrue(book.draft(id, 1).isEmpty());
        var first = book.saveDraft(id, 0, "First & earlier", "A $x$ note\n");
        book.saveDraft(id, 1, "Second", "New text");
        var working = first.directory().resolve("manuscript/main.tex");
        Files.writeString(working, "External work in progress");
        assertEquals(new Notebook.Draft("First & earlier", "A $x$ note\n"), book.draft(id, 1).orElseThrow());
        assertEquals(new Notebook.Draft("Second", "New text"), book.draft(id, 2).orElseThrow());
        assertTrue(book.draft(id, 0).isEmpty());
        assertTrue(book.draft(id, -1).isEmpty());
        assertTrue(book.draft(id, 3).isEmpty());
        Files.writeString(first.versions().getFirst().source(), "Changed outside");
        assertThrows(IOException.class, () -> book.draft(id, 1));
        assertEquals("New text", book.draft(id, 2).orElseThrow().body());
        assertEquals("External work in progress", Files.readString(working));
    }

    @Test
    void importedPdfsAndUnrecognizedSourcesHaveNoNotebookText() throws IOException {
        var book = new Notebook(home, home.resolve("profile"));
        var pdf = Files.write(home.resolve("reading.pdf"), PaperPdf.draft("Example", "PDF only"));
        assertTrue(book.draft(book.importPdf(pdf).id(), 1).isEmpty());
        var paper = book.store().create("external", "External");
        book.store().saveDraft(paper.id(), 0, "\\section{External}", null);
        assertTrue(book.draft(paper.id(), 1).isEmpty());
    }
}
