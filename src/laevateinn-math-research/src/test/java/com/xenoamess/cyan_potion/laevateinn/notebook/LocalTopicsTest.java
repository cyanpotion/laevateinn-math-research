package com.xenoamess.cyan_potion.laevateinn.notebook;

import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

class LocalTopicsTest {
    @TempDir Path home;

    @Test
    void boundedResultsUseLatestArchiveAndSkipPdfTextAndUnwrittenFields() throws IOException {
        var book = new Notebook(home, home.resolve("profile"));
        var card = book.topics().add("Research title", "How many?");
        var paper = book.start(card.id(), "");
        String id = paper.id();
        book.saveDraft(id, 0, "Early", "First");
        book.saveDraft(id, 1, "Latest & final", "Next");
        Files.writeString(paper.directory().resolve("manuscript/main.tex"),
                DraftSource.write(new Notebook.Draft("Unsaved", "Working copy")));
        var imported = book.importPdf(Files.write(home.resolve("Other.pdf"), PaperPdf.draft("Test", "PDF only")));
        book.store().create("bare", "Unwritten");

        assertTrue(book.localTopics(0).isEmpty());
        assertEquals(1, book.localTopics(1).size());
        assertThrows(IOException.class, () -> book.localTopics(1001));
        assertThrows(IOException.class, () -> book.localTopics(-1));
        var topics = book.localTopics(1000).stream()
                .collect(Collectors.toMap(Notebook.LocalTopic::id, Function.identity()));
        assertEquals(3, topics.size());
        assertEquals(new Notebook.LocalTopic(id, card.title(), card.question(), "Latest & final", false), topics.get(id));
        assertEquals(new Notebook.LocalTopic("bare", "Unwritten", "", "", false), topics.get("bare"));
        assertEquals(new Notebook.LocalTopic(imported.id(), "Other", "", "", false), topics.get(imported.id()));
    }

    @Test
    void corruptDataKeepsTheOtherFieldsWithoutFallingBackToEarlierVersions() throws IOException {
        var book = new Notebook(home, home.resolve("profile"));
        var card = book.topics().add("Title", "Question?");
        String id = book.start(card.id(), "").id();
        book.saveDraft(id, 0, "Early", "First");
        var saved = book.saveDraft(id, 1, "New", "Later");
        var state = saved.directory().resolve("research/workflow/state.json");
        byte[] original = Files.readAllBytes(state);
        Files.writeString(state, "broken");
        assertEquals(new Notebook.LocalTopic(id, "Title", "", "New", true), book.localTopics(1).getFirst());
        Files.write(state, original);
        Files.writeString(saved.versions().getLast().source(), "unverified");
        assertEquals(new Notebook.LocalTopic(id, "Title", "Question?", "", true), book.localTopics(1).getFirst());
    }
}
