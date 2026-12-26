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
