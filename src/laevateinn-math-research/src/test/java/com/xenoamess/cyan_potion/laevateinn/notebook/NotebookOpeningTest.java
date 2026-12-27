package com.xenoamess.cyan_potion.laevateinn.notebook;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Card;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class NotebookOpeningTest {
    private static final JsonMapper JSON = new JsonMapper();
    @TempDir Path root;

    private Notebook open(String player) throws IOException {
        return new Notebook(Path.of(""), root.resolve(player), root.resolve("shelf"));
    }

    private Card review(Notebook desk, Card previous, String title, String question) throws IOException {
        var data = JSON.createObjectNode().put("cutoff", "2025-01-01");
        var row = data.putArray("candidates").addObject().put("title", title).put("question", question)
                .put("field", "图论").put("source", "https://example.invalid/trees").put("overlap", "clear")
                .put("confidence", "中").put("decision", "未入选").put("reason", "需复核").put("condition", "核对推广")
                .put("evidence", "第 2 节");
        if (previous != null) row.put("previousId", previous.id()).put("previousBatchId", previous.batchId())
                .put("change", "明确量词");
        var points = row.putArray("points");
        for (int i = 0; i < 8; i++) points.add(4);
        return desk.topics().accept(10, "", List.of(), data.toString()).cards().getFirst();
    }

    @Test void recheckOriginalDrawAndManualAliasesAgainstPapersAddedAfterQueueing() throws IOException {
        var guest = open("guest");
        var first = review(guest, null, "Leaf counts", "How many leaves?");
        var renamed = review(guest, first, "Sharp bounds", "What is the maximum?");
        var manual = guest.topics().add("Paths", "How long is a path?");
        var reviewed = review(guest, manual, "Long paths", "Are endpoints leaves?");
        assertEquals(first.id(), renamed.id());
        assertEquals(manual.question(), reviewed.question());
        guest.checkQueued(renamed);
        guest.checkQueued(reviewed);

        var owner = open("owner");
        owner.start(owner.topics().add("Are endpoints leaves", "ＬＥＡＦ-counts？").id(), "");
        var reopened = open("guest");
        for (var card : List.of(renamed, reviewed)) {
            assertThrows(Notebook.DuplicateTopic.class, () -> reopened.checkQueued(card));
            assertThrows(Notebook.DuplicateTopic.class, () -> reopened.startQueued(card, "", 3));
            assertThrows(Notebook.DuplicateTopic.class, () -> reopened.start(card.id(), ""));
        }
        assertEquals(List.of(renamed, reviewed), reopened.topics().cards());
        assertEquals(1, reopened.store().list().size());
    }

    @Test void swappingOnlyTheFrozenOriginCannotAuthorizeChangesToAnotherPaper() throws IOException {
        var desk = open("player");
        var card = desk.topics().add("Trees", "How many leaves?");
        var paper = desk.start(card.id(), "");
        var run = desk.run(paper.id()).orElseThrow();
        var other = desk.topics().add("Paths", "How many vertices?");
        var path = paper.directory().resolve("research/workflow/state.json");
        var state = (ObjectNode) JSON.readTree(Files.readAllBytes(path));
        ObjectNode swapped = JSON.valueToTree(other);
        for (var link : List.of("", paper.id())) {
            state.set("origin", swapped.put("paperId", link));
            byte[] foreign = JSON.writeValueAsBytes(state);
            Files.write(path, foreign);

            assertThrows(IOException.class, () -> desk.run(paper.id()));
            assertThrows(IOException.class, () -> desk.saveRun(paper.id(), run.pause()));
            assertTrue(desk.localTopics(1).getFirst().incomplete());
            assertFalse(desk.topicShelf().localExclusions().contains(other.question()));
            assertArrayEquals(foreign, Files.readAllBytes(path));
        }
    }

    @Test void aMatchingDirectoryIdCannotAdoptAnUninitializedPaperWithAnotherTitle() throws IOException {
        var desk = open("player");
        var card = desk.topics().add("Trees", "How many leaves?");
        var paper = desk.store().create(Notebook.paperId(card), "Different topic");
        assertThrows(IOException.class, () -> desk.start(card.id(), ""));
        assertEquals(List.of(card), desk.topics().cards());
        assertTrue(desk.run(paper.id()).isEmpty());
    }
}
