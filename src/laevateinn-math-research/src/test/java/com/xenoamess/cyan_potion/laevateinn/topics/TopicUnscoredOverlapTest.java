package com.xenoamess.cyan_potion.laevateinn.topics;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class TopicUnscoredOverlapTest {
    private static final JsonMapper JSON = new JsonMapper();
    @TempDir Path profile;

    private TopicPool pool() throws IOException {
        return new TopicPool(profile, Path.of("math_research_public"));
    }

    private static ObjectNode candidate() {
        var row = JSON.createObjectNode().put("title", "路径计数").put("question", "有多少条奇数长路径？")
                .put("field", "图论").put("source", "https://example.org/paths")
                .put("evidence", "只读了摘要").put("reason", "需核查后作").put("condition", "核对定理 1")
                .put("overlap", "uncertain").put("confidence", "低").put("localDecision", true);
        for (int i = 0; i < 8; i++) row.withArray("points").add(3);
        return row;
    }

    private TopicPool.Batch review(ObjectNode... rows) throws IOException {
        var result = JSON.createObjectNode().put("cutoff", "2026-01-01");
        result.putArray("candidates").addAll(List.of(rows));
        return pool().accept(1, "图论", List.of(), result.toString());
    }

    @ParameterizedTest
    @ValueSource(strings = {"source", "evidence", "condition", "points", "localDecision", "decision"})
    void invalidReviewDoesNotTurnUncertaintyIntoARescuableCard(String field) throws IOException {
        var candidate = candidate().put("freeze", "—");
        if (field.equals("decision")) candidate.put("decision", "未入选");
        else candidate.remove(field);
        var batch = review(candidate);
        assertTrue(batch.cards().isEmpty());
        assertEquals(1, batch.pendingCount(), batch::selectionSummary);
        assertEquals(0, batch.rejectedCount());
        var card = batch.discards().getFirst();
        assertTrue(card.reason().contains("与前作的重合情况待核"));
        assertEquals(batch.issues().getFirst(), card.reason().lines().findFirst().orElseThrow());
        assertFalse(batch.selectionSummary().contains("需核查后作"));
        if (field.equals("evidence")) assertEquals("尚无审核依据", card.evidence());
        if (field.equals("condition")) assertEquals("未注明复评条件", card.condition());
        var reopened = pool();
        assertEquals(batch, reopened.latestReveal().orElseThrow());
        assertThrows(IllegalArgumentException.class, () -> reopened.rescue(card.id()));
    }

    @Test void independentAndPriorVetoesStillOutrankAnUnscoredOverlap() throws IOException {
        var malformed = candidate().putNull("points");
        var explicit = malformed.deepCopy().put("freeze", "最小反例否定命题");
        assertEquals(1, review(explicit).rejectedCount());
        var frozen = candidate().put("freeze", "最小反例否定命题");
        assertEquals(2, review(malformed, frozen).rejectedCount());
        assertEquals(1, review(malformed).rejectedCount());
    }

    @Test void archivedValidationFailureKeepsItsRecordedDisposition() throws IOException {
        var batch = review(candidate().putNull("points"));
        assertEquals(1, batch.pendingCount());
        var state = profile.resolve("topics/pool.json");
        var old = JSON.readTree(Files.readString(state));
        ((ObjectNode) old.at("/batches/0")).remove("discards");
        Files.writeString(state, old.toString());
        var restored = pool().latestReveal().orElseThrow();
        assertEquals(batch.issues(), restored.issues());
        assertEquals("F", restored.discards().getFirst().grade());
        assertEquals(old.toString(), Files.readString(state));
    }

    @Test void duplicateFaceIncludesTheFreezeRecordedByTheScorer() throws IOException {
        var batch = review(candidate().put("overlap", "duplicate"));
        var card = batch.discards().getFirst();
        assertEquals("F", card.grade());
        var freeze = "本轮标记与前作重复，待复核";
        assertTrue(Files.readString(Path.of(batch.report())).contains(freeze));
        assertTrue(card.reason().contains(freeze), card::reason);
        assertEquals(batch, pool().latestReveal().orElseThrow());
    }
}
