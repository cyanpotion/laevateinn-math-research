package com.xenoamess.cyan_potion.laevateinn.topics;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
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

    private static final class FollowUps implements TopicDraw.PinnedSearch {
        final List<UUID> requests = new ArrayList<>();
        final List<String> prompts = new ArrayList<>();
        final List<ObjectNode> candidates;
        final List<String> visits = new ArrayList<>();
        String rules;
        boolean unavailable;

        FollowUps(ObjectNode... candidates) { this.candidates = List.of(candidates); }

        TopicDraw.Sources sources() { return new TopicDraw.Sources(visits, List.of()); }
        @Override public boolean canSupplement() { return true; }
        @Override public String draw(String request, String digest) {
            assertNull(rules);
            rules = digest;
            visits.add("https://example.org/test");
            return response(candidates);
        }
        @Override public String supplement(UUID id, String prompt, String digest) throws IOException {
            assertEquals(rules, digest);
            assertFalse(requests.contains(id));
            requests.add(id);
            prompts.add(prompt);
            if (unavailable) throw new IOException("unknown delivery");
            String source = "https://example.org/visit-" + requests.size();
            visits.clear();
            visits.add(source);
            String title = JSON.readTree(prompt.lines().toList().getLast()).path("title").textValue();
            if ("Broken".equals(title)) return "{";
            if ("Retargeted".equals(title)) title = "Other";
            if ("Reused".equals(title)) source = "https://example.org/test";
            return response(List.of(row(title, "Trees").put("source", source).put("evidence", "核实定理 2")));
        }
    }

    private TopicDraw repairPlan(FollowUps searches, int limit) throws IOException {
        return new TopicDraw(new TopicPool(profile, RULES), owner, profile.resolve("shelf"), 127, "graphs",
                Map.of("Trees", 1), List::of, () -> true, searches, limit, null, searches::sources);
    }

    @Test void supplementalSearchPreservesTheBatchAndChecksEachQuestionAgainstItsOwnVisits() throws Exception {
        var search = new FollowUps(row("Ready", "Trees"), row("Broken", "Trees").put("overlap", "search_failed"),
                row("Retargeted", "Trees").put("overlap", "uncertain"),
                row("Reused", "Trees").put("overlap", "search_failed"),
                row("Missing", "Trees").put("source", "https://example.org/not-opened"),
                row("Again", "Trees").put("overlap", "search_failed").put("reason", "private diagnostic"),
                row("Again", "Trees").put("overlap", "search_failed"));
        var plan = repairPlan(search, TopicDraw.RETRY_FAILED_TOPICS);
        assertTrue(plan.preview().contains("仅补查失败的原题"));
        assertEquals(TopicDraw.RETRY_FAILED_TOPICS, plan.allowance());
        var batch = plan.run(plan.preview(), ignored -> {}).batch();
        assertEquals(5, search.requests.size());
        assertFalse(search.requests.contains(plan.requestId()));
        assertEquals(127, batch.target());
        assertEquals(7, batch.registered());
        assertEquals(4, batch.failedSearchCount());
        assertEquals(List.of("Ready", "Missing", "Again"), batch.cards().stream().map(TopicPool.Card::title).toList());
        assertEquals("https://example.org/visit-5", batch.cards().getLast().source());
        for (var prompt : search.prompts) {
            assertFalse(prompt.contains("Ready") || prompt.contains("private diagnostic"));
        }
        var folder = Path.of(batch.report()).getParent();
        assertEquals(response(search.candidates), Files.readString(folder.resolve("research.json")));
        assertTrue(Files.readString(folder.resolve("supplement-T6/search-sources.json")).contains("visit-5"));
        assertFalse(Files.readString(folder.resolve("search-sources.json")).contains("visit-5"));
        var reopened = new TopicPool(profile, RULES);
        assertEquals(List.of(batch), reopened.batches());
        assertEquals(batch, reopened.latestReveal().orElseThrow());
    }

    @Test void aSingleRequestStillNeedsOpenedSourcesAndNeverCallsTheSupplementProvider() throws Exception {
        var search = new FollowUps(row("Ready", "Trees"), row("Missing", "Trees").put("source", "https://example.org/other"));
        var plan = repairPlan(search, 1);
        var batch = plan.run(plan.preview(), ignored -> {}).batch();
        assertTrue(search.requests.isEmpty());
        assertEquals(List.of("Ready"), batch.cards().stream().map(TopicPool.Card::title).toList());
        assertEquals(1, batch.failedSearchCount());
    }

    @Test void aVetoWithoutItsOwnVisitCannotFreezeAnExistingCard() throws Exception {
        var pool = new TopicPool(profile, RULES);
        var original = pool.add("Existing", "Existing question");
        var search = new FollowUps(row("Existing", "Trees").put("overlap", "duplicate")
                .put("source", "https://example.org/missing"), row("Ready", "Trees"));
        var plan = repairPlan(search, TopicDraw.RETRY_FAILED_TOPICS);
        var batch = plan.run(plan.preview(), ignored -> {}).batch();
        assertEquals(1, batch.failedSearchCount());
        assertEquals(List.of("Ready"), batch.cards().stream().map(TopicPool.Card::title).toList());
        assertTrue(search.requests.isEmpty());
        assertTrue(pool.cards().contains(original));
    }

    @Test void aLimitedOrInterruptedSupplementNeverRedrawsOrLosesTheOtherCards() throws Exception {
        for (boolean unavailable : List.of(true, false)) {
            var search = new FollowUps(row("Ready " + unavailable, "Trees"),
                    row("First " + unavailable, "Trees").put("overlap", "search_failed"),
                    row("Second " + unavailable, "Trees").put("overlap", "search_failed"));
            search.unavailable = unavailable;
            var plan = repairPlan(search, unavailable ? TopicDraw.RETRY_FAILED_TOPICS : 2);
            var result = plan.run(plan.preview(), ignored -> {});
            assertNull(result.stop());
            assertEquals(1, search.requests.size());
            assertEquals(unavailable ? 1 : 2, result.batch().cards().size());
            assertEquals(unavailable ? 2 : 1, result.batch().failedSearchCount());
            assertThrows(IOException.class, () -> plan.run(plan.preview(), ignored -> {}));
        }
    }

    private static void assertSingleRequest(TopicDraw draw, TopicDraw.Result result) {
        assertEquals(1, draw.allowance());
        String id = draw.requestId().toString();
        assertEquals(id, result.batch().id());
        assertTrue(draw.preview().contains("请求编号 " + id), draw::preview);
        assertTrue(draw.preview().contains("目标 10 张"), draw::preview);
        assertTrue(draw.preview().contains("仅发起 1 次检索"), draw::preview);
        assertFalse(draw.preview().contains("最多再检索") || draw.preview().contains("续组"));
        assertTrue(result.message().contains("实际收录 " + result.batch().cards().size() + " 张"), result::message);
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
            assertEquals(1, requests.size());
            writer.saveDraft(id, "Private new title", "Another version saved during the search.");
            return response(List.of(row("ＰＲＩＶＡＴＥ-initial title", "Trees"),
                    row("Other", "Trees").put("question", "Private revised title"),
                    row("Private new title", "Trees"), row("Private root problem", "Trees"),
                    row("Fresh topic", "Trees")));
        }, 2);
        var result = draw.run(draw.preview(), _ -> {});
        assertEquals(1, requests.size(), result.message());
        assertSingleRequest(draw, result);
        assertEquals(draw.preview(), requests.getFirst());
        for (String request : requests) {
            assertTrue(request.contains("Visible tree project"));
            assertFalse(request.contains("Private"));
            assertFalse(request.contains("Another version"));
        }
        assertEquals(1, result.batch().cards().size());
        assertEquals(4, result.batch().issues().size());
        assertEquals("Fresh topic", result.batch().cards().getFirst().title());
        assertTrue(book.topics().cards().stream().noneMatch(c -> c.title().contains("Private")));
        assertEquals(1, book.store().list().size());
    }

    @Test void repeatingAnOldTopicInANewRequestIsNeitherASecondOpinionNorARevision() throws Exception {
        var first = row("Trees 1", "Trees");
        first.putArray("points").add(4).add(5).add(5).add(4).add(4).add(4).add(4).add(4);
        var followup = rows(9, "Paths");
        followup.addFirst(row("Trees 1", "Trees").put("verified", true));
        var sent = new AtomicInteger();
        var draw = plan(2, ignored -> {
            sent.incrementAndGet();
            return response(List.of(first));
        });
        var initial = draw.run(draw.preview(), ignored -> {}).batch();
        assertEquals(1, sent.get());
        assertEquals(1, initial.cards().size());
        var next = plan(2, ignored -> {
            sent.incrementAndGet();
            return response(followup);
        });
        var batch = next.run(next.preview(), ignored -> {}).batch();
        assertEquals(2, sent.get());
        assertNotEquals(initial.id(), batch.id());
        assertEquals(9, batch.cards().size());
        assertEquals(1, batch.issues().size());
        var kept = new TopicPool(profile, RULES).cards().stream()
                .filter(c -> c.title().equals("Trees 1")).findFirst().orElseThrow();
        assertEquals(initial.cards().getFirst(), kept);
        assertEquals("A", kept.grade());
        assertTrue(kept.reason().startsWith("本轮初评 · 待独立复核"));
        assertFalse(kept.reason().contains("跨档"));
    }

    @Test void weightedSearchUsesOnlyApprovedInputsAndKeepsEligibleCardsBeyondItsTarget() throws Exception {
        var pool = new TopicPool(profile, RULES);
        var weights = new LinkedHashMap<String, Integer>();
        weights.put("Trees", 7);
        weights.put("Paths", 3);
        var requests = new ArrayList<String>();
        var titles = new ArrayList<>(List.of("original paper"));
        var draw = new TopicDraw(pool, owner, profile, 10, "graphs", weights, () -> titles, () -> true, request -> {
            requests.add(request);
            assertEquals(1, requests.size());
            titles.add("private new paper");
            var first = pool.add("private new card", "private new question");
            var candidates = rows(7, "Trees");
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
        assertSingleRequest(draw, result);
        assertEquals(1, requests.size(), result.message());
        assertEquals(draw.preview(), requests.getFirst());
        assertTrue(draw.preview().contains("\"targets\":{\"Trees\":7,\"Paths\":3}"));
        assertTrue(draw.preview().contains("original paper"));
        assertFalse(draw.preview().contains("\"taken\":"));
        assertFalse(draw.preview().contains("private new"));
        assertFalse(draw.preview().contains(owner.toString()) || draw.preview().contains(profile.toString()));
        assertEquals(10, result.batch().target());
        assertEquals(12, result.batch().cards().size());
        assertEquals(12, result.batch().cards().stream().map(TopicPool.Card::id).distinct().count());
        assertEquals(3, result.batch().issues().size());
        assertTrue(result.batch().issues().stream().anyMatch(issue -> issue.startsWith("T8 ")));
        assertTrue(result.batch().issues().stream().anyMatch(issue -> issue.startsWith("T11 ")));
        assertTrue(result.batch().issues().stream().anyMatch(issue -> issue.contains("重复")));
        assertTrue(result.batch().cards().stream().noneMatch(card -> card.title().equals("renamed")
                || card.title().equals("private new paper")));
        assertEquals(Map.of("Trees", 0, "Paths", 0), result.batch().remaining());
        assertEquals(0, result.batch().deficit());
        assertEquals(13, pool.cards().size());
        assertEquals(1, pool.batches().size());
        assertEquals(10, pool.batches().getFirst().target());
        assertEquals(result.batch(), new TopicPool(profile, RULES).latestReveal().orElseThrow());
    }

    @Test void lostResponseDoesNotReplayAndRequiresFreshConsentForTheSameScope() throws Exception {
        var sent = new AtomicInteger();
        var draw = plan(request -> {
            sent.incrementAndGet();
            throw new IOException("sensitive");
        });
        var lost = draw.run(draw.preview(), ignore -> { });
        assertEquals(10, lost.batch().deficit());
        assertEquals(1, sent.get());
        assertFalse(lost.message().contains("sensitive"));
        assertThrows(IOException.class, () -> draw.run(draw.preview(), ignore -> { }));
        var pool = new TopicPool(profile, RULES);
        assertTrue(pool.cards().isEmpty());
        for (var other : List.of(
                new TopicDraw(pool, UUID.randomUUID(), profile.resolve("shelf"), 10, "graphs",
                        Map.of(), List::of, () -> true, request -> EMPTY),
                new TopicDraw(pool, owner, profile.resolve("elsewhere"), 10, "graphs",
                        Map.of(), List::of, () -> true, request -> EMPTY))) {
            assertFalse(other.preview().contains("可能已送达"));
        }
        var fresh = plan(request -> {
            sent.incrementAndGet();
            return response(rows(8, "Paths"));
        });
        assertTrue(fresh.preview().contains("可能已送达"));
        assertEquals(1, sent.get());
        var done = fresh.run(fresh.preview(), ignore -> { });
        assertSingleRequest(fresh, done);
        assertEquals(8, done.batch().cards().size());
        assertEquals(2, done.batch().deficit());
        assertNotEquals(lost.batch().id(), done.batch().id());
        assertEquals(2, sent.get());
        assertEquals(done.batch(), pool.latestReveal().orElseThrow());
        assertFalse(plan(request -> EMPTY).preview().contains("可能已送达"));
    }

    @Test void emptyResultNeverTriggersFollowupsOrLetsStaleConsentStartAnotherSearch() throws Exception {
        var count = new AtomicInteger();
        var draw = plan(request -> { count.incrementAndGet(); return EMPTY; });
        var stale = plan(request -> fail("stale preview"));
        var result = draw.run(draw.preview(), ignore -> { });
        assertSingleRequest(draw, result);
        assertEquals(1, count.get());
        assertEquals(10, result.batch().deficit());
        assertThrows(IOException.class, () -> stale.run(stale.preview(), ignore -> { }));
        var next = plan(request -> fail("changed consent"));
        assertNotEquals(draw.preview(), next.preview());
        assertThrows(IOException.class, () -> next.run(next.preview() + "!", ignore -> { }));
        assertEquals(1, new TopicPool(profile, RULES).batches().size());
    }

    @Test void legacyLimitSettingsCannotIncreaseTheNumberOfSearchesPerConfirmation() throws Exception {
        for (int bad : new int[] {-1, 0, 1000, Integer.MAX_VALUE}) {
            assertThrows(IllegalArgumentException.class, () -> plan(bad, request -> fail("invalid limit")));
        }
        List<String> requests = new ArrayList<>();
        for (int limit : new int[] {2, 999, 1}) {
            var draw = plan(limit, request -> { requests.add(request); return EMPTY; });
            var status = new ArrayList<String>();
            int before = requests.size();
            var result = draw.run(draw.preview(), status::add);
            assertSingleRequest(draw, result);
            assertEquals(before + 1, requests.size());
            assertEquals(draw.preview(), requests.getLast());
            assertEquals(List.of("正在检索 10 张 · 请求 " + result.batch().id()), status);
        }
        assertEquals(3, requests.stream().distinct().count());
        var stale = plan(999, request -> fail("old consent"));
        assertThrows(IOException.class, () -> stale.run(requests.getLast(), ignored -> { }));
        assertEquals(3, new TopicPool(profile, RULES).batches().size());
    }

    @Test void newRequestsKeepPartialCardsButNeverMergeThemEvenAfterAnUnknownReply() throws Exception {
        var attempts = new AtomicInteger();
        var draw = plan(5, request -> { attempts.incrementAndGet(); return response(rows(3, "Trees")); });
        var partial = draw.run(draw.preview(), ignored -> { });
        assertSingleRequest(draw, partial);
        assertEquals(3, partial.batch().cards().size());
        var interrupted = plan(1, request -> {
            attempts.incrementAndGet();
            throw new IOException("lost reply");
        });
        var result = interrupted.run(interrupted.preview(), ignored -> { });
        assertEquals(2, attempts.get());
        assertTrue(result.batch().cards().isEmpty());
        var pool = new TopicPool(profile, RULES);
        assertEquals(partial.batch(), pool.latestReveal().orElseThrow());
        var fresh = plan(99, request -> { attempts.incrementAndGet(); return response(rows(7, "Paths")); });
        assertTrue(fresh.preview().contains("可能已送达"));
        var latest = fresh.run(fresh.preview(), ignored -> { });
        assertSingleRequest(fresh, latest);
        assertEquals(7, latest.batch().cards().size());
        assertEquals(3, latest.batch().deficit());
        assertEquals(3, List.of(partial, result, latest).stream().map(r -> r.batch().id()).distinct().count());
        assertEquals(3, attempts.get());
        assertEquals(10, pool.cards().size());
        assertEquals(2, pool.batches().size());
        assertEquals(latest.batch(), pool.latestReveal().orElseThrow());
    }

    @Test void legacyCheckpointReplaysWithoutRenewalAndInvalidPersistedLimitsNeverDefault() throws Exception {
        var draw = plan(request -> response(rows(3, "Trees")));
        var partial = draw.run(draw.preview(), ignored -> { });
        var file = profile.resolve("topics/pool.json");
        var state = JSON.readTree(Files.readString(file));
        var checkpoint = (ObjectNode) state.path("draws").properties().iterator().next().getValue();
        // In the original format the group had its own UUID, distinct from every reviewed part.
        String groupId = UUID.randomUUID().toString();
        checkpoint.put("id", groupId);
        checkpoint.remove("limit");
        var turns = checkpoint.withArray("turns");
        turns.addObject().put("rules", turns.get(0).path("rules").asText()).put("batch", "");
        Files.writeString(file, state.toString());
        var legacy = plan(999, request -> fail("preview only"));
        assertTrue(legacy.preview().contains("可能已送达"));
        assertEquals(1, legacy.allowance());
        assertTrue(legacy.preview().contains("目标 10 张"));
        assertNotEquals(groupId, legacy.requestId().toString());
        var replay = new TopicPool(profile, RULES).latestReveal().orElseThrow();
        assertEquals(groupId, replay.id());
        assertEquals(partial.batch().cards(), replay.cards());
        assertEquals(10, replay.target());
        assertEquals(state, JSON.readTree(Files.readString(file)));
        for (String bad : List.of("null", "0", "1000", "3.5", "\"2\"")) {
            checkpoint.set("limit", JSON.readTree(bad));
            Files.writeString(file, state.toString());
            assertThrows(IOException.class, () -> plan(2, request -> fail("invalid persisted limit")));
            assertEquals(state, JSON.readTree(Files.readString(file)));
        }
    }

    @Test void cancellationAndLostGrantKeepEarlierReviewsWithoutDispatchingAnotherRequest() throws Exception {
        var sends = new AtomicInteger();
        var first = plan(request -> { sends.incrementAndGet(); return response(rows(2, "Trees")); });
        var saved = first.run(first.preview(), ignore -> { });
        var draw = plan(request -> {
            sends.incrementAndGet();
            throw new InterruptedException();
        });
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var result = executor.submit(() -> draw.run(draw.preview(), ignore -> { })).get(30, TimeUnit.SECONDS);
            assertTrue(result.message().contains("取消"));
            assertTrue(result.batch().cards().isEmpty());
            assertNotEquals(saved.batch().id(), result.batch().id());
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
        assertTrue(result.batch().cards().isEmpty());
        assertEquals(3, sends.get());
        assertEquals(saved.batch().cards(), pool.cards());
        assertEquals(saved.batch(), pool.latestReveal().orElseThrow());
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

    @Test void tenCardDrawStopsAfterTheOnlyRequestWhetherOrNotAllRowsAreValid() throws Exception {
        verifyExactDraw(10);
        verifyMixedDraw(10);
    }

    @Test void largerDrawSizesAlsoStopAfterTheOnlyRequest() throws Exception {
        for (int n : new int[] {30, 100}) {
            verifyExactDraw(n);
            verifyMixedDraw(n);
        }
    }

    private void verifyExactDraw(int n) throws Exception {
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

    private void verifyMixedDraw(int n) throws Exception {
        Path root = Files.createDirectory(profile.resolve("mixed-" + n));
        var candidates = rows(n, "Trees");
        candidates.getFirst().put("reason", "\u00a0待填\u202f");
        candidates.get(1).put("freeze", "\u2007").put("reason", "先核对\u2028原文").put("grade", "A");
        candidates.get(2).withArray("points").set(0, JSON.getNodeFactory().numberNode(6));
        var pool = new TopicPool(root, RULES);
        var attempts = new AtomicInteger();
        var draw = new TopicDraw(pool, owner, root, n, "graphs", Map.of(),
                List::of, () -> true, request -> {
                    assertEquals(1, attempts.incrementAndGet());
                    return response(candidates);
                }, 2);
        var result = draw.run(draw.preview(), ignore -> { });
        var batch = result.batch();
        assertEquals(n - 2, batch.cards().size(), result.message());
        assertEquals(1, attempts.get());
        assertEquals(n, batch.registered());
        assertEquals(2, batch.deficit());
        assertEquals(List.of("T1 缺少 reason", "T3 原分须为 0–5 的整数或 null"), batch.issues());
        assertTrue(batch.cards().stream().allMatch(card -> card.grade().equals("B")));
        assertEquals(batch, pool.latestReveal().orElseThrow());
    }

    @Test void aCorruptReviewCannotBeReplayedOrSilentlyReplacedByANewRequest() throws Exception {
        var draw = plan(1, request -> response(rows(1, "Trees")));
        assertEquals(1, draw.run(draw.preview(), ignore -> { }).batch().cards().size());
        Path file = profile.resolve("topics/pool.json");
        var state = JSON.readTree(Files.readString(file));
        var archived = (ObjectNode) state.path("batches").path(0).path("cards").path(0);
        archived.put("grade", "X");
        Files.writeString(file, state.toString());
        assertThrows(IOException.class, () -> plan(request -> fail("invalid archived grade")));
        assertThrows(IOException.class, () -> new TopicPool(profile, RULES).latestReveal());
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
        TopicDraw.PinnedSearch search = (request, digest) -> {
            requests.add(request);
            digests.add(digest);
            assertEquals(new RuleLoader(root).snapshot(0, RuleLoader.Role.COORDINATOR).digest(), digest);
            var saved = JSON.readTree(Files.readString(profile.resolve("topics/pool.json")));
            var matching = saved.path("draws").properties().stream().map(Map.Entry::getValue)
                    .filter(c -> request.contains("请求编号 " + c.path("id").textValue())).toList();
            assertEquals(1, matching.size());
            var turns = matching.getFirst().path("turns");
            assertEquals(1, turns.size());
            assertEquals(digest, turns.get(0).path("rules").textValue());
            assertEquals("", turns.get(0).path("batch").textValue());
            assertFalse(request.contains(digest));
            return EMPTY;
        };
        for (String step : List.of("FIRST", "SECOND")) {
            Files.writeString(root.resolve("step.md"), step);
            var draw = new TopicDraw(pool, owner, profile, 10, "graphs", Map.of(), List::of, () -> true,
                    search, 2);
            int before = requests.size();
            draw.run(draw.preview(), ignored -> {});
            assertEquals(before + 1, requests.size());
            assertEquals(draw.preview(), requests.getLast());
        }
        assertEquals(2, digests.size());
        assertNotEquals(digests.getFirst(), digests.getLast());
        assertEquals(2, pool.batches().size());
    }

    @Test void changedScorerBlocksTheNextSearchBeforeReservingAnotherSlot() throws Exception {
        var root = testRules();
        var pool = new TopicPool(profile, root);
        var sent = new AtomicInteger();
        TopicDraw.PinnedSearch search = (request, digest) -> {
            sent.incrementAndGet();
            return EMPTY;
        };
        var draw = new TopicDraw(pool, owner, profile, 10, "graphs", Map.of(), List::of, () -> true, search, 2);
        draw.run(draw.preview(), ignored -> {});
        var file = profile.resolve("topics/pool.json");
        byte[] before = Files.readAllBytes(file);
        var next = new TopicDraw(pool, owner, profile, 10, "graphs", Map.of(), List::of, () -> true, search, 2);
        Files.writeString(root.resolve("analysis/review_topics.py"), "# Changed tool");
        var result = next.run(next.preview(), ignored -> {});
        assertEquals(1, sent.get());
        assertTrue(result.message().contains("未发起检索"));
        assertArrayEquals(before, Files.readAllBytes(file));
        var turns = JSON.readTree(before).path("draws").properties().iterator().next().getValue().path("turns");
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
