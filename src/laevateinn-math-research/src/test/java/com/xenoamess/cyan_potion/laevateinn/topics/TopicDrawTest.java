package com.xenoamess.cyan_potion.laevateinn.topics;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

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

    private TopicDraw plan(int limit, TopicDraw.Search search) throws IOException {
        return new TopicDraw(new TopicPool(profile, RULES), owner, profile.resolve("shelf"), 10, "graphs",
                Map.of(), List::of, () -> true, search, limit);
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

    @Test void privateArchiveHistoryIsRecheckedAtAdmissionWithoutChangingAnyApprovedRequest() throws Exception {
        var shelf = profile.resolve("shelf");
        var writer = new Notebook(Path.of("."), profile.resolve("other"), shelf);
        var book = new Notebook(Path.of("."), profile, shelf);
        var origin = writer.topics().add("Visible tree project", "Private root problem");
        var id = writer.start(origin.id(), "stable").id();
        writer.saveDraft(id, "Private initial title", "Private body.");
        writer.saveDraft(id, "Private revised title", "Private body, second draft.");
        var requests = new ArrayList<String>();
        var draw = new TopicDraw(book.topics(), owner, shelf, 10, "graphs", Map.of(),
                book.topicShelf(), () -> true, request -> {
            requests.add(request);
            if (requests.size() > 1) return response(rows(9, "Paths"));
            writer.saveDraft(id, "Private new title", "Another version saved during the search.");
            return response(List.of(row("ＰＲＩＶＡＴＥ-initial title", "Trees"),
                    row("Other", "Trees").put("question", "Private revised title"),
                    row("Private new title", "Trees"), row("Private root problem", "Trees"),
                    row("Fresh topic", "Trees")));
        }, 2);
        var result = draw.run(draw.preview(), _ -> {});
        assertEquals(2, requests.size(), result.message());
        assertEquals(draw.preview(), requests.getFirst());
        for (String request : requests) {
            assertTrue(request.contains("Visible tree project"));
            assertFalse(request.contains("Private"));
            assertFalse(request.contains("Another version"));
        }
        assertEquals(10, result.batch().cards().size());
        assertEquals(4, result.batch().issues().size());
        assertEquals("Fresh topic", result.batch().cards().getFirst().title());
        assertTrue(book.topics().cards().stream().noneMatch(c -> c.title().contains("Private")));
        assertEquals(1, book.store().list().size());
    }

    @Test void aRepeatInAFollowupIsNeitherASecondOpinionNorARevision() throws Exception {
        var first = row("Trees 1", "Trees");
        first.putArray("points").add(4).add(5).add(5).add(4).add(4).add(4).add(4).add(4);
        var followup = rows(9, "Paths");
        followup.addFirst(row("Trees 1", "Trees").put("verified", true));
        var sent = new AtomicInteger();
        var draw = plan(2, ignored -> sent.incrementAndGet() == 1
                ? response(List.of(first)) : response(followup));
        var batch = draw.run(draw.preview(), ignored -> {}).batch();
        assertEquals(2, sent.get());
        assertEquals(10, batch.cards().size());
        assertEquals(1, batch.issues().size());
        var kept = batch.cards().getFirst();
        assertEquals("A", kept.grade());
        assertTrue(kept.reason().startsWith("本轮初评 · 待独立复核"));
        assertFalse(kept.reason().contains("跨档"));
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

    @Test void configuredLimitControlsEveryPromptAndRequiresExplicitRenewal() throws Exception {
        for (int bad : new int[] {-1, 0, 1000, Integer.MAX_VALUE}) {
            assertThrows(IllegalArgumentException.class, () -> plan(bad, request -> fail("invalid limit")));
        }
        assertTrue(plan(999, request -> fail("preview only")).preview().contains("最多再检索 999 次"));
        List<String> requests = new ArrayList<>();
        var first = plan(2, request -> { requests.add(request); return EMPTY; });
        var status = new ArrayList<String>();
        var result = first.run(first.preview(), status::add);
        assertEquals(2, requests.size());
        assertTrue(requests.getFirst().contains("每组上限 2 次"));
        assertTrue(requests.getFirst().contains("最多再检索 2 次"));
        assertTrue(requests.getLast().contains("最多再检索 1 次"));
        assertTrue(status.getLast().contains("2 / 2 次"));
        assertTrue(result.message().contains("本组已达 2 次"));
        var next = plan(999, request -> { requests.add(request); return EMPTY; });
        assertTrue(next.preview().contains("本批沿用原上限，每组 2 次"));
        assertTrue(next.preview().contains("第 2 组，第 1 次"));
        assertTrue(next.preview().contains("最多再检索 2 次"));
        assertEquals(2, requests.size());
        assertThrows(IOException.class, () -> next.run(first.preview(), ignored -> { }));
        assertEquals(2, requests.size());
    }

    @Test void reducingLimitAfterAnUnknownRequestDoesNotDiscardCardsOrExpandTheNextConsent() throws Exception {
        var attempts = new AtomicInteger();
        var draw = plan(5, request -> {
            if (attempts.incrementAndGet() == 1) return response(rows(3, "Trees"));
            throw new IOException("lost reply");
        });
        var partial = draw.run(draw.preview(), ignored -> { });
        var reduced = plan(1, request -> { attempts.incrementAndGet(); return EMPTY; });
        assertTrue(reduced.preview().contains("可能已送达"));
        assertTrue(reduced.preview().contains("第 1 组，第 3 次"));
        assertTrue(reduced.preview().contains("最多再检索 1 次"));
        assertEquals(2, attempts.get());
        var result = reduced.run(reduced.preview(), ignored -> { });
        assertEquals(3, attempts.get());
        assertEquals(partial.batch().cards(), result.batch().cards());
        assertTrue(result.message().contains("本组还剩 2 次"));
        var resumed = plan(99, request -> response(rows(7, "Paths")));
        assertTrue(resumed.preview().contains("第 1 组，第 4 次"));
        assertTrue(resumed.preview().contains("最多再检索 2 次"));
        assertEquals(0, resumed.run(resumed.preview(), ignored -> { }).batch().deficit());
        assertTrue(plan(99, request -> fail("fresh preview")).preview().contains("每组上限 99 次"));
    }

    @Test void legacyCheckpointKeepsTenAndInvalidPersistedLimitsNeverDefault() throws Exception {
        var draw = plan(request -> { throw new IOException(); });
        draw.run(draw.preview(), ignored -> { });
        var file = profile.resolve("topics/pool.json");
        var state = JSON.readTree(Files.readString(file));
        var checkpoint = (ObjectNode) state.path("draws").properties().iterator().next().getValue();
        checkpoint.remove("limit");
        Files.writeString(file, state.toString());
        var legacy = plan(999, request -> fail("preview only"));
        assertTrue(legacy.preview().contains("可能已送达"));
        assertTrue(legacy.preview().contains("本批沿用原上限，每组 10 次"));
        assertTrue(legacy.preview().contains("最多再检索 9 次"));
        for (String bad : List.of("null", "0", "1000", "3.5", "\"2\"")) {
            checkpoint.set("limit", JSON.readTree(bad));
            Files.writeString(file, state.toString());
            assertThrows(IOException.class, () -> plan(2, request -> fail("invalid persisted limit")));
            assertEquals(state, JSON.readTree(Files.readString(file)));
        }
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

    @Test void invalidRowsNeverLoseValidCardsOrOccupyADeficitSlot() throws Exception {
        for (int n : new int[] {10, 30, 100}) {
            Path root = Files.createDirectory(profile.resolve("mixed-" + n));
            var candidates = rows(n, "Trees");
            candidates.getFirst().put("reason", "\u00a0待填\u202f");
            candidates.get(1).put("freeze", "\u2007").put("reason", "先核对\u2028原文").put("grade", "A");
            candidates.get(2).withArray("points").set(0, JSON.getNodeFactory().numberNode(6));
            var pool = new TopicPool(root, RULES);
            var attempts = new AtomicInteger();
            var draw = new TopicDraw(pool, owner, root, n, "graphs", Map.of(),
                    List::of, () -> true, request -> {
                        if (attempts.incrementAndGet() == 1) return response(candidates);
                        assertTrue(request.contains("目标 2 张"), request);
                        return response(rows(3, "Paths"));
                    }, 2);
            var result = draw.run(draw.preview(), ignore -> { });
            var batch = result.batch();
            assertEquals(n, batch.cards().size(), result.message());
            assertEquals(2, attempts.get());
            assertEquals(n + 3, batch.registered());
            assertEquals(List.of("T1 缺少 reason", "T3 原分须为 0–5 的整数或 null", "T" + (n + 3) + " 超出本批名额"),
                    batch.issues());
            assertTrue(batch.cards().stream().allMatch(card -> card.grade().equals("B")));
            assertEquals(batch, pool.latestReveal().orElseThrow());
        }
    }

    @Test void aCorruptReviewCannotOccupyAPlaceWhenResuming() throws Exception {
        var draw = plan(1, request -> response(rows(1, "Trees")));
        assertEquals(1, draw.run(draw.preview(), ignore -> { }).batch().cards().size());
        Path file = profile.resolve("topics/pool.json");
        var state = JSON.readTree(Files.readString(file));
        var archived = (ObjectNode) state.path("batches").path(0).path("cards").path(0);
        archived.put("grade", "X");
        Files.writeString(file, state.toString());
        assertThrows(IOException.class, () -> plan(request -> fail("invalid archived grade")));
        assertEquals(state, JSON.readTree(Files.readString(file)));
    }

    private Path testRules() throws IOException {
        var root = Files.createDirectory(profile.resolve("math_research_public"));
        Files.createDirectory(root.resolve("analysis"));
        var tool = "analysis/review_topics.py";
        Files.copy(RULES.resolve(tool), root.resolve(tool));
        Files.writeString(root.resolve("rules.json"), """
                {"format":1,"name":"math_research_public","common":["common.md"],
                 "steps":{"0":["step.md","analysis/review_topics.py"]}}
                """);
        Files.writeString(root.resolve("common.md"), "SYNTHETIC");
        Files.writeString(root.resolve("step.md"), "FIRST");
        return root;
    }

    @Test void aChangedRuleSnapshotDoesNotMixTheOldSearchWithTheNewReview() throws Exception {
        var root = testRules();
        var step = root.resolve("step.md");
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

    @Test void eachSearchReceivesItsOwnPersistedDigestWithoutChangingTheApprovedText() throws Exception {
        var root = testRules();
        var pool = new TopicPool(profile, root);
        var digests = new ArrayList<String>();
        var requests = new ArrayList<String>();
        var draw = new TopicDraw(pool, owner, profile, 10, "graphs", Map.of(), List::of, () -> true,
                (request, digest) -> {
                    requests.add(request);
                    digests.add(digest);
                    assertEquals(new RuleLoader(root).snapshot(0, RuleLoader.Role.COORDINATOR).digest(), digest);
                    var saved = JSON.readTree(Files.readString(profile.resolve("topics/pool.json")));
                    var turns = saved.path("draws").properties().iterator().next().getValue().path("turns");
                    assertEquals(digest, turns.get(turns.size() - 1).path("rules").textValue());
                    assertFalse(request.contains(digest));
                    return EMPTY;
                }, 2);
        draw.run(draw.preview(), ignored -> {
            if (requests.size() == 1) assertDoesNotThrow(() -> Files.writeString(root.resolve("step.md"), "SECOND"));
        });
        assertEquals(2, digests.size());
        assertNotEquals(digests.getFirst(), digests.getLast());
        assertEquals(draw.preview(), requests.getFirst());
        assertEquals(2, pool.batches().size());
    }

    @Test @ResourceLock(Resources.SYSTEM_PROPERTIES)
    void unavailablePythonStopsBeforeReservationAndHidesTheLocalPath() throws Exception {
        String key = "laevateinn.python";
        String previous = System.setProperty(key, profile.resolve("PRIVATE-MISSING.exe").toString());
        try {
            var draw = plan(request -> fail("unavailable scorer must not consume a search"));
            var result = draw.run(draw.preview(), ignored -> { });
            assertTrue(result.message().contains("Python"), result.message());
            assertFalse(result.message().contains("PRIVATE-MISSING"));
            assertFalse(Files.exists(profile.resolve("topics/pool.json")));
            assertTrue(plan(request -> EMPTY).preview().contains("新批次"));
        } finally {
            if (previous == null) System.clearProperty(key);
            else System.setProperty(key, previous);
        }
    }

    @Test void changedScorerBlocksTheNextSearchBeforeReservingAnotherSlot() throws Exception {
        var root = testRules();
        var pool = new TopicPool(profile, root);
        var sent = new AtomicInteger();
        var draw = new TopicDraw(pool, owner, profile, 10, "graphs", Map.of(), List::of, () -> true,
                (request, digest) -> {
                    sent.incrementAndGet();
                    return EMPTY;
                }, 2);
        var result = draw.run(draw.preview(), ignored -> {
            if (sent.get() == 1) assertDoesNotThrow(() ->
                    Files.writeString(root.resolve("analysis/review_topics.py"), "# Changed tool"));
        });
        assertEquals(1, sent.get());
        assertTrue(result.message().contains("未发起检索"));
        var saved = JSON.readTree(Files.readString(profile.resolve("topics/pool.json")));
        var turns = saved.path("draws").properties().iterator().next().getValue().path("turns");
        assertEquals(1, turns.size());
        assertFalse(turns.get(0).path("batch").asText().isEmpty());
    }

    @Test void aPresentScorerOutsideTheReservedDependenciesCannotEnableSearch() throws Exception {
        var root = testRules();
        Files.writeString(root.resolve("rules.json"), """
                {"format":1,"name":"math_research_public","common":["common.md"],"steps":{"0":["step.md"]}}
                """);
        var pool = new TopicPool(profile, root);
        var draw = new TopicDraw(pool, owner, profile, 10, "graphs", Map.of(), List::of, () -> true,
                (request, digest) -> fail("untracked tool"), 1);
        var result = draw.run(draw.preview(), ignored -> { });
        assertTrue(result.message().contains("未发起检索"), result.message());
        assertFalse(Files.exists(profile.resolve("topics/pool.json")));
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
