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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TopicPoolTest {
    private static final Path RULES = Path.of("math_research_public");
    private static final JsonMapper JSON = new JsonMapper();

    @TempDir
    Path profile;

    @Test
    void manualCardsAndPaperLinksSurviveReopening() throws IOException {
        var first = new TopicPool(profile, RULES);
        var second = new TopicPool(profile, RULES);
        var card = first.add("  A 图  ", "原始换行\n  与引号 \"");
        assertEquals("X", card.badge());
        assertEquals("待评", card.grade());
        assertEquals(card, second.cards().getFirst());
        assertTrue(second.trash(card.id()).trashed());
        assertThrows(IllegalStateException.class, () -> first.add("Ａ图！", "不同描述"));
        assertThrows(IllegalStateException.class, () -> first.markStarted(card.id(), "p1"));
        assertEquals(card, first.restore(card.id()));
        var started = second.markStarted(card.id(), "p1");
        assertTrue(started.started());
        assertEquals(started, first.markStarted(card.id(), "p1"));
        assertThrows(IllegalStateException.class, () -> second.markStarted(card.id(), "p2"));
        assertThrows(IllegalStateException.class, () -> first.trash(card.id()));
        assertTrue(first.batches().isEmpty());
    }

    @Test
    void officialToolCalculatesThresholdsAndPreservesVetoesAndMissingScores() throws IOException {
        var pool = new TopicPool(profile, RULES);
        var batch = pool.accept(10, "组合数学", List.of(), response(
                row("one | \"quoted\"\tline\nmore", "44444555").put("grade", "A"),
                row("two", "44445554").put("decision", "优先审议"),
                row("three", "33443433"),
                row("four", "22222222"),
                row("five", "55555550").put("freeze", "不可形式化"),
                row("six", "?5555555")));
        assertEquals(6, batch.registered());
        assertEquals(List.of("B", "A", "C", "D"), batch.cards().stream().map(TopicPool.Card::badge).toList());
        assertEquals(6, batch.deficit());
        assertEquals(2, batch.issues().size());
        Path report = Path.of(batch.report());
        assertTrue(report.startsWith(profile));
        String markdown = Files.readString(report);
        assertTrue(markdown.contains("| five | 95 | X |"));
        assertTrue(markdown.contains("| six | — | 待补 |"));
        assertTrue(Files.readString(report.resolveSibling("reviews.tsv")).contains("不可形式化"));
        assertEquals(batch, new TopicPool(profile, RULES).batches().getFirst());
    }

    @Test
    void oldPapersTrashDuplicateRowsAndMalformedEvidenceNeverConsumeSlots() throws IOException {
        var pool = new TopicPool(profile, RULES);
        var old = pool.add("old", "old question");
        var trash = pool.add("trash", "trash question");
        pool.trash(trash.id());
        String prompt = pool.request(30, "图论", List.of("paper"));
        assertTrue(prompt.contains("图论"));
        assertTrue(prompt.contains("paper"));
        new TopicPool(profile, RULES).markStarted(old.id(), "p2");
        var batch = pool.accept(30, "图论", List.of("paper"), response(
                row("OLD", "55555555").put("previousId", old.id()).put("change", "变化"),
                row("trash", "55555555"), row("ＰＡＰＥＲ", "55555555"),
                row("bad", "54555955"), row("bad source", "55555555").put("source", "未知"),
                row("uncertain", "55555555").put("overlap", "uncertain"),
                row("kept", "44444444"), row("alias", "55555555").put("question", "kept?")));
        assertEquals(8, batch.registered());
        assertEquals(7, batch.issues().size());
        assertEquals(29, batch.deficit());
        assertEquals("kept", batch.cards().getFirst().title());
        assertEquals(3, pool.cards().size());
    }

    @Test
    void reassessmentKeepsHistoricalVersionsAndOriginalManualText() throws IOException {
        var pool = new TopicPool(profile, RULES);
        var manual = pool.add("topic", "original question", "handwritten");
        var result = pool.accept(100, "", List.of(), response(
                row("topic", "44444444").put("previousId", manual.id()).put("change", "新前作")));
        var revised = result.cards().getFirst();
        assertEquals("X", revised.badge());
        assertEquals("B", revised.grade());
        assertEquals(manual.question(), revised.question());
        assertEquals(manual.source(), revised.source());
        assertEquals(1, pool.cards().size());
        pool.trash(revised.id());
        assertFalse(pool.batches().getFirst().cards().getFirst().trashed());
    }

    @Test
    void frozenRowsCannotBeBypassedByASecondRowOrManualEntry() throws IOException {
        var pool = new TopicPool(profile, RULES);
        var manual = pool.add("prior", "manual idea");
        var batch = pool.accept(10, "", List.of(), response(
                row("prior", "55555555").put("previousId", manual.id()).put("change", "据称有变化"),
                row("PRIOR", "55555555").put("freeze", "旧稿覆盖"),
                row("other", "50555555").put("freeze", "前作覆盖")));
        assertEquals(10, batch.deficit());
        var second = new TopicPool(profile, RULES);
        assertEquals("X", second.cards().getFirst().badge());
        assertEquals("冻结", second.cards().getFirst().grade());
        assertThrows(IllegalStateException.class, () -> second.markStarted(manual.id(), "p1"));
        assertThrows(IllegalStateException.class, () -> second.add("Other", "unrelated"));
        var revision = second.accept(10, "", List.of(), response(
                row("prior", "44444444").put("previousId", manual.id()).put("change", "核实量词不同")));
        assertEquals("B", revision.cards().getFirst().grade());
    }

    @Test
    void batchQuotasAreStableAndSpareCardsCannotFillAnotherField() throws IOException {
        var weights = new LinkedHashMap<String, Integer>();
        weights.put("图论", 1);
        weights.put("代数", 1);
        weights.put("分析", 1);
        assertEquals(Map.of("图论", 4, "代数", 3, "分析", 3), TopicPool.allocate(10, weights));
        assertThrows(IllegalArgumentException.class, () -> TopicPool.allocate(30, Map.of("图论", 0)));
        var pool = new TopicPool(profile, RULES);
        var batch = pool.accept(10, "", List.of(), Map.of("图论", 1, "分析", 9),
                response(row("one", "33333333"), row("two", "55555555")));
        assertEquals(Map.of("图论", 0, "分析", 9), batch.remaining());
        assertEquals(9, batch.deficit());
        assertEquals(batch, pool.batches().getFirst());
    }

    @Test
    void incompatibleDecisionRejectsOnlyThatProposalAndKeepsItsOriginalEvidence() throws IOException {
        var pool = new TopicPool(profile, RULES);
        var candidates = new ObjectNode[100];
        for (int i = 0; i < candidates.length; i++) {
            candidates[i] = row("题目 " + i, "44444444").put("decision", "条件预研");
        }
        candidates[99].put("decision", "优先审议").put("evidence", "第 3 节\n待另核\t原始依据");
        String json = response(candidates);
        var batch = pool.accept(100, "", List.of(), json);
        assertEquals(100, batch.registered());
        assertEquals(99, batch.cards().size());
        assertEquals(1, batch.deficit());
        assertEquals(List.of("T100 的处置 优先审议 与 B 档不符"), batch.issues());
        Path report = Path.of(batch.report());
        assertEquals(json, Files.readString(report.resolveSibling("research.json")));
        assertTrue(Files.readString(report).contains("| T99 | 题目 98 | 80 | B |"));
        assertFalse(Files.readString(report).contains("| T100 |"));
        assertEquals(batch, new TopicPool(profile, RULES).batches().getFirst());
    }

    @Test
    void rejectedRecommendationsCannotBypassFreezesOrFillMissingEvidence() throws IOException {
        var pool = new TopicPool(profile, RULES);
        var batch = pool.accept(30, "", List.of(), response(
                row("prior", "55555555").put("freeze", "前作覆盖").put("decision", "优先审议"),
                row("missing", "555?5555").put("decision", "条件预研"),
                row("low", "22222222").put("decision", "条件预研")));
        assertTrue(batch.report().isEmpty());
        assertEquals(3, batch.issues().size());
        assertEquals(30, batch.deficit());
        assertTrue(pool.cards().isEmpty());
        assertThrows(IllegalStateException.class, () -> pool.add("prior", "手录旧题"));
    }

    @Test
    void toolFailureIsNeverReportedAsARejectedRow() throws IOException {
        var review = new TopicReview(RULES, profile);
        var rows = List.of(TopicReview.parse("T1", row("x", "44444444").put("decision", "优先审议")));
        var issues = new java.util.ArrayList<String>();
        // The precheck must fail on a pre-existing output, never trust or overwrite its contents.
        Files.writeString(profile.resolve("bands.tsv"), "T1\tB\n");
        assertThrows(IOException.class, () -> review.review(rows, issues));
        assertTrue(issues.isEmpty());
        assertFalse(Files.exists(profile.resolve("topic-review.md")));
    }

    @Test
    void invalidResponsesOrEditedToolsNeverPromoteCards() throws IOException {
        var rules = profile.resolve("rules");
        Files.createDirectories(rules.resolve("analysis"));
        Files.writeString(rules.resolve("analysis/review_topics.py"), "raise AssertionError()");
        var pool = new TopicPool(profile, rules);
        assertThrows(IllegalArgumentException.class, () -> pool.request(12, "", List.of()));
        assertThrows(IllegalArgumentException.class, () -> pool.accept(10, "", List.of(), "{}"));
        assertThrows(IOException.class, () -> pool.accept(10, "", List.of(), response(row("x", "55555555"))));
        assertTrue(pool.cards().isEmpty());
        assertTrue(pool.batches().isEmpty());
    }

    private static String response(ObjectNode... candidates) {
        ObjectNode root = JSON.createObjectNode().put("cutoff", "2025-01-01");
        root.putArray("candidates").addAll(List.of(candidates));
        return root.toString();
    }

    private static ObjectNode row(String title, String points) {
        ObjectNode row = JSON.createObjectNode().put("title", title).put("question", title + "?")
                .put("field", "图论").put("source", "https://example.org/test").put("overlap", "clear")
                .put("confidence", "中").put("decision", "未入选").put("reason", "需复核")
                .put("condition", "核对推广").put("evidence", "第 2 节");
        var raw = row.putArray("points");
        for (char c : points.toCharArray()) {
            if (c == '?') {
                raw.addNull();
            } else {
                raw.add(c - '0');
            }
        }
        return row;
    }
}
