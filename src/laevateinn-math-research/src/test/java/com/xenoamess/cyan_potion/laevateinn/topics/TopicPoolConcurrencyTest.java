package com.xenoamess.cyan_potion.laevateinn.topics;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(60)
class TopicPoolConcurrencyTest {
    private static final JsonMapper JSON = new JsonMapper();
    private static final Path RULES = Path.of("math_research_public");
    @TempDir Path root;

    @Test
    void concurrentHundredsAndManualEditsKeepBothProfilesAndCompleteBatchHistory() throws Exception {
        Path home = root.resolve("one");
        var first = new TopicPool(home, RULES);
        var second = new TopicPool(Files.createDirectories(home.resolve("alias")).resolve(".."), RULES);
        var other = new TopicPool(root.resolve("two"), RULES);
        String left = hundred("left");
        String right = hundred("right");
        var start = new CountDownLatch(1);
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<?>> jobs = new ArrayList<>();
            for (var pool : List.of(first, second, other)) {
                jobs.add(workers.submit(() -> {
                    start.await();
                    String body = pool == second ? right : left;
                    return pool.accept(100, "", List.of(), body);
                }));
            }
            for (int i = 0; i < 16; i++) {
                String suffix = Integer.toString(i);
                jobs.add(workers.submit(() -> {
                    start.await();
                    var instance = new TopicPool(home, RULES);
                    var card = instance.add("手录 " + suffix, "问题 " + suffix);
                    assertTrue(second.trash(card.id()).trashed());
                    assertFalse(first.restore(card.id()).trashed());
                    return instance.markStarted(card.id(), "paper-" + suffix);
                }));
            }
            for (int i = 0; i < 3; i++) {
                jobs.add(workers.submit(() -> {
                    start.await();
                    for (int read = 0; read < 30; read++) {
                        var cards = second.cards();
                        assertEquals(cards.size(), cards.stream().map(TopicPool.Card::id).distinct().count());
                    }
                    return null;
                }));
            }
            start.countDown();
            for (var job : jobs) job.get();
        }
        var reloaded = new TopicPool(home, RULES);
        var cards = reloaded.cards();
        assertEquals(191, cards.size()); // Two hundreds with 25 shared titles and 16 manual cards.
        assertEquals(191, cards.stream().map(TopicPool.Card::title).distinct().count());
        assertEquals(16, cards.stream().filter(c -> c.manual() && c.started() && !c.trashed()).count());
        assertEquals(List.of(75, 100), reloaded.batches().stream().map(b -> b.cards().size()).sorted().toList());
        var batchIds = new HashSet<String>();
        for (var batch : reloaded.batches()) {
            assertTrue(batchIds.add(batch.id()));
            assertTrue(Path.of(batch.report()).startsWith(home.toRealPath()));
            assertTrue(Files.exists(Path.of(batch.report())));
        }
        assertEquals(100, other.cards().size());
        assertTrue(other.cards().stream().noneMatch(TopicPool.Card::manual));
        assertEquals(1, other.batches().size());
        assertFalse(batchIds.contains(other.batches().getFirst().id()));
    }

    @Test
    void sameRevisionCanOnlyBeReappraisedOnceAndStaleResultsCannotOverwriteIt() throws Exception {
        var first = new TopicPool(root, RULES);
        var second = new TopicPool(root, RULES);
        var original = first.add("旧题", "手录原文");
        var proposal = response();
        var row = append(proposal, "旧题").put("previousId", original.id()).put("previousBatchId", "")
                .put("change", "补充前作");
        String oldResponse = proposal.toString();
        var start = new CountDownLatch(1);
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var a = workers.submit(() -> {
                start.await();
                return first.accept(10, "", List.of(), oldResponse);
            });
            var b = workers.submit(() -> {
                start.await();
                return second.accept(10, "", List.of(), oldResponse);
            });
            start.countDown();
            assertEquals(1, a.get().cards().size() + b.get().cards().size());
        }
        var current = first.cards().getFirst();
        assertEquals(original.question(), current.question());
        row.put("evidence", "新版检索").put("previousBatchId", current.batchId());
        var latest = second.accept(10, "", List.of(), proposal.toString()).cards().getFirst();
        assertEquals(10, first.accept(10, "", List.of(), oldResponse).deficit());
        assertEquals(List.of(latest), second.cards());
        assertEquals("新版检索", latest.evidence());
        assertEquals(4, first.batches().size());
    }

    @Test
    void competingStartsOrDiscardHaveASingleWinner() throws Exception {
        var first = new TopicPool(root, RULES);
        String id = first.add("碰撞", "证明目标").id();
        var start = new CountDownLatch(1);
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var jobs = new ArrayList<Future<Boolean>>();
            for (int i = 0; i < 12; i++) {
                int choice = i;
                jobs.add(workers.submit(() -> {
                    var instance = new TopicPool(root, RULES);
                    start.await();
                    try {
                        if (choice == 0) instance.trash(id);
                        else instance.markStarted(id, "p" + choice);
                        return true;
                    } catch (IllegalStateException conflict) {
                        return false;
                    }
                }));
            }
            start.countDown();
            int wins = 0;
            for (var job : jobs) if (job.get()) wins++;
            assertEquals(1, wins);
        }
        var card = first.cards().getFirst();
        assertTrue(card.started() ^ card.trashed());
        assertThrows(IllegalStateException.class, () -> first.markStarted(id, "late"));
    }

    private static String hundred(String prefix) {
        var response = response();
        for (int i = 0; i < 100; i++) append(response, (i < 25 ? "shared" : prefix) + i);
        return response.toString();
    }

    private static ObjectNode response() {
        var root = JSON.createObjectNode().put("cutoff", "2025-01-01");
        root.putArray("candidates");
        return root;
    }

    private static ObjectNode append(ObjectNode root, String title) {
        ObjectNode row = root.withArray("candidates").addObject().put("title", title).put("question", title + " 目标")
                .put("field", "图论").put("source", "https://example.org/test").put("overlap", "clear")
                .put("confidence", "中").put("decision", "未入选").put("reason", "需复核")
                .put("condition", "复评").put("evidence", "第 2 节");
        var scores = row.putArray("points");
        for (int i = 0; i < 8; i++) scores.add(4);
        return row;
    }
}
