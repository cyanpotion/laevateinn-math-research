package com.xenoamess.cyan_potion.laevateinn.topics;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class TopicDrawTest {
    private static final JsonMapper JSON = new JsonMapper();
    private static final Path RULES = Path.of("math_research_public");
    private static final String EMPTY = response(List.of());
    @TempDir Path profile;
    final UUID owner = UUID.randomUUID();

    private TopicDraw plan(TopicDraw.Search search) throws IOException {
        return new TopicDraw(new TopicPool(profile, RULES), owner, profile.resolve("shelf"), 10, "graphs",
                Map.of(), List::of, () -> true, search);
    }

    private static ObjectNode row(String title, String field) {
        ObjectNode item = JSON.createObjectNode().put("title", title).put("question", title + " question")
                .put("field", field).put("source", "https://example.org/test").put("overlap", "clear")
                .put("confidence", "中").put("decision", "未入选").put("reason", "需复核")
                .put("condition", "核对推广").put("evidence", "第 2 节");
        item.putArray("points").add(4).add(4).add(4).add(4).add(4).add(4).add(4).add(4);
        return item;
    }

    private static List<ObjectNode> rows(int count, String field) {
        var result = new ArrayList<ObjectNode>();
        for (int i = 1; i <= count; i++) result.add(row(field + " " + i, field));
        return result;
    }

    private static String response(List<ObjectNode> candidates) {
        var reply = JSON.createObjectNode().put("cutoff", "2025-01-01");
        reply.putArray("candidates").addAll(candidates);
        return reply.toString();
    }

    @Test void weightedFollowupsUseOnlyRemainingPlacesAndApprovedInputs() throws Exception {
        var pool = new TopicPool(profile, RULES);
        var weights = new LinkedHashMap<String, Integer>();
        weights.put("Trees", 7);
        weights.put("Paths", 3);
        var requests = new ArrayList<String>();
        var titles = new ArrayList<>(List.of("original paper"));
        var draw = new TopicDraw(pool, owner, profile, 10, "graphs", weights, () -> titles, () -> true, request -> {
            requests.add(request);
            if (requests.size() == 1) {
                titles.add("private new paper");
                pool.add("private new card", "private new question");
                return response(rows(7, "Trees"));
            }
            assertEquals(2, requests.size());
            var first = pool.batches().getFirst().cards().getFirst();
            List<ObjectNode> candidates = new ArrayList<>();
            candidates.add(row("renamed", "Paths").put("previousId", first.id())
                    .put("previousBatchId", first.batchId()).put("change", "新前作"));
            candidates.add(row("Trees 1", "Paths"));
            candidates.add(row("more trees", "Trees"));
            candidates.add(row("private new paper", "Paths"));
            candidates.addAll(rows(4, "Paths"));
            return response(candidates);
        });
        weights.clear();
        var result = draw.run(draw.preview(), ignored -> { });
        assertEquals(2, requests.size(), result.message());
        assertEquals(draw.preview(), requests.getFirst());
        assertTrue(requests.getLast().contains("\"targets\":{\"Trees\":0,\"Paths\":3}"));
        assertTrue(requests.getLast().contains("original paper"));
        assertTrue(requests.getLast().contains("\"taken\":[\"Trees 1\""));
        assertFalse(requests.getLast().contains("private new"));
        assertFalse(requests.getLast().contains(owner.toString()) || requests.getLast().contains(profile.toString()));
        assertEquals(10, result.batch().cards().size());
        assertEquals(10, result.batch().cards().stream().map(TopicPool.Card::id).distinct().count());
        assertEquals(5, result.batch().issues().size());
        assertTrue(result.batch().issues().getFirst().startsWith("T8 "));
        assertEquals(Map.of("Trees", 0, "Paths", 0), result.batch().remaining());
        assertEquals(11, pool.cards().size());
        assertEquals(3, pool.batches().getLast().target());
        assertEquals(List.of("Paths 1", "Paths 2", "Paths 3"),
                pool.batches().getLast().cards().stream().map(TopicPool.Card::title).toList());
    }

    @Test void lostResponseDoesNotReplayAndRequiresFreshConsentForTheSameScope() throws Exception {
        var sent = new AtomicInteger();
        var draw = plan(request -> {
            if (sent.incrementAndGet() == 1) return response(rows(6, "Trees"));
            throw new IOException("sensitive");
        });
        var partial = draw.run(draw.preview(), ignore -> { });
        assertEquals(4, partial.batch().deficit());
        assertEquals(2, sent.get());
        assertFalse(partial.message().contains("sensitive"));
        assertThrows(IOException.class, () -> draw.run(draw.preview(), ignore -> { }));
        var pool = new TopicPool(profile, RULES);
        assertEquals(6, pool.cards().size());
        for (var other : List.of(
                new TopicDraw(pool, UUID.randomUUID(), profile.resolve("shelf"), 10, "graphs",
                        Map.of(), List::of, () -> true, request -> EMPTY),
                new TopicDraw(pool, owner, profile.resolve("elsewhere"), 10, "graphs",
                        Map.of(), List::of, () -> true, request -> EMPTY))) {
            assertTrue(other.preview().contains("新批次"));
        }
        var resumed = plan(request -> {
            sent.incrementAndGet();
            assertTrue(request.contains("目标 4 张"));
            return response(rows(4, "Paths"));
        });
        assertTrue(resumed.preview().contains("上次请求未取得完整审核记录"));
        assertTrue(resumed.preview().contains("最多再检索 8 次"));
        assertEquals(2, sent.get());
        var done = resumed.run(resumed.preview(), ignore -> { });
        assertEquals(0, done.batch().deficit());
        assertEquals(partial.batch().id(), done.batch().id());
        assertEquals(3, sent.get());
        assertTrue(plan(request -> EMPTY).preview().contains("新批次"));
    }

    @Test void tenAttemptsStopAndAStaleConsentCannotRestartOrBypassTheLimit() throws Exception {
        var count = new AtomicInteger();
        var draw = plan(request -> { count.incrementAndGet(); return EMPTY; });
        var stale = plan(request -> fail("stale preview"));
        var result = draw.run(draw.preview(), ignore -> { });
        assertEquals(10, count.get());
        assertTrue(result.message().contains("已达 10 次"));
        assertEquals(10, result.batch().deficit());
        assertThrows(IOException.class, () -> stale.run(stale.preview(), ignore -> { }));
        var next = plan(request -> fail("changed consent"));
        assertTrue(next.preview().contains("确认后再续一组"));
        assertThrows(IOException.class, () -> next.run(next.preview() + "!", ignore -> { }));
        assertEquals(10, new TopicPool(profile, RULES).batches().size());
    }

    @Test void cancellationAndLostGrantKeepEarlierReviewsWithoutDispatchingAnotherRequest() throws Exception {
        var sends = new AtomicInteger();
        var draw = plan(request -> {
            if (sends.incrementAndGet() == 1) return response(rows(2, "Trees"));
            throw new InterruptedException();
        });
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var result = executor.submit(() -> draw.run(draw.preview(), ignore -> { })).get(30, TimeUnit.SECONDS);
            assertTrue(result.message().contains("取消"));
            assertEquals(2, result.batch().cards().size());
        }
        var valid = new AtomicBoolean(true);
        var pool = new TopicPool(profile, RULES);
        var invalidated = new TopicDraw(pool, owner, profile.resolve("shelf"), 10, "graphs", Map.of(),
                List::of, valid::get, request -> {
                    sends.incrementAndGet();
                    valid.set(false);
                    return response(rows(8, "Paths"));
                });
        var result = invalidated.run(invalidated.preview(), ignore -> { });
        assertTrue(result.message().contains("授权"));
        assertEquals(3, sends.get());
        assertEquals(2, pool.cards().size());
        assertEquals(1, pool.batches().size());
    }

    @Test void anotherWindowCannotSendAPendingRequestOrBlockManualAdds() throws Exception {
        var entered = new CountDownLatch(1);
        var finish = new CountDownLatch(1);
        var first = plan(request -> {
            entered.countDown();
            assertTrue(finish.await(20, TimeUnit.SECONDS));
            throw new IOException();
        });
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var task = pool.submit(() -> first.run(first.preview(), ignore -> { }));
            try {
                assertTrue(entered.await(10, TimeUnit.SECONDS));
                var another = plan(request -> fail("duplicate dispatch"));
                assertThrows(IOException.class, () -> another.run(another.preview(), ignore -> { }));
                new TopicPool(profile, RULES).add("Manual", "Not sent");
            } finally {
                finish.countDown();
            }
            task.get(5, TimeUnit.SECONDS);
        }
        assertEquals(1, new TopicPool(profile, RULES).cards().size());
    }

    @Test void allDrawSizesCloseImmediatelyWhenTheRequestedCardsAreAvailable() throws Exception {
        for (int n : new int[] {10, 30, 100}) {
            Path root = Files.createDirectory(profile.resolve("draw-" + n));
            var count = new AtomicInteger();
            var draw = new TopicDraw(new TopicPool(root, RULES), owner, root, n, "graphs", Map.of(),
                    List::of, () -> true, request -> {
                        count.incrementAndGet();
                        return response(rows(n, "Trees"));
                    });
            var result = draw.run(draw.preview(), ignore -> { });
            assertEquals(n, result.batch().cards().size(), result.message());
            assertEquals(1, count.get());
        }
    }

    @Test void aChangedRuleSnapshotDoesNotMixTheOldSearchWithTheNewReview() throws Exception {
        var root = Files.createDirectory(profile.resolve("math_research_public"));
        Files.writeString(root.resolve("rules.json"), """
                {"format":1,"name":"math_research_public","common":["common.md"],"steps":{"0":["step.md"]}}
                """);
        Files.writeString(root.resolve("common.md"), "SYNTHETIC");
        var step = Files.writeString(root.resolve("step.md"), "FIRST");
        var pool = new TopicPool(profile, root);
        var called = new AtomicInteger();
        var draw = new TopicDraw(pool, owner, profile, 10, "graphs", Map.of(), List::of, () -> true, request -> {
            called.incrementAndGet();
            Files.writeString(step, "SECOND");
            return EMPTY;
        });
        var result = draw.run(draw.preview(), ignore -> { });
        assertEquals(1, called.get());
        assertTrue(pool.batches().isEmpty());
        assertTrue(result.message().contains("已停止"));
    }

    @Test void aCorruptPendingCheckpointCannotBeMistakenForAFreshBatch() throws Exception {
        var draw = plan(request -> { throw new IOException(); });
        draw.run(draw.preview(), ignore -> { });
        var file = profile.resolve("topics/pool.json");
        var state = JSON.readTree(Files.readString(file));
        var draws = (ObjectNode) state.path("draws");
        draws.putNull(draws.properties().iterator().next().getKey());
        Files.writeString(file, state.toString());
        assertThrows(IOException.class, () -> plan(request -> fail("new request")));
        assertEquals(state, JSON.readTree(Files.readString(file)));
    }
}
