package com.xenoamess.cyan_potion.laevateinn.topics;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class SingleDrawRubricTest {
    private static final Path RULES = Path.of("math_research_public");
    private static final String CANDIDATE = """
            {"cutoff":"2026-01-01","candidates":[{
              "title":"Parity of shortest paths in a graph",
              "question":"When do all shortest paths between two vertices have the same edge labels modulo two?",
              "field":"图论","source":"https://example.org/graph-paths","evidence":"第 2 节",
              "overlap":"clear","points":[5,3,4,3,3,2,3,3],"confidence":"中","decision":"%s",
              "reason":"目前只检验了小规模图","condition":"补充一般图的证明"
            }]}
            """;

    @TempDir Path profile;

    private TopicPool.Batch draw(String decision) throws IOException {
        var calls = new AtomicInteger();
        var draw = new TopicDraw(new TopicPool(profile, RULES), UUID.randomUUID(), profile.resolve("shelf"),
                1, "图论", Map.of(), List::of, () -> true, request -> {
                    assertEquals(1, calls.incrementAndGet());
                    assertTrue(request.contains("优先审议仅限 A，条件预研仅限 A 或 B"));
                    assertTrue(request.contains("C 档的有限预研也填未入选"));
                    return CANDIDATE.formatted(decision);
                }, 1);
        var result = draw.run(draw.preview(), ignored -> { });
        assertEquals(1, calls.get(), result::message);
        assertEquals(1, result.batch().target());
        assertEquals(1, result.batch().registered(), result::message);
        return result.batch();
    }

    @Test void onePlaceReviewsEveryReportedCandidateWithoutPromotingAnUncertainOne() throws IOException {
        var pool = new TopicPool(profile, RULES);
        var request = pool.request(1, "图论", List.of());
        assertTrue(request.contains("本次检索内用原题、别名和等价表述核对后续工作"));
        assertTrue(request.contains("不能用已知重复题凑足 count"));
        assertTrue(request.contains("逐项列入 candidates"));
        assertTrue(request.contains("实查范围内未发现主问已有解填 clear，进入八维评分"));
        var response = new JsonMapper().readTree(CANDIDATE.formatted("未入选"));
        var candidates = (ArrayNode) response.get("candidates");
        var uncertain = ((ObjectNode) candidates.get(0)).deepCopy()
                .put("title", "Cycles in a graph").put("question", "Which graphs have no odd cycle?")
                .put("overlap", "uncertain");
        candidates.insert(0, uncertain);
        var batch = pool.accept(1, "图论", List.of(), response.toString());
        assertEquals(2, batch.registered());
        assertEquals(List.of("T1 与前作的重合情况待核"), batch.issues());
        assertEquals(0, batch.deficit());
        assertEquals(1, batch.cards().size());
        assertEquals("Parity of shortest paths in a graph", batch.cards().getFirst().title());
        assertEquals(1, batch.discards().size());
        assertEquals("Cycles in a graph", batch.discards().getFirst().title());
        assertEquals("待核", batch.discards().getFirst().badge());
        assertEquals(0, batch.rejectedCount());
        assertEquals(1, batch.pendingCount());
        assertEquals(batch.cards(), pool.cards());
        assertEquals(batch, new TopicPool(profile, RULES).latestReveal().orElseThrow());
    }

    @Test void conditionalResearchCannotPromoteAGradeCProposal() throws IOException {
        var batch = draw("条件预研");
        assertEquals(List.of("T1 的处置 条件预研 与 C 档不符"), batch.issues());
        assertEquals(1, batch.deficit());
        assertTrue(batch.cards().isEmpty());
        var reopened = new TopicPool(profile, RULES);
        assertTrue(reopened.cards().isEmpty());
        assertEquals(1, batch.discards().size());
        assertEquals("F", batch.discards().getFirst().badge());
        assertEquals(batch.discards(), batch.faces());
        assertEquals(batch, reopened.latestReveal().orElseThrow());
    }

    @Test void theSameScoresWithTheCorrectDecisionKeepTheLocalGrade() throws IOException {
        var batch = draw("未入选");
        assertTrue(batch.issues().isEmpty(), batch::selectionSummary);
        assertTrue(batch.discards().isEmpty());
        assertEquals(0, batch.deficit());
        var card = batch.cards().getFirst();
        assertEquals("C", card.grade());
        assertTrue(card.reason().contains("总分 68 / 100"), card::reason);
        assertTrue(card.reason().contains("处置 未入选"), card::reason);
        assertEquals(batch, new TopicPool(profile, RULES).latestReveal().orElseThrow());
    }
}
