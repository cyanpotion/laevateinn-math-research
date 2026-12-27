package com.xenoamess.cyan_potion.laevateinn.topics;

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

    @Test void conditionalResearchCannotPromoteAGradeCProposal() throws IOException {
        var batch = draw("条件预研");
        assertEquals(List.of("T1 的处置 条件预研 与 C 档不符"), batch.issues());
        assertEquals(1, batch.deficit());
        assertTrue(batch.cards().isEmpty());
        var reopened = new TopicPool(profile, RULES);
        assertTrue(reopened.cards().isEmpty());
        assertTrue(reopened.latestReveal().isEmpty());
    }

    @Test void theSameScoresWithTheCorrectDecisionKeepTheLocalGrade() throws IOException {
        var batch = draw("未入选");
        assertTrue(batch.issues().isEmpty(), batch::selectionSummary);
        assertEquals(0, batch.deficit());
        var card = batch.cards().getFirst();
        assertEquals("C", card.grade());
        assertTrue(card.reason().contains("总分 68 / 100"), card::reason);
        assertTrue(card.reason().contains("处置 未入选"), card::reason);
        assertEquals(batch, new TopicPool(profile, RULES).latestReveal().orElseThrow());
    }
}
