package com.xenoamess.cyan_potion.laevateinn.notebook;

import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles.Preference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class NotebookReconnectTest {
    @TempDir Path root;

    @Test void restartingWithAMissingSelectedShelfRequiresReopeningItAfterReconnect() throws IOException {
        Path shelf = Files.createDirectory(root.resolve("已选论文库"));
        Path player = root.resolve("player");
        Preference.COLLECTION.save(player, shelf.toString());
        Path offline = Files.move(shelf, root.resolve("离线"));
        var book = new Notebook(root, player, shelf);
        var card = book.topics().add("Paths", "How long?");
        assertThrows(IOException.class, () -> book.start(card.id(), "stable"));
        assertTrue(Files.notExists(shelf));
        assertEquals(shelf.toString(), Preference.COLLECTION.read(player).orElseThrow());

        Files.move(offline, shelf);
        assertThrows(IOException.class, () -> book.start(card.id(), "stable"));
        var reopened = new Notebook(root, player, shelf);
        assertEquals(Notebook.paperId(card), reopened.start(card.id(), "stable").id());
    }

    @Test void sharedMigrationLockPreventsPdfImportUntilReleased() throws IOException {
        Path shelf = Files.createDirectory(root.resolve("论文"));
        var book = new Notebook(root, root.resolve("player"), shelf);
        var pdf = Files.write(root.resolve("notes.pdf"), PaperPdf.draft("Notes", "Example"));
        Path opening = Files.createFile(shelf.resolve(".opening.lock"));
        try (var channel = FileChannel.open(opening); var lock = channel.lock(0, Long.MAX_VALUE, true)) {
            assertTrue(lock.isValid());
            assertThrows(IOException.class, () -> book.importPdf(pdf));
            assertTrue(book.store().list().isEmpty());
        }
        assertEquals(Notebook.Kind.IMPORTED, book.kind(book.importPdf(pdf).id()));
    }

    @Test void disconnectedShelfIsNotRecreatedAndTheOriginalCanResume() throws IOException {
        Path shelf = root.resolve("外置盘/论文");
        var book = new Notebook(root, root.resolve("player"), shelf);
        var first = book.topics().add("Trees", "How many edges?");
        assertTrue(Files.notExists(shelf));
        var paper = book.start(first.id(), "stable");
        book.saveDraft(paper.id(), "Trees", "A tree has no cycles.");
        var next = book.topics().add("Paths", "How many endpoints?");
        var pool = book.topics().cards();
        Path offline = Files.move(shelf.getParent(), root.resolve("离线"));

        assertThrows(IOException.class, () -> book.start(next.id(), "stable"));
        assertTrue(Files.notExists(shelf.getParent()));
        assertEquals(pool, book.topics().cards());

        Files.move(offline, shelf.getParent());
        assertEquals("A tree has no cycles.", book.draft(paper.id(), 1).orElseThrow().body());
        assertEquals(Notebook.paperId(next), book.start(next.id(), "stable").id());
        assertEquals(2, book.store().list().size());
    }

    @Test void importedAndReopenedShelfRejectsAReplacementAtTheSamePath() throws IOException {
        Path shelf = root.resolve("论文");
        Path player = root.resolve("player");
        var first = new Notebook(root, player, shelf);
        var pdf = Files.write(root.resolve("notes.pdf"), PaperPdf.draft("Notes", "Example"));
        var imported = first.importPdf(pdf);
        var reopened = new Notebook(root, player, shelf);
        var card = reopened.topics().add("Paths", "How long?");
        Path offline = Files.move(shelf, root.resolve("离线"));

        assertThrows(IOException.class, () -> first.importPdf(pdf));
        assertTrue(Files.notExists(shelf));
        Files.createDirectory(shelf);
        assertThrows(IOException.class, () -> reopened.startQueued(card, "stable", 3));
        assertThrows(IOException.class, () -> reopened.importPdf(pdf));
        try (var contents = Files.list(shelf)) {
            assertEquals(0, contents.count());
        }
        assertEquals(card, reopened.topics().cards().getFirst());

        Files.move(shelf, root.resolve("占位"));
        Files.move(offline, shelf);
        assertEquals(Notebook.Kind.IMPORTED, reopened.kind(imported.id()));
        assertEquals(Notebook.paperId(card), reopened.startQueued(card, "stable", 3).id());
    }

    @Test void samePaperInAnotherShelfDoesNotAuthorizeAnOutstandingEdit() throws IOException {
        var book = new Notebook(root, root.resolve("player"));
        var paper = book.start(book.topics().add("Paths", "How long?").id(), "stable");
        var run = book.run(paper.id()).orElseThrow();
        Path shelf = book.collection();
        Path offline = Files.move(shelf, root.resolve("离线"));
        Files.createDirectory(shelf);
        Path original = offline.resolve(paper.directory().getFileName());
        Files.move(original, paper.directory());

        assertThrows(IOException.class, () -> book.saveDraft(paper.id(), 0, "Paths", "An edit."));
        assertThrows(IOException.class, () -> book.saveRun(paper.id(), run.pause()));
        assertTrue(book.store().open(paper.id()).versions().isEmpty());
        assertEquals(run, book.run(paper.id()).orElseThrow());

        Files.move(paper.directory(), original);
        Files.move(shelf, root.resolve("占位"));
        Files.move(offline, shelf);
        assertEquals(1, book.saveDraft(paper.id(), 0, "Paths", "An edit.").versions().size());
        assertEquals(run.pause(), book.saveRun(paper.id(), run.pause()));
    }
}
