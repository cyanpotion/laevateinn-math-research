package com.xenoamess.cyan_potion.laevateinn.topics;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Batch;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Card;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

/** Synthetic immutable archives only. Replay must work without the original requests or reviewer. */
class TopicDiscardRevealHistoryTest {
    private static final JsonMapper JSON = new JsonMapper();
    private static final String RULES = "a".repeat(64);
    @TempDir Path profile;

    private static String id() { return UUID.randomUUID().toString(); }

    private static Card card(String batch, String grade, String reason) {
        return new Card(id(), "PrivateMarker", "Which graphs?", grade.equals("F") ? "Other" : "Trees",
                "source", grade, false, false, "", "evidence", reason, "condition", batch);
    }

    private static Batch batch(String id, int target, List<Card> kept, List<String> issues, List<Card> discarded) {
        return new Batch(id, target, "graphs", "2026-01-01", kept.size() + issues.size(), kept,
                issues, "", Map.of("Trees", 1), Map.of("Trees", target), discarded);
    }

    private static ObjectNode archive(Batch... batches) {
        var state = JSON.createObjectNode();
        state.putArray("cards");
        state.putArray("frozen");
        state.set("batches", JSON.valueToTree(batches));
        return state;
    }

    private TopicPool restore(ObjectNode state) throws IOException {
        var pool = new TopicPool(profile, profile.resolve("no-rules"));
        Files.writeString(profile.resolve("topics/pool.json"), state.toString());
        return pool;
    }

    @Test void allDiscardedReplaysThisRequestEvenWhenThePoolIsEmpty() throws Exception {
        String before = id(), current = id();
        var earlier = batch(before, 1, List.of(card(before, "A", "kept")), List.of(), List.of());
        var first = card(current, "F", "T1 主领域不在目标内\n本轮说明");
        var second = card(current, "F", "T2 与前作重复");
        var latest = batch(current, 1, List.of(), List.of("T1 主领域不在目标内", "T2 与前作重复"),
                List.of(first, second));
        var state = archive(earlier, latest);
        var turn = new TopicDraw.Turn(RULES, current);
        state.putObject("draws").set(RULES, JSON.valueToTree(new TopicDraw.Checkpoint(current, List.of(turn), 1)));
        var pool = restore(state);
        var replay = pool.latestReveal().orElseThrow();
        assertEquals(latest, replay);
        assertEquals(List.of(first, second), replay.faces());
        assertTrue(replay.cards().isEmpty());
        assertEquals(1, replay.deficit());
        assertEquals(Map.of("Trees", 1), replay.remaining());
        assertThrows(UnsupportedOperationException.class, () -> replay.faces().clear());
        assertTrue(pool.cards().isEmpty());
        assertEquals(state.toString(), Files.readString(profile.resolve("topics/pool.json")));
    }

    @Test void legacyIssuesWithoutFacesAreNeverInventedOrFilledFromAnotherBatch() throws Exception {
        String id = id();
        var kept = card(id, "B", "kept");
        var last = card(id, "F", "T3 与前作重复");
        var mixed = batch(id, 10, List.of(kept), List.of("T1 缺少 title", "T3 与前作重复"), List.of(last));
        var state = archive(mixed);
        assertEquals(List.of(kept, last), restore(state).latestReveal().orElseThrow().faces());
        var stored = (ObjectNode) state.at("/batches/0");
        stored.putNull("discards");
        assertThrows(IOException.class, restore(state)::latestReveal);
        stored.remove("discards");
        assertEquals(List.of(kept), restore(state).latestReveal().orElseThrow().faces());

        String empty = id();
        var older = new Batch(empty, 1, "graphs", "2026-01-01", 1, List.of(),
                List.of("T1 缺少 title"), "", Map.of(), Map.of());
        state = archive(mixed, older);
        ((ObjectNode) state.path("batches").get(1)).remove("discards");
        assertTrue(restore(state).latestReveal().isEmpty());
    }

    @Test void groupedReviewsKeepEachFaceAndOnlyAcceptedCardsReduceLaterTargets() throws Exception {
        String first = id(), last = id();
        var kept = card(first, "B", "kept");
        var one = card(first, "F", "T2 冻结");
        var two = card(last, "F", "T1 主领域不在目标内");
        var a = batch(first, 10, List.of(kept), List.of(one.reason()), List.of(one));
        var b = batch(last, 9, List.of(), List.of(two.reason()), List.of(two));
        var group = new TopicDraw.Checkpoint(id(), List.of(new TopicDraw.Turn(RULES, first),
                new TopicDraw.Turn(RULES, ""), new TopicDraw.Turn(RULES, last)), 10);
        var merged = TopicDraw.latestReveal(List.of(a, b), List.of(group)).orElseThrow();
        assertEquals(group.id(), merged.id());
        assertEquals(List.of(kept, one, two), merged.faces());
        assertEquals(List.of("T2 冻结", "T3 主领域不在目标内"), merged.issues());
        assertEquals(3, merged.registered());
        assertEquals(9, merged.deficit());
        assertEquals(Map.of("Trees", 9), merged.remaining());

        var onlyF = batch(first, 10, List.of(), List.of("T1 缺少 title", one.reason()), List.of(one));
        var finalF = batch(last, 10, List.of(), List.of(two.reason()), List.of(two));
        var all = TopicDraw.latestReveal(List.of(onlyF, finalF), List.of(group)).orElseThrow();
        assertEquals(List.of(one, two), all.faces());
        assertEquals(10, all.deficit());
        ObjectNode duplicate = JSON.valueToTree(two);
        duplicate.put("id", kept.id());
        var invalid = batch(last, 9, List.of(), List.of(two.reason()), List.of(JSON.treeToValue(duplicate, Card.class)));
        assertThrows(IOException.class, () -> TopicDraw.latestReveal(List.of(a, invalid), List.of(group)));
    }

    @Test void malformedDiscardCannotMasqueradeAsAnotherIssueOrAsAPoolCard() throws Exception {
        String id = id();
        var kept = card(id, "A", "kept");
        var one = card(id, "F", "T1 冻结");
        var two = card(id, "F", "T2 与前作重复");
        var issues = List.of(one.reason(), two.reason());
        var reversed = archive(batch(id, 10, List.of(kept), issues, List.of(two, one)));
        assertThrows(IOException.class, restore(reversed)::latestReveal);
        var original = archive(batch(id, 10, List.of(kept), issues, List.of(one, two)));
        List<Consumer<ObjectNode>> corruptions = List.of(
                face -> face.put("id", kept.id()), face -> face.put("id", two.id()),
                face -> face.put("batchId", id()), face -> face.put("grade", "D"),
                face -> face.put("manual", true), face -> face.put("trashed", true),
                face -> face.put("paperId", "linked"), face -> face.put("question", " "),
                face -> face.put("reason", "T1 冻结已解除"), face -> face.put("reason", two.reason()),
                face -> face.put("reason", "T3 冻结"));
        for (var corruption : corruptions) {
            var state = original.deepCopy();
            corruption.accept((ObjectNode) state.at("/batches/0/discards/0"));
            var pool = restore(state);
            var error = assertThrows(IOException.class, pool::latestReveal);
            assertFalse(error.getMessage().contains("PrivateMarker"));
            assertNull(error.getCause());
            assertEquals(state.toString(), Files.readString(profile.resolve("topics/pool.json")));
        }
    }
}
