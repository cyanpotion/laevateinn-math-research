package com.xenoamess.cyan_potion.laevateinn.topics;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class SingleDrawDecisionTest {
    private static final String LOCAL = "\"localDecision\":true";
    private static final String RESPONSE = """
            {"cutoff":"2026-01-01","candidates":[{
              "title":"Labels on tree paths","question":"Which trees have a unique shortest label word?",
              "field":"图论","source":"https://example.org/trees","evidence":"第 2 节",
              "overlap":"clear","points":[%s],"confidence":"中",%s
              "reason":"核对路径标签","condition":"补充一般树的证明"
            }]}
            """;
    @TempDir Path profile;

    private TopicPool pool() throws IOException {
        return new TopicPool(profile, Path.of("math_research_public"));
    }

    private static void checkDisposition(Path reviews, String decision) throws IOException {
        var lines = Files.readAllLines(reviews);
        assertEquals(2, lines.size());
        int column = List.of(lines.getFirst().split("\t")).indexOf("处置");
        assertTrue(column >= 0);
        assertEquals("\"" + decision + "\"", lines.getLast().split("\t")[column]);
    }

    private TopicPool.Batch draw(String response) throws IOException {
        var sent = new AtomicReference<String>();
        var draw = new TopicDraw(pool(), UUID.randomUUID(), profile.resolve("shelf"), 1, "图论", Map.of(),
                List::of, () -> true, request -> {
                    assertTrue(sent.compareAndSet(null, request));
                    return response;
                }, 1);
        String preview = draw.preview();
        assertTrue(preview.contains(LOCAL + "，省略 decision"));
        assertTrue(preview.contains("两者同时出现会被拒收"));
        var result = draw.run(preview, ignored -> {});
        assertEquals(preview, sent.get());
        assertEquals(1, result.batch().registered(), result::message);
        return result.batch();
    }

    @ParameterizedTest
    @CsvSource({
            "'4,4,4,3,3,2,3,3', 条件预研, C, 69, false",
            "'4,4,4,3,3,2,3,3', 未入选,   C, 69, true",
            "'4,4,4,3,3,2,3,4', 条件预研, B, 70, true",
            "'4,4,4,3,2,4,3,3', 条件预研, C, 71, false", // Literature review falls below the B minimum.
            "'4,5,4,4,4,4,5,4', 优先审议, A, 85, true",
            "'4,5,4,4,4,4,5,4', 未入选,   A, 85, true"
    })
    void oneSlotChecksTheRecommendationAgainstTheOriginalScores(
            String points, String decision, String grade, int total, boolean accepted) throws IOException {
        var batch = draw(RESPONSE.formatted(points, "\"decision\":\"" + decision + "\","));
        if (accepted) {
            assertTrue(batch.issues().isEmpty(), batch::selectionSummary);
            assertEquals(0, batch.deficit());
            var card = batch.cards().getFirst();
            assertEquals(grade, card.grade());
            assertTrue(card.reason().contains("总分 " + total + " / 100"), card::reason);
            assertTrue(card.reason().contains("处置 " + decision), card::reason);
            assertFalse(card.reason().contains("本机按原分判定"));
        } else {
            assertEquals(List.of("T1 的处置 " + decision + " 与 " + grade + " 档不符"), batch.issues());
            assertEquals(1, batch.deficit());
            assertTrue(pool().cards().isEmpty());
        }
    }

    @ParameterizedTest
    @CsvSource({
            "'4,4,4,3,3,2,3,3', C, 未入选",
            "'4,4,4,3,2,4,3,3', C, 未入选",
            "'2,2,2,2,2,2,2,2', D, 未入选",
            "'4,4,4,3,3,2,3,4', B, 条件预研",
            "'4,5,4,4,4,4,5,4', A, 优先审议"
    })
    void delegatedDispositionUsesTheCheckedBandAndKeepsTheOriginalReply(
            String points, String grade, String decision) throws IOException {
        String reply = RESPONSE.formatted(points, LOCAL + ",\"grade\":\"A\",\"total\":100,");
        var batch = draw(reply);
        assertEquals(0, batch.deficit(), batch::selectionSummary);
        var card = batch.cards().getFirst();
        assertEquals(grade, card.grade());
        assertTrue(card.reason().contains("处置 " + decision + "（本机按原分判定）"), card::reason);
        var folder = Path.of(pool().batches().getFirst().report()).getParent();
        assertEquals(reply, Files.readString(folder.resolve("research.json")));
        assertEquals("T1\t" + grade, Files.readString(folder.resolve("bands.tsv")).strip());
        checkDisposition(folder.resolve("reviews.tsv"), decision);
        assertEquals(batch, pool().latestReveal().orElseThrow());
    }

    @ParameterizedTest @ValueSource(strings = {
            "", "\"localDecision\":false,", "\"localDecision\":null,", "\"localDecision\":\"true\",",
            LOCAL + ",\"decision\":\"条件预研\",", LOCAL + ",\"decision\":\"未入选\",",
            LOCAL + ",\"decision\":null,", "\"decision\":\"按档判定\","
    })
    void missingOrAmbiguousAuthorityNeverRewritesAnExplicitDecision(String fields) throws IOException {
        var batch = draw(RESPONSE.formatted("4,4,4,3,3,2,3,3", fields));
        assertEquals(1, batch.deficit());
        assertEquals(1, batch.issues().size());
        assertTrue(pool().cards().isEmpty());
        assertTrue(pool().batches().getFirst().report().isEmpty());
    }

    @Test void ambiguousDelegationStillHonorsTheReportedFreeze() throws IOException {
        var batch = draw(RESPONSE.formatted("5,5,5,5,5,5,5,5",
                LOCAL + ",\"decision\":\"优先审议\",\"freeze\":\"前作覆盖\","));
        assertEquals(List.of("T1 委托本机判定须填 localDecision 为 true 且省略 decision"), batch.issues());
        assertTrue(pool().cards().isEmpty());
        var failure = assertThrows(IllegalStateException.class, () -> pool().add("Labels on tree paths", "手录旧题"));
        assertTrue(failure.getMessage().contains("已冻结"));
    }

    @ParameterizedTest @ValueSource(strings = {"search_failed", "uncertain"})
    void aLiveDrawNeverScoresAnUnfinishedSearchEvenWithPerfectPoints(String overlap) throws IOException {
        var batch = draw(RESPONSE.formatted("5,5,5,5,5,5,5,5", LOCAL + ",").replace("clear", overlap));
        assertEquals(List.of("T1 检索失败，未评分"), batch.issues());
        assertEquals(0, batch.pendingCount());
        assertTrue(batch.faces().isEmpty());
        assertTrue(batch.report().isEmpty());
        assertEquals(List.of(batch), pool().batches());
        assertTrue(pool().latestReveal().isEmpty());
    }

    @ParameterizedTest
    @CsvSource({
            "clear,   duplicate, 冻结",
            "https://example.org/trees, unknown, 缺少可定位的前作链接",
            "'5,5,5,5,5,5,5,5', '5,5,5,5,null,5,5,5', 八项原分待补",
            "'5,5,5,5,5,5,5,5', '5,0,5,5,5,5,5,5', 零分冻结须提供理由",
            "'5,5,5,5,5,5,5,5', '5,5,5,5,5,5,5,0', 零分冻结须提供理由",
            "第 2 节, '', 缺少 evidence"
    })
    void delegationKeepsAllOtherAdmissionChecks(String original, String change, String reason) throws IOException {
        String reply = RESPONSE.formatted("5,5,5,5,5,5,5,5", LOCAL + ",").replace(original, change);
        var batch = draw(reply);
        assertEquals(List.of("T1 " + reason), batch.issues());
        assertTrue(pool().cards().isEmpty());
        String report = pool().batches().getFirst().report();
        if (!report.isEmpty()) {
            checkDisposition(Path.of(report).resolveSibling("reviews.tsv"), "未入选");
        }
    }
}
