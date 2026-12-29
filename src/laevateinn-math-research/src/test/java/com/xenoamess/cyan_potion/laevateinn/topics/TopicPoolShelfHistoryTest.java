package com.xenoamess.cyan_potion.laevateinn.topics;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class TopicPoolShelfHistoryTest {
    @TempDir Path home;

    private Notebook window() throws IOException {
        return new Notebook(Path.of(""), home.resolve("profile"), home.resolve("shelf"));
    }

    private static TopicPool.Card review(TopicPool pool, String title, String question, TopicPool.Card previous)
            throws IOException {
        String link = previous == null ? "" : """
                ,"previousId":"%s","previousBatchId":"%s","change":"明确量词"
                """.formatted(previous.id(), previous.batchId());
        return pool.accept(10, "", List.of(), """
                {"cutoff":"2025-01-01","candidates":[
                  {"title":"%s","question":"%s","source":"https://example.invalid/trees",
                   "field":"图论","confidence":"中","decision":"未入选","reason":"需复核","overlap":"clear",
                   "points":[2,2,2,2,2,2,2,2],"condition":"检查推广","evidence":"第 2 节"%s}]}
                """.formatted(title, question, link)).cards().getFirst();
    }

    @Test
    void reappraisedRescueKeepsItsOriginalWordingForPoolAndShelfChecks() throws IOException {
        var pool = window().topics();
        var batch = pool.accept(1, "", List.of(), """
                {"cutoff":"2025-01-01","candidates":[
                  {"title":"Tree paths","question":"Does a longest path end at leaves?"},
                  {"title":"Another title","question":"Does a longest path end at leaves?"}]}
                """);
        var original = pool.rescue(batch.discards().getFirst().id());
        assertEquals("F", original.grade());
        var revised = review(pool, "Leaf endpoints", "How many endpoints?", original);

        var reopened = window().topics();
        assertEquals(batch, reopened.batches().getFirst());
        assertEquals(List.of(revised), reopened.latestReveal().orElseThrow().cards());
        reopened.rememberShelf(List.of(original.question()));
        assertAll(
                () -> assertTrue(reopened.knownOnShelf(revised, List.of(original.title()))),
                () -> assertTrue(window().topics().knownOnPastShelf(revised)),
                () -> assertThrows(IllegalStateException.class, () -> reopened.add(original.title(), "A different question?")),
                () -> assertThrows(IllegalArgumentException.class, () -> reopened.rescue(batch.discards().getLast().id())));
        assertEquals(List.of(revised), reopened.cards());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void oldDrawWordingAndPrivateManualAliasesBlockOpeningAfterShelfChange(boolean manual) throws Exception {
        var pool = window().topics();
        var original = manual ? pool.add("Paths", "How many endpoints?")
                : review(pool, "Tree paths", "Does a longest path end at leaves?", null);
        var revised = manual ? review(pool, "Longest paths", "Tree paths?", original)
                : review(pool, "Leaf endpoints", "How many endpoints?", original);
        var unrelated = review(pool, "Cycles", "How long is a shortest cycle?", null);
        assertEquals(original.id(), revised.id());
        assertFalse(pool.request(10, "", List.of()).contains("Tree paths"));
        window().checkQueued(revised);

        var written = List.of("ＴＲＥＥ－ＰＡＴＨＳ", "tree paths");
        assertTrue(pool.knownOnShelf(revised, written));
        assertFalse(pool.knownOnShelf(unrelated, written));
        pool.rememberShelf(written);
        var reopened = window();
        reopened.checkQueued(unrelated);
        assertThrows(Notebook.DuplicateTopic.class, () -> reopened.checkQueued(revised));
        assertThrows(Notebook.DuplicateTopic.class, () -> reopened.startQueued(revised, "stable", 2));
        assertThrows(Notebook.DuplicateTopic.class, () -> reopened.start(revised.id(), "stable"));
        assertTrue(reopened.store().list().isEmpty());
        assertEquals(List.of(revised, unrelated), reopened.topics().cards());
    }
}
