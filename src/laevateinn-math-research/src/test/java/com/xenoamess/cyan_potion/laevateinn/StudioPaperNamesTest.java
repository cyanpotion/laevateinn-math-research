package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.lesson.LessonBook;
import com.xenoamess.cyan_potion.laevateinn.migration.LegacyCopy;
import com.xenoamess.cyan_potion.laevateinn.migration.LegacyPreview;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static com.xenoamess.cyan_potion.laevateinn.StudioPaperNames.rename;
import static com.xenoamess.cyan_potion.laevateinn.StudioPaperNames.title;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class StudioPaperNamesTest {
    private static final String LABEL = "research/display-name.txt";
    @TempDir Path home;

    private Notebook open() throws IOException {
        return new Notebook(home, home.resolve("profile"));
    }

    @Test void reopeningKeepsOriginalPaperOriginRevisionAndPendingResearch() throws IOException {
        var book = open();
        var topic = book.topics().add("Trees", "How many leaves?", "Notes");
        String id = book.start(topic.id(), "stable").id();
        var paper = book.saveDraft(id, 0, "Leaves", "A tree can have two leaves.");
        var store = book.store();
        String revision = LessonBook.revision(store, id);
        var run = book.saveRun(id, book.run(id).orElseThrow().dispatch(revision, "rules"));
        var workflow = book.readWorkflow(id);
        byte[] manifest = Files.readAllBytes(paper.directory().resolve("paper.json"));
        byte[] preview = store.readPdf(id, 1);
        String source = store.readVersion(id, 1);
        assertEquals(paper.title(), title(store, paper));
        rename(store, paper, paper.title(), "\u00a0  图论  笔记 🌳\u3000");

        var reopened = open();
        var copy = reopened.store().open(id);
        assertEquals("图论  笔记 🌳", title(reopened.store(), copy));
        assertArrayEquals("图论  笔记 🌳".getBytes(UTF_8), reopened.store().readCommittedEvidence(id, LABEL).orElseThrow());
        assertEquals(paper, copy);
        assertArrayEquals(manifest, Files.readAllBytes(copy.directory().resolve("paper.json")));
        assertArrayEquals(preview, reopened.store().readPdf(id, 1));
        assertEquals(source, reopened.store().readVersion(id, 1));
        assertEquals(revision, LessonBook.revision(reopened.store(), id));
        assertEquals(workflow, reopened.readWorkflow(id));
        assertEquals(topic, reopened.origin(id).orElseThrow());
        var paused = reopened.saveRun(id, run.pause());
        assertEquals(paused, open().run(id).orElseThrow());
        assertEquals("图论  笔记 🌳", title(open().store(), paper));
    }

    @Test void importedPdfCanBeRelabelledAndRestoredWithoutChangingTheFileOrGrantingEditAccess() throws IOException {
        var book = open();
        byte[] pdf = PaperPdf.draft("Article", "A synthetic reading copy.");
        Path input = Files.write(home.resolve("Reading.pdf"), pdf);
        var paper = book.importPdf(input);
        String id = paper.id();
        var metadata = Files.readAllBytes(paper.directory().resolve("paper.json"));
        rename(book.store(), paper, "Reading", "阅读清单");
        var reopened = open();
        var copy = reopened.store().open(id);
        assertEquals("阅读清单", title(reopened.store(), copy));
        assertEquals(paper, copy);
        assertEquals("Reading", copy.title());
        assertEquals(Notebook.Kind.IMPORTED, reopened.kind(id));
        assertTrue(reopened.origin(id).isEmpty());
        assertTrue(reopened.run(id).isEmpty());
        assertThrows(IOException.class, () -> reopened.saveDraft(id, "Replacement", "Body"));
        rename(reopened.store(), copy, "阅读清单", copy.title());
        var store = open().store();
        assertEquals(paper, store.open(id));
        assertEquals("Reading", title(store, copy));
        assertArrayEquals(metadata, Files.readAllBytes(copy.directory().resolve("paper.json")));
        assertEquals(Notebook.PDF_IMPORT_SOURCE, store.readVersion(id, 1));
        assertArrayEquals(pdf, store.readPdf(id, 1));
        assertArrayEquals(pdf, Files.readAllBytes(input));
    }

    @Test void staleNamesAndUncommittedEditsCannotOverwriteAnotherWindow() throws IOException {
        var store = open().store();
        var paper = store.create("one", "Original");
        var other = open().store();
        String first = title(store, paper);
        rename(other, paper, first, "Second");
        Path ref = paper.directory().resolve(".git/refs/heads/master");
        String head = Files.readString(ref);
        assertThrows(IOException.class, () -> rename(store, paper, first, "Third"));
        rename(store, paper, "Second", "  Second  ");
        assertEquals("Second", title(store, paper));
        assertEquals(head, Files.readString(ref));

        var path = Files.writeString(paper.directory().resolve(LABEL), "Uncommitted");
        assertEquals(first, title(store, paper));
        assertThrows(IOException.class, () -> rename(store, paper, first, "Replacement"));
        assertEquals("Uncommitted", Files.readString(path));
        assertEquals(head, Files.readString(ref));
    }

    @Test void enforceOneVisibleLineAndCountUnicodeCodePointsOnlyForTheLabel() throws IOException {
        var store = open().store();
        String original = "长题".repeat(200);
        var paper = store.create("one", original);
        rename(store, paper, original, original);
        for (String invalid : new String[]{null, "", " \u00a0\u3000", "\u0301", "\u2800", "x\n", "\ry",
                "a\tb", "a\u0000b", "a\u2028b", "a\u2029b", "x\u202e", "\u200b", "x\ud800", "🌳".repeat(257)}) {
            assertThrows(IOException.class, () -> rename(store, paper, original, invalid));
        }
        assertFalse(Files.exists(paper.directory().resolve(LABEL)));
        String maximum = "🌳".repeat(256);
        rename(store, paper, original, maximum);
        assertEquals(maximum, title(store, paper));
        rename(store, paper, maximum, original);
        assertEquals(original, title(store, paper));
    }

    @Test void malformedCommittedNamesAreNotDisplayedOrSilentlyReplaced() throws IOException {
        var store = open().store();
        var paper = store.create("one", "Original");
        for (byte[] bytes : new byte[][]{{(byte) 0xff}, "Two\nlines".getBytes(UTF_8), new byte[1025]}) {
            store.saveEvidence(paper.id(), LABEL, bytes);
            assertEquals("Original", title(store, paper));
            assertThrows(IOException.class, () -> rename(store, paper, "Original", "New"));
            assertArrayEquals(bytes, store.readCommittedEvidence(paper.id(), LABEL).orElseThrow());
        }
    }

    @Test void legacyBaselineExplainsWhyItCannotBeRenamed() throws IOException {
        var workspace = home.resolve("old");
        Files.writeString(Files.createDirectories(workspace.resolve("papers/entry")).resolve("main.tex"), "Notes");
        var candidate = LegacyPreview.scan(workspace).papers().getFirst();
        var book = open();
        var paper = book.importLegacy(LegacyCopy.prepare(workspace, candidate));
        var failure = assertThrows(IOException.class, () -> rename(book.store(), paper, paper.title(), "Reading"));
        assertTrue(failure.getMessage().contains("旧项目历史副本只读"), failure.getMessage());
        assertFalse(Files.exists(paper.directory().resolve(LABEL)));
    }
}
