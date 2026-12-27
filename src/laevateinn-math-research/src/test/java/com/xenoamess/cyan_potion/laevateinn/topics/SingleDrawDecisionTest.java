package com.xenoamess.cyan_potion.laevateinn.topics;

import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class SingleDrawDecisionTest {
    @TempDir Path profile;

    @ParameterizedTest
    @CsvSource({
            "'4,4,4,3,3,2,3,3', 条件预研, C, 69, false",
            "'4,4,4,3,3,2,3,3', 未入选,   C, 69, true",
            "'4,4,4,3,3,2,3,4', 条件预研, B, 70, true",
            "'4,4,4,3,2,4,3,3', 条件预研, C, 71, false", // Literature review falls below the B minimum.
            "'4,5,4,4,4,4,5,4', 优先审议, A, 85, true"
    })
    void oneSlotChecksTheRecommendationAgainstTheOriginalScores(
            String points, String decision, String grade, int total, boolean accepted) throws IOException {
        var pool = new TopicPool(profile, Path.of("math_research_public"));
        var sent = new AtomicReference<String>();
        var draw = new TopicDraw(pool, UUID.randomUUID(), profile.resolve("shelf"), 1, "图论", Map.of(),
                List::of, () -> true, request -> {
                    assertTrue(sent.compareAndSet(null, request));
                    return """
                            {"cutoff":"2026-01-01","candidates":[{
                              "title":"Labels on tree paths","question":"Which trees have a unique shortest label word?",
                              "field":"图论","source":"https://example.org/trees","evidence":"第 2 节",
                              "overlap":"clear","points":[%s],"confidence":"中","decision":"%s",
                              "reason":"核对路径标签","condition":"补充一般树的证明"
                            }]}
                            """.formatted(points, decision);
                }, 1);
        String preview = draw.preview();
        assertTrue(preview.contains("填“未入选”的候选也要登记"));
        assertTrue(preview.contains("V≥50 且 V+E≥70"));
        assertTrue(preview.contains("V≥56 且 V+E≥85"));
        assertTrue(preview.contains("总分只有 69，decision 必填“未入选”"));
        var result = draw.run(preview, ignored -> {});
        assertEquals(preview, sent.get());
        var batch = result.batch();
        assertEquals(1, batch.registered(), result::message);
        if (accepted) {
            assertTrue(batch.issues().isEmpty(), batch::selectionSummary);
            assertEquals(0, batch.deficit());
            var card = batch.cards().getFirst();
            assertEquals(grade, card.grade());
            assertTrue(card.reason().contains("总分 " + total + " / 100"), card::reason);
            assertTrue(card.reason().contains("处置 " + decision), card::reason);
        } else {
            assertEquals(List.of("T1 的处置 " + decision + " 与 " + grade + " 档不符"), batch.issues());
            assertEquals(1, batch.deficit());
            assertTrue(pool.cards().isEmpty());
        }
    }
}
