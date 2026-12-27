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
        return new TopicDraw(new TopicPool(profile, RULES), owner, profile.resolve("shelf"), 30, "graphs",
                weights, List::of, () -> authorized, search, 3);
    }

    private static String response(int from, int to) {
        var reply = JSON.createObjectNode().put("cutoff", "2025-01-01");
        var rows = reply.putArray("candidates");
        for (int n = from; n <= to; n++) {
            var row = rows.addObject().put("title", "Topic " + n).put("question", "Question " + n)
                    .put("field", n <= 20 ? "Trees" : "Paths").put("source", "https://example.invalid/graphs")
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
    void invalidFollowupKeepsTheReservationUntilFreshConsentForOnlyTheMissingField(String invalid) throws Exception {
        var owner = UUID.randomUUID();
        var weights = new LinkedHashMap<String, Integer>();
        weights.put("Trees", 2);
        weights.put("Paths", 1);
        var requests = new ArrayList<String>();
        var draw = plan(owner, weights, true, request -> {
            requests.add(request);
            return switch (requests.size()) {
                case 1 -> response(1, 28);
                case 2 -> invalid;
                default -> fail("Invalid replies must stop automatic searches");
            };
        });
        var stopped = draw.run(draw.preview(), ignored -> {});
        assertEquals(2, requests.size());
        assertTrue(stopped.message().contains("本轮未确认"));
        assertEquals(Map.of("Trees", 0, "Paths", 2), stopped.batch().remaining());
        var file = profile.resolve("topics/pool.json");
        byte[] saved = Files.readAllBytes(file);

        var reopened = new TopicPool(profile, RULES);
        assertEquals(stopped.batch(), reopened.latestReveal().orElseThrow());
        assertEquals(1, reopened.batches().size());
        TopicDraw.Search resume = request -> {
            requests.add(request);
            return response(29, 30);
        };
        assertTrue(plan(UUID.randomUUID(), weights, true, resume).preview().contains("新批次"));
        assertTrue(plan(owner, weights.reversed(), true, resume).preview().contains("新批次"));
        var denied = plan(owner, weights, false, resume);
        assertEquals(stopped.batch(), denied.run(denied.preview(), ignored -> {}).batch());
        var stale = plan(owner, weights, true, resume);
        assertThrows(IOException.class, () -> stale.run(draw.preview(), ignored -> {}));

        var fresh = plan(owner, weights, true, resume);
        assertTrue(fresh.preview().contains("可能已送达"));
        assertTrue(fresh.preview().contains("最多再检索 1 次"));
        assertTrue(fresh.preview().contains("目标 2 张"));
        assertTrue(fresh.preview().contains("\"targets\":{\"Trees\":0,\"Paths\":2}"));
        assertEquals(2, requests.size());
        assertArrayEquals(saved, Files.readAllBytes(file));

        var complete = fresh.run(fresh.preview(), ignored -> {}).batch();
        assertEquals(3, requests.size());
        assertEquals(fresh.preview(), requests.getLast());
        assertEquals(stopped.batch().id(), complete.id());
        assertEquals(stopped.batch().cards(), complete.cards().subList(0, 28));
        assertEquals(0, complete.deficit());
        assertEquals(2, reopened.batches().getLast().target());
        assertEquals(complete, reopened.latestReveal().orElseThrow());
    }
}
