package com.xenoamess.cyan_potion.laevateinn.notebook;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Card;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ReviewedTopicStartTest {
    @TempDir Path root;

    private Notebook window() throws IOException {
        return new Notebook(Path.of(""), root.resolve("player"), root.resolve("shelf"));
    }

    private Card review(Card previous, String title, String question) throws IOException {
        var data = new JsonMapper().createObjectNode().put("cutoff", "2025-01-01");
        var row = data.putArray("candidates").addObject().put("title", title).put("question", question)
                .put("field", "图论").put("source", "https://example.invalid/trees").put("overlap", "clear")
                .put("confidence", "中").put("decision", "未入选").put("reason", "需复核")
                .put("condition", "核对推广").put("evidence", "第 2 节");
        if (previous != null) row.put("previousId", previous.id()).put("previousBatchId", previous.batchId())
                .put("change", "明确量词");
        var points = row.putArray("points");
        for (int i = 0; i < 8; i++) points.add(4);
        return window().topics().accept(10, "", List.of(), data.toString()).cards().getFirst();
    }

    @Test void aBackgroundReappraisalRequiresReviewBeforeAnyRepositoryIsCreated() throws Exception {
        var desk = window();
        var seen = review(null, "Leaf counts", "How many leaves?");
        var revised = review(seen, "Sharp bounds", "What is the maximum?");
        assertEquals(seen.id(), revised.id());
        assertNotEquals(seen.question(), revised.question());
        var failure = assertThrows(Notebook.TopicChanged.class, () -> desk.startReviewed(seen, "stable", 4));
        assertFalse(failure.getMessage().contains(revised.title()));
        assertTrue(Files.notExists(desk.collection()));
        assertEquals(List.of(revised), desk.topics().cards());

        var paper = desk.startReviewed(revised, "stable", 4);
        assertEquals(revised, desk.origin(paper.id()).orElseThrow());
        assertEquals(4, desk.run(paper.id()).orElseThrow().limit());
        assertThrows(Notebook.TopicChanged.class, () -> desk.startReviewed(seen, "", 8));
        assertEquals(paper, desk.start(revised.id(), ""));
    }

    @Test void changedAssessmentAndTrashAreDetectedEvenWithTheSameManualWording() throws Exception {
        var desk = window();
        var seen = desk.topics().add("Paths", "How long is a path?");
        var revised = review(seen, "Long paths", "Are endpoints leaves?");
        assertEquals(seen.question(), revised.question());
        assertNotEquals(seen.batchId(), revised.batchId());
        assertThrows(Notebook.TopicChanged.class, () -> desk.startReviewed(seen, "", 3));
        window().topics().trash(revised.id());
        assertThrows(Notebook.TopicChanged.class, () -> desk.startReviewed(revised, "", 3));
        assertTrue(Files.notExists(desk.collection()));
    }

    @Test void anUnrelatedAdditionAndAnOpeningInAnotherWindowStillAllowTheSamePaper() throws Exception {
        var desk = window();
        var other = window();
        var seen = desk.topics().add("Trees", "How many vertices?");
        other.topics().add("Paths", "How many edges?");
        assertThrows(IllegalArgumentException.class, () -> desk.startReviewed(seen, "", 0));
        var pool = root.resolve("player/topics/pool.json");
        var before = Files.readAllBytes(pool);
        var paper = other.startReviewed(seen, "", 5);
        var linked = other.topics().cards().getFirst();
        assertEquals(paper, desk.startReviewed(seen, "", 7));
        assertEquals(paper, desk.startReviewed(linked, "", 9));
        assertThrows(IOException.class, () -> desk.startQueued(seen, "", 2));
        assertEquals(5, desk.run(paper.id()).orElseThrow().limit());
        assertEquals(1, desk.store().list().size());

        // Restoring an older profile must never turn a return-to-paper action into a new opening.
        Files.write(pool, before);
        var empty = new Notebook(Path.of(""), root.resolve("player"), root.resolve("empty"));
        assertThrows(Notebook.TopicChanged.class, () -> empty.startReviewed(linked, "", 3));
        assertTrue(Files.notExists(empty.collection()));
    }
}
