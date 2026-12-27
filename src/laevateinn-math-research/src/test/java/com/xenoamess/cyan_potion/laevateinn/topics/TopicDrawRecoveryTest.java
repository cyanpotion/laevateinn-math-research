package com.xenoamess.cyan_potion.laevateinn.topics;

import com.fasterxml.jackson.databind.json.JsonMapper;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class TopicDrawRecoveryTest {
    private static final JsonMapper JSON = new JsonMapper();
    private static final Path RULES = Path.of("math_research_public");
    @TempDir Path profile;

    private TopicDraw plan(UUID owner, Map<String, Integer> weights, boolean authorized, TopicDraw.Search search)
            throws IOException {
        return new TopicDraw(new TopicPool(profile, RULES), owner, profile.resolve("shelf"), 10, "graphs",
                weights, List::of, () -> authorized, search, 3);
    }

    private static String response(int from, int to) {
        var reply = JSON.createObjectNode().put("cutoff", "2025-01-01");
        var rows = reply.putArray("candidates");
        for (int n = from; n <= to; n++) {
            var row = rows.addObject().put("title", "Topic " + n).put("question", "Question " + n)
                    .put("field", n <= 7 ? "Trees" : "Paths").put("source", "https://example.invalid/graphs")
                    .put("overlap", "clear").put("confidence", "中").put("decision", "未入选")
                    .put("reason", "需复核").put("condition", "核对推广").put("evidence", "第 2 节");
            for (int i = 0; i < 8; i++) row.withArray("points").add(4);
        }
        return reply.toString();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"cutoff\":\"2025-02-30\",\"candidates\":[]}",
            "{\"cutoff\":\"2025-01-01\",\"candidates\":["
    })
    void invalidReplyPreservesEarlierCardsAndNextConsentStartsAFreshWeightedSearch(String invalid) throws Exception {
        var owner = UUID.randomUUID();
        var weights = new LinkedHashMap<String, Integer>();
        weights.put("Trees", 7);
        weights.put("Paths", 3);
        var requests = new ArrayList<String>();
        var draw = plan(owner, weights, true, request -> {
            requests.add(request);
            return response(1, 8);
        });
        var first = draw.run(draw.preview(), ignored -> {}).batch();
        assertEquals(List.of(draw.preview()), requests);
        assertEquals(8, first.cards().size());
        assertEquals(Map.of("Trees", 0, "Paths", 2), first.remaining());
        var broken = plan(owner, weights, true, request -> {
            requests.add(request);
            return invalid;
        });
        var stopped = broken.run(broken.preview(), ignored -> {});
        assertEquals(new TopicDraw.Stop(TopicDraw.Stage.REVIEW, TopicDraw.DrawProblem.INVALID_REVIEW), stopped.stop());
        assertEquals(List.of(draw.preview(), broken.preview()), requests);
        assertTrue(stopped.message().contains("本轮未确认"), stopped::message);
        assertNotEquals(first.id(), stopped.batch().id());
        assertTrue(stopped.batch().cards().isEmpty());
        var file = profile.resolve("topics/pool.json");
        byte[] saved = Files.readAllBytes(file);

        var reopened = new TopicPool(profile, RULES);
        assertEquals(first, reopened.latestReveal().orElseThrow());
        assertEquals(first.cards(), reopened.cards());
        assertEquals(1, reopened.batches().size());
        TopicDraw.Search search = request -> {
            requests.add(request);
            return response(9, 10);
        };
        assertFalse(plan(UUID.randomUUID(), weights, true, search).preview().contains("可能已送达"));
        assertFalse(plan(owner, weights.reversed(), true, search).preview().contains("可能已送达"));
        var denied = plan(owner, weights, false, search);
        assertTrue(denied.run(denied.preview(), ignored -> {}).message().contains("授权"));
        var stale = plan(owner, weights, true, search);
        assertThrows(IOException.class, () -> stale.run(broken.preview(), ignored -> {}));

        var fresh = plan(owner, weights, true, search);
        assertEquals(broken.requestId(), fresh.unfinishedRequest().orElseThrow());
        assertFalse(fresh.preview().contains(broken.requestId().toString()));
        assertTrue(fresh.preview().contains("可能已送达"));
        assertTrue(fresh.preview().contains("仅发起 1 次检索"));
        assertTrue(fresh.preview().contains("目标 10 张"));
        assertTrue(fresh.preview().contains("\"targets\":{\"Trees\":7,\"Paths\":3}"));
        assertFalse(fresh.preview().contains("\"taken\":"));
        assertEquals(1, fresh.allowance());
        assertEquals(2, requests.size());
        assertArrayEquals(saved, Files.readAllBytes(file));

        var complete = fresh.run(fresh.preview(), ignored -> {}).batch();
        assertEquals(3, requests.size());
        assertEquals(fresh.preview(), requests.getLast());
        assertTrue(fresh.preview().contains("请求编号 " + complete.id()));
        assertNotEquals(stopped.batch().id(), complete.id());
        assertNotEquals(first.id(), complete.id());
        assertEquals(10, complete.target());
        assertEquals(2, complete.cards().size());
        assertEquals(8, complete.deficit());
        assertEquals(Map.of("Trees", 7, "Paths", 1), complete.remaining());
        assertEquals(10, reopened.cards().size());
        assertTrue(reopened.cards().containsAll(first.cards()));
        assertEquals(List.of(10, 10), reopened.batches().stream().map(TopicPool.Batch::target).toList());
        assertEquals(complete, reopened.latestReveal().orElseThrow());
        assertTrue(plan(owner, weights, true, search).unfinishedRequest().isEmpty());
    }
}
