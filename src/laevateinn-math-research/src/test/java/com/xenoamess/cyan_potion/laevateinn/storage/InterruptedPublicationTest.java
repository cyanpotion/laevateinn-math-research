package com.xenoamess.cyan_potion.laevateinn.storage;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

final class InterruptedPublicationTest {
    @TempDir Path shelf;

    @Test void failedGitCommitKeepsThePriorEditionVisibleAcrossReopens() throws IOException {
        var store = new PaperStore(shelf);
        Path root = store.create("paper", "A path").directory();
        byte[] first = "previous pdf".getBytes(UTF_8);
        store.saveDraft("paper", "previous manuscript", first);
        store.saveEvidence("paper", "research/workflow/state.json", "progress".getBytes(UTF_8));
        Path manifest = root.resolve("paper.json");
        String prior = Files.readString(manifest);
        // Git can still stage the new files but cannot update HEAD.
        var refLock = Files.createFile(root.resolve(".git/refs/heads/master.lock"));
        assertThrows(IOException.class,
                () -> store.saveDraft("paper", 1, "uncommitted manuscript", "second pdf".getBytes(UTF_8)));
        Files.delete(refLock);
        assertNotEquals(prior, Files.readString(manifest));
        assertEquals(prior, Files.readString(root.resolve(".local/save-pending.json")));
        assertEquals("uncommitted manuscript", Files.readString(root.resolve("editions/v002/main.tex")));

        var reader = new PaperStore(shelf);
        assertEquals(1, reader.list().getFirst().versions().size());
        assertEquals(1, reader.open("paper").versions().size());
        assertEquals("previous manuscript", reader.readVersion("paper", 1));
        assertArrayEquals(first, reader.readPdf("paper", 1, first.length));
        assertThrows(IOException.class, () -> reader.readVersion("paper", 2));
        assertThrows(IOException.class, () -> reader.readDraft("paper"));
        assertThrows(IOException.class, () -> reader.pdf("paper", 0));
        assertThrows(IOException.class, () -> reader.pdf("paper", 2));
        var item = reader.readShelf(1).getFirst();
        assertTrue(item.incomplete());
        assertEquals(Optional.of("previous manuscript"), item.source());
        assertTrue(item.workflow().isEmpty());
        assertThrows(IOException.class, () -> reader.saveEvidence("paper", "research/test", first));
        assertThrows(IOException.class, () -> reader.saveDraft("paper", 1, "another", null));
        assertEquals("uncommitted manuscript", Files.readString(root.resolve("manuscript/main.tex")));
    }

    @Test void failedWorkflowCommitDoesNotPublishProgressThroughTheNotebookOrShelf() throws IOException {
        var profile = shelf.resolve("player");
        var desk = new Notebook(shelf, profile);
        var card = desk.topics().add("Paths", "How many paths are there?");
        var paper = desk.start(card.id(), "stable");
        var initial = desk.run(paper.id()).orElseThrow();
        var lock = Files.createFile(paper.directory().resolve(".git/refs/heads/master.lock"));
        assertThrows(IOException.class, () -> desk.saveRun(paper.id(), initial.stop()));
        Files.delete(lock);
        var reopened = new Notebook(shelf, profile);
        assertEquals(initial, reopened.run(paper.id()).orElseThrow());
        assertTrue(Files.readString(paper.directory().resolve("research/workflow/state.json")).contains("STOPPED"));
        assertThrows(IOException.class, () -> reopened.saveRun(paper.id(), initial.pause()));
        var item = reopened.store().readShelf(1).getFirst();
        assertTrue(item.incomplete());
        assertTrue(item.workflow().isEmpty());
        Files.writeString(paper.directory().resolve(".local/evidence-prior"), "damaged");
        assertThrows(IOException.class, () -> reopened.run(paper.id()));
    }

    @Test void failedFirstEvidenceCommitCannotCreateAVisibleResult() throws IOException {
        var store = new PaperStore(shelf);
        var root = store.create("p", "A tree").directory();
        String file = "research/claims.json";
        var lock = Files.createFile(root.resolve(".git/refs/heads/master.lock"));
        byte[] proposal = "pending".getBytes(UTF_8);
        assertThrows(IOException.class, () -> store.saveEvidence("p", file, proposal));
        Files.delete(lock);
        assertTrue(new PaperStore(shelf).readEvidence("p", file, 0).isEmpty());
        assertArrayEquals(proposal, Files.readAllBytes(root.resolve(file)));
    }

    @Test void evidenceReadUsesAByteBudgetAndDistinguishesAbsentFromEmpty() throws IOException {
        var store = new PaperStore(shelf);
        Path root = store.create("p", "Evidence").directory();
        String name = "research/notes.txt";
        assertTrue(store.readEvidence("p", name, 0).isEmpty());
        store.saveEvidence("p", name, new byte[0]);
        assertArrayEquals(new byte[0], store.readEvidence("p", name, 0).orElseThrow());
        byte[] expected = "数学".getBytes(UTF_8);
        store.saveEvidence("p", name, expected);
        assertThrows(IOException.class, () -> store.readEvidence("p", name, -1));
        assertThrows(IOException.class, () -> store.readEvidence("p", name, expected.length - 1));
        assertArrayEquals(expected, store.readEvidence("p", name, expected.length).orElseThrow());
        assertArrayEquals(expected, Files.readAllBytes(root.resolve(name)));
    }
}
