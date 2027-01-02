package com.xenoamess.cyan_potion.laevateinn.notebook;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import static com.xenoamess.cyan_potion.laevateinn.notebook.Notebook.Harness.CODEX;
import static com.xenoamess.cyan_potion.laevateinn.notebook.Notebook.Harness.DIRECT;
import static org.junit.jupiter.api.Assertions.*;

class PaperHarnessTest {
    private static final String STATE = "research/workflow/state.json";
    private static final JsonMapper JSON = new JsonMapper();
    @TempDir Path root;

    private Notebook window() throws IOException {
        return new Notebook(root, root.resolve("player"));
    }

    private byte[] committed(String id) throws IOException {
        return window().store().readCommittedEvidence(id, STATE, 1 << 20).orElseThrow();
    }

    @Test void firstCheckpointIncludesTheChoiceAndReopeningCannotReplaceIt() throws IOException {
        var book = window();
        var card = book.topics().add("Paths", "How many endpoints?");
        var paper = book.startReviewed(card, "", 3, DIRECT);
        String id = paper.id();
        byte[] first = committed(id);
        assertEquals("DIRECT", JSON.readTree(first).path("harness").textValue());
        assertEquals(card.id(), Notebook.inspectCheckpoint(id, first).cardId());
        assertEquals(ResearchRun.start(id, 1, 3), window().run(id).orElseThrow());
        var other = window();
        assertEquals(paper, other.startReviewed(card, "", 7, CODEX));
        assertEquals(paper, other.start(card.id(), ""));
        assertEquals(DIRECT, other.bindHarness(id, CODEX));
        assertArrayEquals(first, committed(id));
        // Repeated checks of a verified choice must not walk Git again on every UI update.
        Path lock = Files.createFile(paper.directory().resolve(".git/refs/heads/master.lock"));
        assertThrows(IOException.class, () -> window().harness(id));
        assertEquals(DIRECT, other.harness(id).orElseThrow());
        Files.delete(lock);

        var pending = book.run(id).orElseThrow().dispatch("draft", "rules");
        book.saveRun(id, pending);
        other.saveRun(id, pending.pause());
        assertEquals(DIRECT, window().harness(id).orElseThrow());
        assertTrue(Notebook.inspectCheckpoint(id, committed(id)).pending());
    }

    @Test void liveCommandRechecksItsHarnessAfterTheProgressQuestionIsSaved() throws Exception {
        var book = window();
        var id = book.start(book.topics().add("Trees", "How many edges?").id(), "", 1).id();
        var pending = book.saveRun(id, book.run(id).orElseThrow().dispatch("draft", "rules"));
        var question = ResearchRun.Instruction.chat("当前进展如何了", false);
        var check = new FutureTask<>(() -> book.harness(id).orElseThrow());
        // The scheduler holds this monitor from reading the current run through committing the message.
        synchronized (book) {
            var reader = Thread.startVirtualThread(check);
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (reader.getState() != Thread.State.BLOCKED && !check.isDone() && System.nanoTime() < deadline)
                Thread.sleep(5);
            assertEquals(Thread.State.BLOCKED, reader.getState());
            book.saveRun(id, pending.post(question));
            assertFalse(check.isDone());
        }
        assertEquals(CODEX, check.get(10, TimeUnit.SECONDS));
        assertEquals(List.of(question), window().run(id).orElseThrow().openMessages());
    }

    @Test void queueHonorsItsChoiceAndExistingOverloadsDefaultToCodex() throws IOException {
        var book = window();
        var queued = book.topics().add("Stars", "Which leaves are adjacent?");
        var id = book.startQueued(queued, "", 2, DIRECT).id();
        assertThrows(IOException.class, () -> book.startQueued(queued, "", 2, CODEX));
        assertEquals(DIRECT, window().harness(id).orElseThrow());
        var a = book.startQueued(book.topics().add("Cycles", "What is the girth?"), "", 2);
        var b = book.startReviewed(book.topics().add("Bounds", "Is it sharp?"), "", 2);
        var c = book.start(book.topics().add("Trees", "How many edges?").id(), "");
        for (var paper : List.of(a, b, c)) {
            assertEquals(CODEX, window().harness(paper.id()).orElseThrow());
        }
    }

    @Test void oldPapersRemainUnboundUntilTwoWindowsAgreeOnOneCommittedChoice() throws Exception {
        var left = window();
        var right = window();
        var card = left.topics().add("Trees", "How many leaves?");
        // A genuine old history has never contained a binding, even in its first commit.
        String id = Notebook.paperId(card);
        left.store().create(id, card.title());
        var old = JSON.createObjectNode().put("id", id).put("imported", false)
                .putPOJO("origin", card).putPOJO("run", ResearchRun.start(id, 1, 3));
        left.store().saveEvidence(id, STATE, JSON.writeValueAsBytes(old));
        left.topics().markStarted(card.id(), id);
        assertTrue(right.harness(id).isEmpty());
        right.startReviewed(card, "", 5, DIRECT);
        var paused = right.run(id).orElseThrow().pause();
        right.saveRun(id, paused);
        assertFalse(JSON.readTree(committed(id)).has("harness"));
        var gate = new CyclicBarrier(2);
        try (var tasks = Executors.newVirtualThreadPerTaskExecutor()) {
            var one = tasks.submit(() -> {
                gate.await(10, TimeUnit.SECONDS);
                return left.bindHarness(id, DIRECT);
            });
            var two = tasks.submit(() -> {
                gate.await(10, TimeUnit.SECONDS);
                return right.bindHarness(id, CODEX);
            });
            var winner = one.get(30, TimeUnit.SECONDS);
            assertEquals(winner, two.get(30, TimeUnit.SECONDS));
            assertEquals(winner.name(), JSON.readTree(committed(id)).path("harness").textValue());
            assertEquals(winner, window().bindHarness(id, winner == DIRECT ? CODEX : DIRECT));
        }
        assertEquals(paused, window().run(id).orElseThrow());
        assertEquals(card, window().origin(id).orElseThrow());

        left.store().saveEvidence(id, STATE, JSON.writeValueAsBytes(old));
        assertThrows(IOException.class, () -> window().bindHarness(id, DIRECT));
    }

    @Test void deletingTheChoiceCannotMakeANewPaperEligibleForMigration() throws IOException {
        var book = window();
        var card = book.topics().add("Paths", "How many endpoints?");
        String id = book.startReviewed(card, "", 3, DIRECT).id();
        var checkpoint = (ObjectNode) JSON.readTree(committed(id));
        checkpoint.remove("harness");
        byte[] missing = JSON.writeValueAsBytes(checkpoint);
        book.store().saveEvidence(id, STATE, missing);
        // An unrelated commit must not hide the earlier binding.
        book.store().saveEvidence(id, "research/note.txt", new byte[]{1});
        assertThrows(IOException.class, () -> book.harness(id));
        assertThrows(IOException.class, () -> window().harness(id));
        assertThrows(IOException.class, () -> window().bindHarness(id, CODEX));
        assertThrows(IOException.class, () -> window().startReviewed(card, "", 5, CODEX));
        var paused = book.run(id).orElseThrow().pause();
        assertThrows(IOException.class, () -> window().saveRun(id, paused));
        assertArrayEquals(missing, committed(id));
        book.store().saveEvidence(id, STATE, JSON.writeValueAsBytes(checkpoint.put("harness", "CODEX")));
        assertThrows(IOException.class, () -> window().bindHarness(id, CODEX));
    }

    @Test void aConflictingChoiceRemainsInvalidEvenWhenCommitted() throws IOException {
        var book = window();
        var card = book.topics().add("Paths", "How many endpoints?");
        String id = book.startReviewed(card, "", 3, DIRECT).id();
        var checkpoint = (ObjectNode) JSON.readTree(committed(id));
        var changed = JSON.writeValueAsBytes(checkpoint.put("harness", "CODEX"));
        book.store().saveEvidence(id, STATE, changed);
        assertThrows(IOException.class, () -> book.harness(id));
        assertThrows(IOException.class, () -> window().harness(id));
        assertThrows(IOException.class, () -> window().bindHarness(id, CODEX));
        assertArrayEquals(changed, committed(id));
    }

    @Test void deletedCheckpointAndLostProfileLinkDoNotAuthorizeAnotherOpening() throws Exception {
        var book = window();
        var card = book.topics().add("Paths", "How many endpoints?");
        var id = Notebook.paperId(card);
        assertFalse(book.exists(id));
        var profile = root.resolve("player/topics/pool.json");
        byte[] unlinked = Files.readAllBytes(profile);
        var paper = book.startReviewed(card, "", 3, DIRECT);
        var renamed = Files.move(paper.directory(), book.collection().resolve("renamed"));
        assertTrue(window().exists(id));
        assertEquals(DIRECT, window().harness(id).orElseThrow());
        Files.write(profile, unlinked);
        Files.delete(renamed.resolve(STATE));
        assertThrows(IOException.class, () -> window().bindHarness(id, CODEX));
        assertThrows(IOException.class, () -> window().startReviewed(card, "", 3, CODEX));

        // Commit the deletion in this synthetic local repository. A clean worktree alone
        // now looks just like an empty workspace whose first checkpoint was interrupted.
        var builder = new ProcessBuilder("git", "--git-dir=.git", "--work-tree=.",
                "-c", "core.hooksPath=/dev/null", "-c", "user.name=Test", "-c", "user.email=test@example.invalid",
                "commit", "--quiet", "--only", "-m", "Remove synthetic checkpoint", "--", STATE)
                .directory(renamed.toFile()).redirectErrorStream(true);
        builder.environment().keySet().removeIf(key -> key.toUpperCase(Locale.ROOT).startsWith("GIT_"));
        builder.environment().put("GIT_CONFIG_NOSYSTEM", "1");
        builder.environment().put("GIT_CONFIG_GLOBAL", "/dev/null");
        var process = builder.start();
        assertTrue(process.waitFor(30, TimeUnit.SECONDS));
        assertEquals(0, process.exitValue());
        assertTrue(book.store().readCommittedEvidence(id, STATE, 1 << 20).isEmpty());
        assertThrows(IOException.class, () -> window().startReviewed(card, "4.22.0", 3, CODEX));
        assertTrue(Files.notExists(renamed.resolve(STATE)));
        assertTrue(Files.notExists(renamed.resolve("lean/lean-toolchain")));
        assertArrayEquals(unlinked, Files.readAllBytes(profile));
    }

    @Test void damagedChoicesCannotBeMistakenForOldPapers() throws IOException {
        var book = window();
        var paper = book.start(book.topics().add("Trees", "How many edges?").id(), "");
        var id = paper.id();
        var state = (ObjectNode) JSON.readTree(committed(id));
        for (var bad : List.of(state.deepCopy().putNull("harness"), state.deepCopy().put("harness", 1),
                state.deepCopy().put("harness", "OTHER"))) {
            var bytes = JSON.writeValueAsBytes(bad);
            Files.write(paper.directory().resolve(STATE), bytes);
            assertThrows(IOException.class, () -> book.harness(id));
            assertThrows(IOException.class, () -> book.bindHarness(id, CODEX));
            assertThrows(IOException.class, () -> Notebook.inspectCheckpoint(id, bytes));
            assertArrayEquals(bytes, Files.readAllBytes(paper.directory().resolve(STATE)));
        }
    }

    @Test void importedPdfStaysReadOnlyWithItsOriginalSchema() throws IOException {
        var book = window();
        var pdf = Files.write(root.resolve("Reading.pdf"), PaperPdf.draft("Trees", "Reading copy."));
        String id = book.importPdf(pdf).id();
        byte[] first = committed(id);
        assertFalse(JSON.readTree(first).has("harness"));
        assertTrue(window().harness(id).isEmpty());
        assertThrows(IOException.class, () -> book.bindHarness(id, DIRECT));
        assertArrayEquals(first, committed(id));
        var invalid = ((ObjectNode) JSON.readTree(first)).put("harness", "CODEX");
        assertThrows(IOException.class, () -> Notebook.inspectCheckpoint(id, JSON.writeValueAsBytes(invalid)));
    }
}
