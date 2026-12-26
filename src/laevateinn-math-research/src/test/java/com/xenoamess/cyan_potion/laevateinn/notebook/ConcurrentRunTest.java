package com.xenoamess.cyan_potion.laevateinn.notebook;

import com.xenoamess.cyan_potion.laevateinn.lean.LeanToolchains;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class ConcurrentRunTest {
    @TempDir Path home;

    @Test
    void secondWindowCompletesInterruptedOpeningWithoutRewritingTheFirstPin() throws Exception {
        var profile = home.resolve("profile");
        var first = new Notebook(home, profile);
        var second = new Notebook(home, profile);
        var card = first.topics().add("Test", "Why?");
        var id = UUID.nameUUIDFromBytes(("paper:" + card.id()).getBytes(StandardCharsets.UTF_8)).toString();
        var paper = first.store().create(id, card.title());
        // Simulate an interruption after the pin commit but before the workflow and card link.
        String path = "lean/lean-toolchain";
        byte[] pin = "leanprover/lean4:v4.21.0\r\n".getBytes(StandardCharsets.UTF_8);
        first.store().saveEvidence(id, path, pin);

        assertEquals(paper, second.start(card.id(), "4.22.0"));
        assertEquals("leanprover/lean4:v4.21.0", LeanToolchains.readLock(paper.directory()).orElseThrow());
        assertArrayEquals(pin, first.store().readEvidence(id, path).orElseThrow());
        assertEquals(card, first.origin(id).orElseThrow());
        assertEquals(id, first.topics().cards().getFirst().paperId());
    }

    @Test
    void competingCheckpointsCannotDiscardACommittedInstruction() throws Exception {
        var profile = home.resolve("profile");
        var a = new Notebook(home, profile);
        var b = new Notebook(home, profile);
        var paper = a.start(a.topics().add("Test", "Is it true?").id(), "");
        String id = paper.id();
        var first = a.run(id).orElseThrow().instruct("a", "First question");
        var second = b.run(id).orElseThrow().instruct("b", "Second question");
        var start = new CyclicBarrier(2);
        try (var writers = Executors.newFixedThreadPool(2)) {
            var left = writers.submit(() -> trySave(a, first, start));
            var right = writers.submit(() -> trySave(b, second, start));
            boolean aSaved = left.get(45, TimeUnit.SECONDS);
            boolean bSaved = right.get(45, TimeUnit.SECONDS);
            assertNotEquals(aSaved, bSaved);
            var winner = aSaved ? first : second;
            var loser = aSaved ? second : first;
            assertEquals(winner, new Notebook(home, profile).run(id).orElseThrow());
            var branch = paper.directory().resolve(".git/refs/heads/master");
            String head = Files.readString(branch);
            assertThrows(IOException.class, () -> b.saveRun(id, loser.pause()));
            a.saveRun(id, winner);
            assertEquals(head, Files.readString(branch));
            b.saveRun(id, winner.stop());
            assertEquals(winner.stop(), a.run(id).orElseThrow());
        }
    }

    @Test
    void comparesActualStoredBytesRatherThanReencodingTheOldCheckpoint() throws IOException {
        var book = new Notebook(home, home.resolve("profile"));
        String id = book.start(book.topics().add("Question", "Why?").id(), "").id();
        var next = book.run(id).orElseThrow().pause();
        String path = "research/workflow/state.json";
        var before = book.store().readEvidence(id, path).orElseThrow();
        String padded = "  " + new String(before, StandardCharsets.UTF_8) + "\n";
        book.store().saveEvidence(id, path, padded.getBytes(StandardCharsets.UTF_8));
        book.saveRun(id, next);
        assertEquals(next, book.run(id).orElseThrow());
    }

    private static boolean trySave(Notebook window, ResearchRun next, CyclicBarrier start) throws Exception {
        start.await(10, TimeUnit.SECONDS);
        try {
            window.saveRun(next.id(), next);
            return true;
        } catch (IOException conflict) {
            return false;
        }
    }
}
