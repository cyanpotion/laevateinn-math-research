package com.xenoamess.cyan_potion.laevateinn.notebook;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.*;

class SharedOpeningTest {
    @TempDir Path root;

    @Test void openingChecksEveryVerifiedTitleIncludingRenamesAfterTheCardWasAdded() throws Exception {
        var writer = new Notebook(root, root.resolve("writer"));
        var guest = new Notebook(root, root.resolve("guest"));
        var origin = writer.topics().add("Initial question", "Count the paths.");
        var first = writer.start(origin.id(), "stable");
        var earlier = guest.topics().add("Unique proposal", "A FIRST manuscript title？");
        writer.saveDraft(first.id(), "A first manuscript title", "Unpublished text.");
        writer.saveDraft(first.id(), "A second manuscript title", "Updated text.");
        var current = writer.topics().add("Ａ second-manuscript title", "Is the bound sharp?");
        assertThrows(IOException.class, () -> guest.start(earlier.id(), "stable"));
        assertThrows(IOException.class, () -> writer.start(current.id(), "stable"));
        assertEquals(first.id(), writer.start(origin.id(), "stable").id());
        assertEquals(1, writer.store().list().size());
        assertFalse(guest.topics().cards().getFirst().started());
        assertFalse(writer.topicShelf().localExclusions().contains("Unpublished text."));
        assertEquals(java.util.List.of(origin.title()), writer.topicShelf().titles());
        var archived = writer.store().topicArchives().getFirst();
        assertThrows(IOException.class, () -> archived.goal("research/workflow/state.json"));
        assertThrows(IOException.class, () -> archived.source(0));
    }

    @Test void aChangedArchiveCannotAddAnUnverifiedTitleOrHideOtherEditions() throws Exception {
        var book = new Notebook(root, root.resolve("player"));
        var first = book.start(book.topics().add("Card title", "A question").id(), "stable");
        book.saveDraft(first.id(), "Original title", "One.");
        var second = book.saveDraft(first.id(), "Updated title", "Two.");
        Files.writeString(second.versions().getFirst().source(),
                DraftSource.write(new Notebook.Draft("External edit", "Modified source.")));
        var reopened = new Notebook(root, root.resolve("player"));
        var excluded = reopened.topicShelf().localExclusions();
        assertFalse(excluded.contains("External edit"));
        assertTrue(excluded.contains("A question"));
        assertTrue(excluded.contains("Updated title"));
    }

    @Test void rechecksTheChosenCollectionBeforeCreatingARepository() throws IOException {
        var owner = new Notebook(root, root.resolve("owner"));
        Path guest = root.resolve("guest");
        var separate = new Notebook(root, guest, root.resolve("empty"));
        var earlier = separate.topics().add("Different title", "HOW  many leaves？");
        var card = owner.topics().add("Forest edges", "How many leaves?");
        var started = owner.start(card.id(), "stable");
        owner.saveDraft(started.id(), "Observations", "PRIVATE text about a forest.");
        var shared = new Notebook(root, guest);
        var sameTitle = shared.topics().add("ＦＯＲＥＳＴ-edges", "Count rooted trees.");
        for (var duplicate : java.util.List.of(earlier, sameTitle)) {
            var failure = assertThrows(IOException.class, () -> shared.start(duplicate.id(), "stable"));
            assertTrue(failure.getMessage().contains("重复"));
            assertFalse(failure.getMessage().contains("PRIVATE"));
            assertFalse(failure.getMessage().contains("Forest"));
            assertFalse(failure.getMessage().contains(root.toString()));
        }
        assertEquals(1, shared.store().list().size());
        assertTrue(shared.topics().cards().stream().noneMatch(c -> c.started()));
        assertEquals(started.id(), owner.start(card.id(), "stable").id());
        var distinct = shared.topics().add("Cycles in forests", "Which forests are acyclic?");
        shared.start(distinct.id(), "");
        assertEquals(2, shared.store().list().size());
        assertTrue(separate.start(earlier.id(), "").versions().isEmpty());
    }

    @Test void recoveringTheProfileLinkForTheOriginalCardReusesTheOpening() throws IOException {
        Path profile = root.resolve("player");
        var book = new Notebook(root, profile);
        var card = book.topics().add("Leaf counts", "How many leaves does a star have?");
        Path pool = profile.resolve("topics/pool.json");
        byte[] beforeLink = Files.readAllBytes(pool);
        var opened = book.start(card.id(), "", 17);
        var run = book.run(opened.id()).orElseThrow().instruct("keep", "Use finite stars.");
        assertEquals(17, run.limit());
        book.saveRun(opened.id(), run);
        Files.write(pool, beforeLink);
        var resumed = new Notebook(root, profile);
        assertEquals(opened, resumed.start(card.id(), ""));
        assertEquals(run, resumed.run(opened.id()).orElseThrow());
        assertEquals(opened.id(), resumed.topics().cards().getFirst().paperId());
        assertEquals(1, resumed.store().list().size());
    }

    @Test void simultaneousProfilesCannotBothStartTheSameQuestion() throws Exception {
        var a = new Notebook(root, root.resolve("a"));
        var b = new Notebook(root, root.resolve("b"));
        String left = a.topics().add("Left", "Maximum degree?").id();
        String right = b.topics().add("Right", "Maximum degree?").id();
        var gate = new CyclicBarrier(2);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var one = pool.submit(() -> attempt(a, left, gate));
            var two = pool.submit(() -> attempt(b, right, gate));
            assertNotEquals(one.get(), two.get());
        }
        assertEquals(1, a.store().list().size());
        assertNotEquals(a.topics().cards().getFirst().started(), b.topics().cards().getFirst().started());
    }

    private static boolean attempt(Notebook book, String card, CyclicBarrier gate) throws Exception {
        gate.await();
        try {
            book.start(card, "");
            return true;
        } catch (IOException conflict) {
            assertTrue(conflict.getMessage().contains("重复"), conflict.getMessage());
            return false;
        }
    }
}
