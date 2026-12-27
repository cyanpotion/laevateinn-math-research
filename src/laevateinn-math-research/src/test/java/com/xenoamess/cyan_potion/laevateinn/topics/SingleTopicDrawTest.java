package com.xenoamess.cyan_potion.laevateinn.topics;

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

    @Test void onePlaceUsesTheHighestWeightAndPanelOrderThenPersistsTheLocalReview() throws Exception {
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
        assertEquals(batch, reopened.latestReveal().orElseThrow());
    }

    private TopicDraw single(TopicDraw.Search search) throws IOException {
        return new TopicDraw(new TopicPool(profile, RULES), owner, profile.resolve("shelf"), 1, "路径",
                Map.of(), () -> List.of("Path parity"), () -> true, search, 1);
    }

    @Test void aDuplicateKeepsThePlaceOpenAndOnlyFreshConsentCanFillItAfterRestart() throws Exception {
        var calls = new AtomicInteger();
        var draw = single(request -> {
            calls.incrementAndGet();
            return RESPONSE;
        });
        var first = draw.run(draw.preview(), ignored -> {});
        assertEquals(1, calls.get());
        assertEquals(1, first.batch().deficit());
        assertEquals(List.of("T1 与已知论文重复"), first.batch().issues());
        assertTrue(new TopicPool(profile, RULES).latestReveal().isEmpty());

        var resume = single(request -> {
            calls.incrementAndGet();
            return RESPONSE.replace("Path parity", "Path distances")
                    .replace("When does a path have odd order?", "Which distances occur in a path?");
        });
        assertEquals(1, calls.get());
        assertTrue(resume.preview().contains("目标 1 张，已收录 0 张，缺额 1 张"));
        var result = resume.run(resume.preview(), ignored -> {});
        assertEquals(first.batch().id(), result.batch().id());
        assertEquals(0, result.batch().deficit(), result::message);
        assertEquals(1, result.batch().cards().size());
        assertEquals(first.batch().issues(), result.batch().issues());
        assertEquals(result.batch(), new TopicPool(profile, RULES).latestReveal().orElseThrow());
        assertThrows(IOException.class, () -> resume.run(resume.preview(), ignored -> {}));

        var next = single(request -> fail("Opening a fresh preview must not submit another request"));
        assertTrue(next.preview().startsWith("新批次"));
        assertEquals(2, calls.get());
    }
}
