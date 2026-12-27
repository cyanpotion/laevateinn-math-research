package com.xenoamess.cyan_potion.laevateinn.notebook;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Card;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class QueuedOpeningTest {
    private static final Path GAME = Path.of("");
    @TempDir Path root;

    private Notebook window() throws IOException {
        return new Notebook(GAME, root.resolve("player"), root.resolve("shelf"));
    }

    private static void reject(Notebook book, Card expected) {
        assertThrows(IOException.class, () -> book.checkQueued(expected));
        assertThrows(IOException.class, () -> book.startQueued(expected, "stable", 2));
    }

    @Test void previewMakesNoProjectAndOnlyANewUnlinkedCardCanStartAnIdleRun() throws Exception {
        var book = window();
        var card = book.topics().add("Paths", "How many leaves?");
        String id = UUID.nameUUIDFromBytes(("paper:" + card.id()).getBytes(UTF_8)).toString();
        assertEquals(id, Notebook.paperId(card));
        Path pool = root.resolve("player/topics/pool.json");
        byte[] before = Files.readAllBytes(pool);
        book.checkQueued(card);
        window().checkQueued(card);
        assertArrayEquals(before, Files.readAllBytes(pool));
        assertTrue(Files.notExists(book.collection()));
        assertThrows(IllegalArgumentException.class, () -> book.startQueued(card, "stable", 0));

        var paper = book.startQueued(card, "stable", 3);
        assertEquals(id, paper.id());
        assertTrue(Files.isDirectory(paper.directory().resolve(".git")));
        assertEquals(card, book.origin(id).orElseThrow());
        assertEquals(ResearchRun.start(id, 1, 3), book.run(id).orElseThrow());
        var linked = window().topics().cards().getFirst();
        assertEquals(id, linked.paperId());
        assertEquals(id, Notebook.paperId(linked));
        reject(window(), card);
        reject(book, linked);
        assertEquals(paper, window().start(card.id(), "", 7));
        assertEquals(ResearchRun.start(id, 1, 3), book.run(id).orElseThrow());
    }

    @Test void staleTrashDisappearanceAndForeignLinksCannotGrantANewOpening() throws Exception {
        var desk = window();
        var other = window();
        var card = desk.topics().add("Cycles", "What is the girth?");
        desk.checkQueued(card);
        var hidden = other.topics().trash(card.id());
        reject(desk, card);
        reject(desk, hidden);
        other.topics().restore(card.id());
        var linked = other.topics().markStarted(card.id(), "previous-project");
        assertEquals("previous-project", Notebook.paperId(linked));
        reject(desk, card);
        reject(desk, linked);
        Files.delete(root.resolve("player/topics/pool.json"));
        reject(desk, card);
        assertTrue(Files.notExists(desk.collection()));
    }

    @Test void aRealReappraisalWithIdenticalManualWordingAndASubsequentFreezeBothRevokeConsent() throws Exception {
        var desk = window();
        var pool = window().topics();
        var card = pool.add("树的叶子", "最长路怎样结束？");
        desk.checkQueued(card);
        var data = new JsonMapper().createObjectNode().put("cutoff", "2025-01-01");
        var row = data.putArray("candidates").addObject().put("title", "最长路端点").put("question", "两端都是叶子吗？")
                .put("field", "图论").put("source", "https://example.invalid/trees").put("overlap", "clear")
                .put("confidence", "中").put("decision", "未入选").put("reason", "需复核").put("condition", "核对推广")
                .put("evidence", "第 2 节").put("previousId", card.id()).put("previousBatchId", "")
                .put("change", "明确量词");
        var points = row.putArray("points");
        for (int i = 0; i < 8; i++) points.add(2);
        var updated = pool.accept(10, "", List.of(), data.toString()).cards().getFirst();
        assertEquals(card.title(), updated.title());
        assertEquals(card.question(), updated.question());
        reject(desk, card);
        desk.checkQueued(updated);
        row.put("previousBatchId", updated.batchId()).put("freeze", "需核对来源");
        pool.accept(10, "", List.of(), data.toString());
        var frozen = pool.cards().getFirst();
        assertEquals("冻结", frozen.grade());
        reject(desk, updated);
        reject(desk, frozen);
        assertTrue(Files.notExists(desk.collection()));
    }

    @Test void anUnlinkedRepositoryIsRecoverableOnlyByAnExplicitSingleOpening() throws Exception {
        var desk = window();
        var card = desk.topics().add("Stars", "Which leaves are adjacent?");
        Path pool = root.resolve("player/topics/pool.json");
        byte[] prior = Files.readAllBytes(pool);
        var paper = desk.start(card.id(), "", 5);
        var state = desk.run(paper.id()).orElseThrow().instruct("one", "限定为有限星图。");
        desk.saveRun(paper.id(), state);
        Files.write(pool, prior);
        Files.move(paper.directory(), desk.collection().resolve("renamed"));
        var other = window();
        reject(other, card);
        assertThrows(IOException.class, () -> other.store().createNew(paper.id(), "Different"));
        assertArrayEquals(prior, Files.readAllBytes(pool));
        assertEquals(state, other.run(paper.id()).orElseThrow());
        assertEquals(paper.id(), other.start(card.id(), "stable").id());
        assertEquals(state, other.run(paper.id()).orElseThrow());
        assertEquals(1, desk.store().list().size());
    }

    @Test void anIncompleteDestinationIsNeverReusedOrRemoved() throws Exception {
        var book = window();
        var card = book.topics().add("Vertices", "What is the maximum degree?");
        var directory = Files.createDirectories(book.collection().resolve("paper-" + Notebook.paperId(card)));
        var marker = Files.writeString(directory.resolve("notes"), "untouched");
        reject(book, card);
        assertEquals("untouched", Files.readString(marker));
        assertTrue(Files.notExists(directory.resolve(".git")));
        assertEquals(card, book.topics().cards().getFirst());
    }

    @Test void preflightAndCommitBothRejectArchiveAndPastCollectionConflicts() throws Exception {
        var book = window();
        var archived = book.topics().add("An unrelated title", "ＬＥＡＦ counts？");
        var past = book.topics().add("Earlier trees", "Is there a sharp bound?");
        book.checkQueued(archived);
        book.checkQueued(past);
        var owner = new Notebook(GAME, root.resolve("another"), book.collection());
        var paper = owner.start(owner.topics().add("Trees", "How many vertices?").id(), "");
        owner.saveDraft(paper.id(), "Leaf-counts", "A synthetic example.");
        book.topics().rememberShelf(List.of("Earlier trees"));
        for (var card : List.of(archived, past)) {
            assertThrows(Notebook.DuplicateTopic.class, () -> book.checkQueued(card));
            assertThrows(Notebook.DuplicateTopic.class, () -> book.startQueued(card, "", 3));
        }
        assertEquals(1, book.store().list().size());
        assertEquals(List.of(archived, past), book.topics().cards());
    }

    @Test void simultaneousProfilesMustRepeatTheOverlapCheckWithinTheCollectionLock() throws Exception {
        var first = window();
        var second = new Notebook(GAME, root.resolve("guest"), first.collection());
        var one = first.topics().add("Paths", "How many endpoints?");
        var two = second.topics().add("Chains", "HOW MANY endpoints？");
        var gate = new CyclicBarrier(2);
        try (var tasks = Executors.newVirtualThreadPerTaskExecutor()) {
            var left = tasks.submit(() -> attempt(first, one, gate));
            var right = tasks.submit(() -> attempt(second, two, gate));
            assertNotEquals(left.get(60, TimeUnit.SECONDS), right.get(60, TimeUnit.SECONDS));
        }
        assertEquals(1, first.store().list().size());
        assertNotEquals(first.topics().cards().getFirst().started(), second.topics().cards().getFirst().started());
    }

    @Test void concurrentWindowsCannotBothTakeOneAuthorizationEvenAcrossCollections() throws Exception {
        var first = window();
        for (boolean separate : List.of(false, true)) {
            var other = new Notebook(GAME, root.resolve("player"),
                    separate ? root.resolve("second") : first.collection());
            String title = separate ? "Paths" : "Stars";
            var card = first.topics().add(title, "Count " + title);
            var gate = new CyclicBarrier(2);
            try (var tasks = Executors.newVirtualThreadPerTaskExecutor()) {
                var left = tasks.submit(() -> attempt(first, card, gate));
                var right = tasks.submit(() -> attempt(other, card, gate));
                assertNotEquals(left.get(60, TimeUnit.SECONDS), right.get(60, TimeUnit.SECONDS));
            }
            String id = Notebook.paperId(card);
            long copies = first.store().list().stream().filter(p -> p.id().equals(id)).count();
            if (separate) copies += other.store().list().stream().filter(p -> p.id().equals(id)).count();
            assertEquals(1, copies);
            assertTrue(first.topics().cards().stream().anyMatch(c -> id.equals(c.paperId())));
        }
    }

    private static boolean attempt(Notebook book, Card card, CyclicBarrier gate) throws Exception {
        book.checkQueued(card);
        gate.await(10, TimeUnit.SECONDS);
        try {
            book.startQueued(card, "stable", 4);
            return true;
        } catch (IOException conflict) {
            return false;
        }
    }
}
