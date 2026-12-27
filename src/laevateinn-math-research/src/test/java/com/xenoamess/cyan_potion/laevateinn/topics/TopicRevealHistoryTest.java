package com.xenoamess.cyan_potion.laevateinn.topics;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

/** Synthetic searches exercise the real local review, then replay uses only the immutable pool archive. */
class TopicRevealHistoryTest {
    private static final JsonMapper JSON = new JsonMapper();
    private static final Path RULES = Path.of("math_research_public");
    private final UUID owner = UUID.randomUUID();
    @TempDir Path profile;

    private Path stateFile() { return profile.resolve("topics/pool.json"); }
    private Path lock() { return profile.resolve("topics/pool.lock"); }
    private TopicPool reopened() throws IOException { return new TopicPool(profile, profile.resolve("no-rules")); }

    private static ObjectNode row(String name, String field) {
        var item = JSON.createObjectNode().put("title", name).put("question", "Question " + name)
                .put("field", field).put("source", "https://example.org/item").put("overlap", "clear")
                .put("confidence", "中").put("decision", "未入选").put("reason", "待复核")
                .put("condition", "补充先例").put("evidence", "第二节");
        for (int i = 0; i < 8; i++) item.withArray("points").add(4);
        return item;
    }

    private static String reply(ObjectNode... rows) {
        var result = JSON.createObjectNode().put("cutoff", "2025-01-01");
        result.putArray("candidates").addAll(List.of(rows));
        return result.toString();
    }

    private TopicPool.Batch draw(TopicPool pool, int target, Map<String, Integer> weights, ObjectNode... rows)
            throws IOException {
        var searches = new AtomicInteger();
        var draw = new TopicDraw(pool, owner, profile.resolve("shelf"), target, "graphs", weights,
                List::of, () -> true, request -> {
                    assertEquals(1, searches.incrementAndGet());
                    return reply(rows);
                });
        var result = draw.run(draw.preview(), ignore -> {});
        assertEquals(1, searches.get(), result::message);
        assertEquals(draw.requestId().toString(), result.batch().id());
        assertEquals(result.batch(), pool.batches().getLast(), result::message);
        return result.batch();
    }

    @Test void newManualAndEmptyProfilesNeverInventCardsOrCreateLocksDuringReplay() throws Exception {
        var pool = new TopicPool(profile, RULES);
        assertTrue(pool.latestReveal().isEmpty());
        assertFalse(Files.exists(lock()));
        assertFalse(Files.exists(stateFile()));
        pool.add("Handwritten", "Question", "");
        assertTrue(pool.latestReveal().isEmpty());
        assertTrue(draw(pool, 1, Map.of()).faces().isEmpty());
        assertEquals(1, pool.batches().size());
        Files.delete(lock());
        byte[] before = Files.readAllBytes(stateFile());
        assertTrue(reopened().latestReveal().isEmpty());
        assertFalse(Files.exists(lock()));
        assertArrayEquals(before, Files.readAllBytes(stateFile()));
    }

    @Test void legacyReplayUsesOnlyItsOwnReviewedPartsInTurnOrderAndSkipsLostReplies() throws Exception {
        var pool = new TopicPool(profile, RULES);
        var weights = new LinkedHashMap<String, Integer>();
        weights.put("Trees", 7);
        weights.put("Paths", 3);
        var first = draw(pool, 10, weights, row("Tree", "Trees"), JSON.createObjectNode());
        assertEquals(first, pool.latestReveal().orElseThrow());
        var separate = pool.accept(10, "graphs", List.of(), weights, reply(row("Separate", "Trees")));
        assertEquals(separate, pool.latestReveal().orElseThrow());
        var last = pool.accept(10, "graphs", List.of(), weights, reply(JSON.createObjectNode(), row("Path", "Paths")));
        pool.accept(10, "graphs", List.of(), weights, reply(JSON.createObjectNode()));
        pool.trash(first.cards().getFirst().id());
        pool.markStarted(last.cards().getFirst().id(), "local-paper");

        var state = legacyHistory();
        appendLegacyReview(state, 2, Map.of("Trees", 6, "Paths", 3));
        appendLegacyReview(state, 3, Map.of("Trees", 6, "Paths", 2));
        turns(state).addObject().put("rules", turns(state).get(0).path("rules").textValue()).put("batch", "");
        Files.writeString(stateFile(), state.toString());
        byte[] before = Files.readAllBytes(stateFile());
        var modified = Files.getLastModifiedTime(stateFile());
        var replay = reopened().latestReveal().orElseThrow();
        assertEquals(checkpoint(state).path("id").textValue(), replay.id());
        assertEquals(List.of(first.cards().getFirst(), last.cards().getFirst()), replay.cards());
        assertEquals(5, replay.registered());
        assertEquals(List.of("T2", "T3", "T5"), replay.issues().stream().map(s -> s.split(" ")[0]).toList());
        assertEquals(Map.of("Trees", 6, "Paths", 2), replay.remaining());
        assertEquals(List.of("Trees", "Paths"), List.copyOf(replay.targets().keySet()));
        assertThrows(UnsupportedOperationException.class, () -> replay.cards().clear());
        assertThrows(UnsupportedOperationException.class, () -> replay.targets().clear());
        assertArrayEquals(before, Files.readAllBytes(stateFile()));
        assertEquals(modified, Files.getLastModifiedTime(stateFile()));
    }

    @Test void aLaterFreezeReplaysOnlyItsDiscardAndKeepsTheOriginalFaceInHistory() throws Exception {
        var pool = new TopicPool(profile, RULES);
        var manual = pool.add("Original wording", "Original problem", "");
        var actual = pool.accept(1, "graphs", List.of(), reply(row("New wording", "Trees")
                .put("previousId", manual.id()).put("previousBatchId", "").put("change", "限定范围")));
        assertEquals(1, actual.cards().size());
        assertEquals(actual, reopened().latestReveal().orElseThrow());
        var frozen = pool.accept(1, "new scope", List.of(), reply(row("Original wording", "Trees")
                .put("freeze", "已有证明")));
        assertTrue(frozen.cards().isEmpty());
        assertEquals("冻结", pool.cards().getFirst().grade());
        var replay = reopened().latestReveal().orElseThrow();
        assertEquals(frozen, replay);
        assertEquals(List.of("F"), replay.faces().stream().map(TopicPool.Card::badge).toList());
        assertNotEquals(manual.id(), replay.discards().getFirst().id());
        var result = reopened().batches().getFirst();
        assertEquals(actual, result);
        var reviewed = result.cards().getFirst();
        assertEquals("X", reviewed.badge());
        assertEquals("Original wording", reviewed.title());
        assertNotEquals("冻结", reviewed.grade());
    }

    @Test void anEmptyReviewNeverReplaysThePreviousRequestEvenWithoutCheckpoints() throws Exception {
        var pool = new TopicPool(profile, RULES);
        var items = new ObjectNode[11];
        for (int i = 0; i < items.length; i++) items[i] = row("First group " + i, "Trees");
        var first = draw(pool, 10, Map.of(), items);
        assertEquals(11, first.cards().size());
        assertEquals(first, reopened().latestReveal().orElseThrow());
        var empty = draw(pool, 10, Map.of());
        assertNotEquals(first.id(), empty.id());
        assertTrue(empty.faces().isEmpty());
        assertTrue(empty.issues().isEmpty());
        assertEquals(List.of(first, empty), pool.batches());
        assertTrue(reopened().latestReveal().isEmpty());
        var state = (ObjectNode) JSON.readTree(Files.readString(stateFile()));
        state.remove("draws");
        Files.writeString(stateFile(), state.toString());
        Files.delete(lock());
        assertTrue(reopened().latestReveal().isEmpty());
        assertFalse(Files.exists(lock()));
    }

    // The original archive had a separate group UUID, no limit, and per-turn deficit targets.
    private ObjectNode legacyHistory() throws IOException {
        var state = (ObjectNode) JSON.readTree(Files.readString(stateFile()));
        checkpoint(state).put("id", UUID.randomUUID().toString()).remove("limit");
        return state;
    }

    private static void appendLegacyReview(ObjectNode state, int index, Map<String, Integer> remaining) {
        var batch = part(state, index);
        batch.put("target", remaining.values().stream().mapToInt(Integer::intValue).sum());
        var targets = (ObjectNode) batch.path("targets");
        remaining.forEach(targets::put);
        turns(state).addObject().put("rules", turns(state).get(0).path("rules").textValue())
                .put("batch", batch.path("id").textValue());
    }

    private static ObjectNode checkpoint(ObjectNode state) {
        return (ObjectNode) state.path("draws").properties().iterator().next().getValue();
    }

    private static ArrayNode turns(ObjectNode state) { return (ArrayNode) checkpoint(state).path("turns"); }
    private static ObjectNode part(ObjectNode state, int n) { return (ObjectNode) state.path("batches").path(n); }
    private static ObjectNode card(ObjectNode state, int n) { return (ObjectNode) part(state, n).path("cards").path(0); }

    private void reject(ObjectNode state, List<Consumer<ObjectNode>> corruptions) throws Exception {
        for (var edit : corruptions) {
            var copy = state.deepCopy();
            edit.accept(copy);
            assertNotEquals(state, copy);
            Files.writeString(stateFile(), copy.toString());
            byte[] before = Files.readAllBytes(stateFile());
            var error = assertThrows(IOException.class, () -> reopened().latestReveal());
            assertFalse(error.getMessage().contains("PrivateMarker"));
            assertFalse(error.getMessage().contains(profile.toString()));
            assertNull(error.getCause());
            assertArrayEquals(before, Files.readAllBytes(stateFile()));
        }
    }

    @Test void ambiguousOrCorruptDrawCannotBeReconstructedByCrossingCheckpoints() throws Exception {
        var pool = new TopicPool(profile, RULES);
        var weights = Map.of("Trees", 1);
        draw(pool, 10, weights, row("PrivateMarker1", "Trees"));
        pool.accept(10, "graphs", List.of(), weights, reply(row("PrivateMarker2", "Trees")));
        var state = legacyHistory();
        appendLegacyReview(state, 1, Map.of("Trees", 9));
        Files.writeString(stateFile(), state.toString());
        assertEquals(2, reopened().latestReveal().orElseThrow().cards().size());
        reject(state, List.of(
                s -> part(s, 1).put("focus", "other draw"),
                s -> part(s, 1).put("target", 10),
                s -> card(s, 1).put("id", card(s, 0).path("id").asText()),
                s -> card(s, 1).put("batchId", part(s, 0).path("id").asText()),
                s -> ((ObjectNode) part(s, 1).path("weights")).put("Trees", 5),
                s -> ((ObjectNode) turns(s).get(0)).put("batch", UUID.randomUUID().toString()),
                s -> turns(s).add(turns(s).get(1)),
                s -> turns(s).add(turns(s).remove(0)),
                s -> ((ArrayNode) s.get("batches")).add(part(s, 1)),
                s -> ((ObjectNode) s.get("draws")).set("0".repeat(64),
                        checkpoint(s).deepCopy().put("id", UUID.randomUUID().toString()))));
    }

    @Test void standaloneRevealValidatesDisplayValuesAndNeverCoercesCorruptFields() throws Exception {
        var pool = new TopicPool(profile, RULES);
        pool.accept(10, "graphs", List.of(), reply(row("PrivateMarker", "Trees")));
        var state = (ObjectNode) JSON.readTree(Files.readString(stateFile()));
        reject(state, List.of(
                s -> card(s, 0).put("grade", "X"),
                s -> card(s, 0).put("grade", "冻结").put("manual", true),
                s -> card(s, 0).put("title", " "),
                s -> card(s, 0).put("question", false),
                s -> card(s, 0).put("field", 17),
                s -> card(s, 0).put("trashed", true),
                s -> card(s, 0).put("paperId", "later"),
                s -> card(s, 0).put("batchId", UUID.randomUUID().toString()),
                s -> part(s, 0).put("registered", -1),
                s -> part(s, 0).put("registered", 1.5),
                s -> part(s, 0).put("target", 101),
                s -> part(s, 0).put("target", "10"),
                s -> part(s, 0).put("cutoff", "unknown")));
    }
}
