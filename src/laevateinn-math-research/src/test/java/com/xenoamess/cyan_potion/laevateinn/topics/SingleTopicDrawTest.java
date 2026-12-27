package com.xenoamess.cyan_potion.laevateinn.topics;

import com.fasterxml.jackson.databind.json.JsonMapper;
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

import static org.junit.jupiter.api.Assertions.*;

class SingleTopicDrawTest {
    private static final Path RULES = Path.of("math_research_public");
    private static final String RESPONSE = """
            {"cutoff":"2025-01-01","candidates":[{
              "title":"Path parity","question":"When does a path have odd order?","field":"图论",
              "source":"https://example.org/paths","evidence":"第 2 节","overlap":"clear",
              "points":[4,4,4,4,4,4,4,4],"confidence":"中","decision":"未入选",
              "reason":"需复核","condition":"核对推广"
            }]}
            """;

    @TempDir Path profile;
    private final UUID owner = UUID.randomUUID();

    @Test void singleTargetSuggestionUsesTheHighestWeightAndPanelOrderThenPersistsTheLocalReview() throws Exception {
        var weights = new LinkedHashMap<String, Integer>();
        weights.put("几何", 1);
        weights.put("图论", 3);
        weights.put("代数", 3);
        var pool = new TopicPool(profile, RULES);
        var request = pool.request(1, "路径", List.of(), weights);
        assertTrue(request.contains("目标 1 张"));
        assertFalse(request.contains("40–60"));
        assertTrue(request.contains("\"targets\":{\"几何\":0,\"图论\":1,\"代数\":0}"));

        var batch = pool.accept(1, "路径", List.of(), weights, RESPONSE);
        assertEquals(1, batch.target());
        assertEquals(0, batch.deficit(), batch::selectionSummary);
        assertEquals("B", batch.cards().getFirst().grade());
        assertEquals(Map.of("几何", 0, "图论", 0, "代数", 0), batch.remaining());
        assertTrue(Files.isRegularFile(Path.of(batch.report())));
        var reopened = new TopicPool(profile, RULES);
        assertEquals(batch, reopened.latestReveal().orElseThrow());
        assertEquals(batch.cards(), reopened.cards());

        var repeated = reopened.accept(1, "路径", List.of(), weights, RESPONSE);
        assertEquals(1, repeated.deficit());
        assertEquals(List.of("T1 思维池已有此题，请关联原卡复评"), repeated.issues());
        assertEquals(batch.cards(), reopened.cards());
        assertEquals(List.of(batch, repeated), reopened.batches());
        assertTrue(repeated.cards().isEmpty());
        assertEquals(1, repeated.discards().size());
        assertEquals("F", repeated.discards().getFirst().badge());
        assertEquals(repeated, new TopicPool(profile, RULES).latestReveal().orElseThrow());
    }

    @Test void aSingleSearchKeepsAllEligibleFieldsEvenWhenTheirSuggestedCountsAreZero() throws Exception {
        var weights = new LinkedHashMap<String, Integer>();
        weights.put("几何", 1);
        weights.put("图论", 3);
        weights.put("代数", 3);
        weights.put("分析", 0);
        var json = new JsonMapper();
        var reply = (ObjectNode) json.readTree(RESPONSE);
        var candidates = reply.withArray("candidates");
        var template = (ObjectNode) candidates.get(0);
        for (String field : List.of("几何", "代数", "分析", "数论")) {
            candidates.add(template.deepCopy().put("title", field + "问题").put("question", field + "问题的条件")
                    .put("field", field));
        }
        var calls = new AtomicInteger();
        var pool = new TopicPool(profile, RULES);
        var draw = new TopicDraw(pool, owner, profile.resolve("shelf"), 1, "路径", weights, List::of,
                () -> true, request -> {
                    assertEquals(1, calls.incrementAndGet());
                    return reply.toString();
                });
        var result = draw.run(draw.preview(), ignored -> {});
        var batch = result.batch();
        assertEquals(1, calls.get());
        assertEquals(1, batch.target());
        assertEquals(5, batch.registered());
        assertEquals(List.of("图论", "几何", "代数"), batch.cards().stream().map(TopicPool.Card::field).toList());
        assertEquals(List.of("T4 主领域已禁用", "T5 主领域不在目标内"), batch.issues());
        assertEquals(List.of("分析", "数论"), batch.discards().stream().map(TopicPool.Card::field).toList());
        assertEquals(5, batch.faces().size());
        assertEquals(0, batch.deficit());
        assertEquals("实际收录 3 张。", result.message());
        assertEquals(draw.requestId().toString(), batch.id());
        assertTrue(draw.preview().contains("\"targets\":{\"几何\":0,\"图论\":1,\"代数\":0,\"分析\":0}"));
        assertTrue(draw.preview().contains("\"weights\":{\"几何\":1,\"图论\":3,\"代数\":3,\"分析\":0}"));
        assertFalse(draw.preview().contains("只检索 targets 中分到 1 张"));
        var reopened = new TopicPool(profile, RULES);
        assertEquals(batch, reopened.latestReveal().orElseThrow());
        assertEquals(batch.cards(), reopened.cards());
        var next = new TopicDraw(reopened, owner, profile.resolve("shelf"), 1, "路径", weights, List::of,
                () -> true, request -> fail("A preview cannot send a new request"));
        assertNotEquals(draw.requestId(), next.requestId());
        assertFalse(next.preview().contains("可能已送达"));
        assertEquals(1, calls.get());
    }

    private TopicDraw single(TopicDraw.Search search) throws IOException {
        return new TopicDraw(new TopicPool(profile, RULES), owner, profile.resolve("shelf"), 1, "路径",
                Map.of(), () -> List.of("Path parity"), () -> true, search, 1);
    }

    @Test void aDuplicateClosesTheRequestAndFreshConsentStartsAnIndependentDrawAfterRestart() throws Exception {
        var calls = new AtomicInteger();
        var draw = single(request -> {
            calls.incrementAndGet();
            return RESPONSE;
        });
        var first = draw.run(draw.preview(), ignored -> {});
        assertEquals(1, calls.get());
        assertEquals(draw.requestId().toString(), first.batch().id());
        assertEquals("实际收录 0 张。", first.message());
        assertEquals(1, first.batch().deficit());
        assertEquals(List.of("T1 与已知论文重复"), first.batch().issues());
        assertThrows(IOException.class, () -> draw.run(draw.preview(), ignored -> {}));
        assertTrue(first.batch().cards().isEmpty());
        assertEquals(1, first.batch().discards().size());
        assertEquals("F", first.batch().discards().getFirst().badge());
        assertEquals(first.batch(), new TopicPool(profile, RULES).latestReveal().orElseThrow());

        var stale = single(request -> fail("An earlier consent cannot start another search"));
        assertThrows(IOException.class, () -> stale.run(draw.preview(), ignored -> {}));
        var fresh = single(request -> {
            calls.incrementAndGet();
            return RESPONSE.replace("Path parity", "Path distances")
                    .replace("When does a path have odd order?", "Which distances occur in a path?");
        });
        assertEquals(1, calls.get());
        assertNotEquals(draw.requestId(), fresh.requestId());
        assertTrue(fresh.preview().startsWith("请求编号 " + fresh.requestId() + "\n"));
        assertTrue(fresh.preview().contains("\"requestId\":\"" + fresh.requestId() + "\""));
        assertTrue(fresh.preview().contains("目标 1 张，仅发起 1 次检索"));
        assertFalse(fresh.preview().contains("可能已送达"));
        var result = fresh.run(fresh.preview(), ignored -> {});
        assertEquals(fresh.requestId().toString(), result.batch().id());
        assertEquals("实际收录 1 张。", result.message());
        assertEquals(0, result.batch().deficit(), result::message);
        assertEquals(1, result.batch().cards().size());
        assertEquals(result.batch().id(), result.batch().cards().getFirst().batchId());
        assertTrue(result.batch().issues().isEmpty());
        var reopened = new TopicPool(profile, RULES);
        assertEquals(List.of(first.batch(), result.batch()), reopened.batches());
        assertEquals(result.batch(), reopened.latestReveal().orElseThrow());
        assertThrows(IOException.class, () -> fresh.run(fresh.preview(), ignored -> {}));

        var next = single(request -> fail("Opening a fresh preview must not submit another request"));
        assertNotEquals(fresh.requestId(), next.requestId());
        assertTrue(next.preview().startsWith("请求编号 " + next.requestId() + "\n"));
        assertFalse(next.preview().contains("可能已送达"));
        assertEquals(2, calls.get());
    }

    @Test void noCandidatesDoesNotReplayAnEarlierFCard() throws IOException {
        var first = single(request -> RESPONSE);
        var rejected = first.run(first.preview(), ignored -> {}).batch();
        assertEquals(1, rejected.discards().size());
        var empty = single(request -> """
                {"cutoff":"2025-01-01","candidates":[]}
                """);
        var batch = empty.run(empty.preview(), ignored -> {}).batch();
        assertEquals(0, batch.registered());
        assertTrue(batch.cards().isEmpty());
        assertTrue(batch.discards().isEmpty());
        assertTrue(batch.faces().isEmpty());
        var reopened = new TopicPool(profile, RULES);
        assertEquals(List.of(rejected, batch), reopened.batches());
        assertTrue(reopened.cards().isEmpty());
        assertTrue(reopened.latestReveal().isEmpty());
    }
}
