package com.xenoamess.cyan_potion.laevateinn.topics;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Card;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class TopicDiscardRecoveryTest {
    private static final Path RULES = Path.of("math_research_public");
    @TempDir Path profile;

    private TopicPool reopen() throws IOException {
        return new TopicPool(profile, profile.resolve("no-rules"));
    }

    private static String reply(int count, boolean legacy) {
        var result = new JsonMapper().createObjectNode().put("cutoff", "2026-01-01");
        var candidates = result.putArray("candidates");
        for (int i = 1; i <= count; i++) {
            var row = candidates.addObject().put("title", "树的计数 " + i).put("question", "求第 " + i + " 类树的数量")
                    .put("field", "图论").put("source", "https://example.org/trees/" + i)
                    .put("evidence", "第 " + i + " 节").put("confidence", "中").put("localDecision", true)
                    .put("reason", "核查计数公式").put("condition", "复核边界").put("overlap", "clear");
            var points = row.putArray("points");
            for (int j = 0; j < 8; j++) points.add(4);
            if (i == 1 || i == 4 || i == 6 || i == 9) {
                row.put("overlap", "duplicate").put("freeze", "前作已覆盖");
            } else if (i != 2 && i != 7) {
                if (legacy) row.put("overlap", "uncertain");
                else {
                    row.put("overlap", "search_failed").put("reason", "检索失败，未评分");
                    points.removeAll();
                    for (int j = 0; j < 8; j++) points.addNull();
                }
            }
        }
        return result.toString();
    }

    @Test void recoveryNeverRecreatesFailedSearchesAsDiscardedCards() throws IOException {
        var calls = new AtomicInteger();
        var pool = new TopicPool(profile, RULES);
        var draw = new TopicDraw(pool, UUID.randomUUID(), profile.resolve("shelf"), 10, "图论",
                Map.of(), List::of, () -> true, request -> {
                    assertEquals(1, calls.incrementAndGet());
                    return reply(10, false);
                });
        var result = draw.run(draw.preview(), ignored -> {});
        var batch = result.batch();
        assertEquals(1, calls.get(), result::message);
        assertEquals(draw.requestId().toString(), batch.id(), result::message);
        assertEquals(10, batch.target());
        assertEquals(10, batch.registered(), result::message);
        assertEquals(List.of("树的计数 2", "树的计数 7"), batch.cards().stream().map(Card::title).toList());
        assertEquals(List.of("树的计数 1", "树的计数 4", "树的计数 6", "树的计数 9"),
                batch.discards().stream().map(Card::title).toList());
        assertEquals(8, batch.issues().size());
        assertEquals(0, batch.pendingCount());
        assertEquals(4, batch.rejectedCount());
        assertEquals(6, batch.faces().size());
        for (int n : List.of(3, 5, 8, 10)) assertTrue(batch.issues().contains("T" + n + " 检索失败，未评分"));

        var state = profile.resolve("topics/pool.json");
        var root = new JsonMapper().readTree(Files.readString(state));
        ((ObjectNode) root.path("batches").get(0)).remove("discards");
        Files.writeString(state, root.toString());
        var reopened = reopen();
        assertEquals(batch, reopened.latestReveal().orElseThrow());
        assertEquals(batch.discards(), reopened.discards());
        assertEquals(batch.discards().getFirst(), reopened.rescue(batch.discards().getFirst().id()));
        assertEquals(batch, reopen().latestReveal().orElseThrow());
        assertEquals(1, calls.get());
    }

    @Test void legacyDrawKeepsFourPendingAndFourFrozenCardsAfterRecovery() throws IOException {
        var pool = new TopicPool(profile, RULES);
        var batch = pool.accept(10, "图论", List.of(), reply(10, true));
        assertEquals(10, batch.target());
        assertEquals(10, batch.registered());
        assertEquals(List.of("树的计数 2", "树的计数 7"), batch.cards().stream().map(Card::title).toList());
        assertEquals(batch.cards(), pool.cards());
        assertEquals(8, batch.discards().size());
        assertEquals(8, batch.issues().size());
        assertEquals(4, batch.pendingCount());
        assertEquals(4, batch.rejectedCount());
        assertTrue(batch.issues().contains("T1 冻结"));
        assertTrue(batch.issues().contains("T3 与前作的重合情况待核"));
        var faces = new ArrayList<>(batch.cards());
        faces.addAll(batch.discards());
        assertEquals(faces, batch.faces());
        assertEquals(10, faces.stream().map(Card::id).distinct().count());
        for (int i = 0; i < batch.discards().size(); i++) {
            var card = batch.discards().get(i);
            String expected = batch.issues().get(i).endsWith("待核") ? "待核" : "F";
            assertEquals(expected, card.grade());
            assertEquals(expected, card.badge());
            assertEquals(batch.issues().get(i), card.reason().lines().findFirst().orElseThrow());
            assertEquals(batch.id(), card.batchId());
            assertFalse(card.trashed());
            assertFalse(card.started());
        }

        var other = reopen();
        assertEquals(8, other.discards().size());
        assertEquals(Set.copyOf(batch.discards()), Set.copyOf(other.discards()));
        var frozen = batch.discards().getFirst();
        var uncertain = batch.discards().get(1);
        assertEquals("树的计数 1", frozen.title());
        assertEquals("树的计数 3", uncertain.title());
        assertEquals("https://example.org/trees/1", frozen.source());
        assertEquals("第 3 节", uncertain.evidence());
        var recovered = other.rescue(frozen.id());
        assertEquals("F", recovered.grade());
        assertEquals("F", recovered.badge());
        assertEquals(frozen.question(), recovered.question());
        assertThrows(IllegalArgumentException.class, () -> pool.rescue(frozen.id()));
        assertEquals(3, pool.cards().size());
        assertEquals(7, pool.discards().size());
        assertFalse(pool.discards().contains(frozen));
        other.checkUnopened(recovered, "paper");
        assertTrue(other.markStarted(recovered.id(), "paper").started());

        assertThrows(IllegalArgumentException.class, () -> pool.rescue(uncertain.id()));
        var second = pool.rescue(batch.discards().get(2).id());
        assertTrue(pool.trash(second.id()).trashed());
        var restarted = reopen();
        assertThrows(IllegalArgumentException.class, () -> restarted.rescue(uncertain.id()));
        assertEquals(4, restarted.cards().size());
        assertEquals(1, restarted.cards().stream().filter(Card::trashed).count());
        assertTrue(restarted.cards().stream().anyMatch(c -> c.id().equals(recovered.id()) && c.started()));
        assertEquals(6, restarted.discards().size());
        assertEquals(batch.discards().stream().filter(c -> !Set.of(second.id(), frozen.id()).contains(c.id())).toList(),
                restarted.discards());
        assertEquals(second, restarted.restore(second.id()));
        assertEquals(4, restarted.cards().size());

        var replay = reopen().latestReveal().orElseThrow();
        assertEquals(batch, replay);
        assertEquals(faces, replay.faces());
        assertEquals(batch.discards(), replay.discards());
        assertEquals(2, replay.cards().size());
        assertEquals(batch.selectionSummary(), Files.readString(Path.of(batch.report()).resolveSibling("selection.txt")));
    }

    @Test void oldAllFBatchUsesItsArchivedCandidateAndKeepsTheSameIdAfterRescue() throws IOException {
        var batch = new TopicPool(profile, RULES).accept(1, "图论", List.of(), reply(1, true));
        assertTrue(batch.cards().isEmpty());
        assertEquals(1, batch.discards().size());
        assertEquals(batch.discards(), batch.faces());
        var state = profile.resolve("topics/pool.json");
        var root = new JsonMapper().readTree(Files.readString(state));
        ((ObjectNode) root.path("batches").get(0)).remove("discards");
        String old = root.toString();
        Files.writeString(state, old);

        var reopened = reopen();
        assertTrue(reopened.cards().isEmpty());
        assertEquals(batch, reopened.latestReveal().orElseThrow());
        assertEquals(batch.discards(), reopened.discards());
        assertEquals(old, Files.readString(state));
        var card = batch.discards().getFirst();
        assertEquals(card, reopened.rescue(card.id()));
        assertTrue(reopen().discards().isEmpty());
        assertEquals(List.of(card), reopen().cards());
        assertEquals(batch, reopen().latestReveal().orElseThrow());
    }
}
