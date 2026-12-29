package com.xenoamess.cyan_potion.laevateinn.notebook;

import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

class LocalTopicsTest {
    @TempDir Path home;

    @Test
    void extractsOnlyExplicitAbstractsAndNeverSplitsNonBmpMathSymbols() {
        String abstractText = "We count trees.";
        for (String body : List.of("Abstract: We count trees.\n\nOther prose.",
                "## Abstract\r\n\r\nWe count\r\ntrees.\r\n# Background\nPrivate notes.",
                "**Abstract:** We count trees.\nKeywords: graphs", "ABSTRACT. We count trees.\n1. Introduction",
                "\\begin{abstract}We count\ntrees.\\end{abstract}\nOther text.")) {
            assertEquals(abstractText, new Notebook.Draft("Trees", body).abstractText(), body);
        }
        for (String body : List.of("", "Abstract algebra in a finite ring.", "We count trees.",
                "Abstract\nIntroduction\nNot an abstract.", "Abstract\nAbstract\nNot unique.",
                "~~~\nAbstract: A quoted example.\n~~~", "\\begin{abstract}Unclosed.")) {
            assertEquals("", new Notebook.Draft("Trees", body).abstractText(), body);
        }
        String symbols = "𝑥".repeat(1025);
        assertEquals(symbols + " trees", new Notebook.Draft("Math",
                "Abstract: " + symbols + "\ntrees\nIntroduction\nPRIVATE").abstractText());
        assertEquals(symbols, new Notebook.Draft("Math",
                "\\begin{abstract}" + symbols + "\\end{abstract}PRIVATE").abstractText());
    }

    @Test
    void boundedResultsUseLatestArchiveAndSkipPdfTextAndUnwrittenFields() throws IOException {
        var book = new Notebook(home, home.resolve("profile"));
        var card = book.topics().add("Research title", "How many?");
        var paper = book.start(card.id(), "");
        String id = paper.id();
        book.saveDraft(id, 0, "Early", "Abstract: Earlier topic.");
        book.saveDraft(id, 1, "Latest & final", "Abstract: Latest topic.\nIntroduction\nOther text.");
        Files.writeString(paper.directory().resolve("manuscript/main.tex"),
                DraftSource.write(new Notebook.Draft("Unsaved", "Abstract: Working copy.")));
        var imported = book.importPdf(Files.write(home.resolve("Other.pdf"), PaperPdf.draft("Test", "PDF only")));
        book.store().create("bare", "Unwritten");

        assertTrue(book.localTopics(0).isEmpty());
        assertEquals(1, book.localTopics(1).size());
        assertThrows(IOException.class, () -> book.localTopics(-1));
        var topics = book.localTopics(1001).stream()
                .collect(Collectors.toMap(Notebook.LocalTopic::id, Function.identity()));
        assertEquals(3, topics.size());
        assertEquals(new Notebook.LocalTopic(id, card.title(), card.question(), "Latest & final", false, "Latest topic."),
                topics.get(id));
        assertFalse(topics.get(id).toString().contains("Latest topic."));
        assertEquals(new Notebook.LocalTopic("bare", "Unwritten", "", "", false), topics.get("bare"));
        assertEquals(new Notebook.LocalTopic(imported.id(), "Other", "", "", false), topics.get(imported.id()));
    }

    @Test void bothShelfReadsKeepAllTopicFieldsBeyondThirtyTwoMiB() throws Exception {
        var book = new Notebook(home, home.resolve("profile"));
        var card = book.topics().add("Latest title", "How many leaves?");
        var paper = book.start(card.id(), "");
        book.saveDraft(paper.id(), 0, "Last notebook", "Abstract: Counting leaves.");
        byte[] payload = "a".repeat(4 * 1024 * 1024 - 64).getBytes(java.nio.charset.StandardCharsets.UTF_8);
        String digest = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(payload));
        for (int i = 0; i < 9; i++) {
            Path folder = book.collection().resolve("earlier-" + i);
            Files.write(Files.createDirectories(folder.resolve("editions/v001")).resolve("main.tex"), payload);
            Files.writeString(folder.resolve("paper.json"), """
                    {"schema":1,"paper_id":"earlier-%d","title":"Previous","versions":[{"number":1,"sourceSha256":"%s"}]}
                    """.formatted(i, digest));
        }
        var items = book.store().readShelf(10);
        assertEquals(10, items.size());
        for (var item : items) {
            assertFalse(item.incomplete());
            assertTrue(item.source().isPresent());
        }
        assertEquals(card.title(), items.getLast().title());
        assertTrue(items.getLast().workflow().isPresent());
        assertEquals(new Notebook.LocalTopic(paper.id(), card.title(), card.question(), "Last notebook", false,
                "Counting leaves."), book.localTopics(10).getLast());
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
