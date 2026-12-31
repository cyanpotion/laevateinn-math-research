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

    @Test void customPositiveTargetsAndUnambiguousRawLevelsRetainThePinnedRubric() throws IOException {
        var pool = new TopicPool(profile, RULES);
        assertTrue(pool.request(12, "", List.of()).contains("\"count\":12"));
        assertEquals(Map.of("图论", 7, "分析", 5), TopicPool.allocate(12, Map.of("图论", 7, "分析", 5)));
        var named = row("named", "");
        named.putObject("points").put("先导证据", 2).put("数学后果", "4").put("适用范围", 3).put("形式化可行性", "４")
                .put("证明路线", 3).put("文献排查", 3).put("新增内容", 4).put("问题动机", 4);
        var mixed = row("mixed", "");
        mixed.putArray("points").add("4").add(4.0).add(" 4 ").add(3).add(3).add(2).add(3).add(4);
        var extra = named.deepCopy().put("title", "extra");
        ((ObjectNode) extra.get("points")).put("总分", 100);
        var response = response(named, mixed, row("csv", "").put("points", "4，4，4，3，3，2，3，4"),
                extra, row("fraction", "").put("points", "4,4,4,3,3,2.5,3,4"),
                row("missing", "").put("points", "4,4,4,3,3,null,3,4"),
                row("freeze", "").put("points", "4,0,4,3,3,2,3,4"));
        var batch = pool.accept(12, "", List.of(), response);
        assertEquals(List.of("named", "mixed", "csv"), batch.cards().stream().map(TopicPool.Card::title).toList());
        assertTrue(batch.cards().stream().allMatch(c -> c.grade().equals("B") && c.reason().contains("70 / 100")));
        assertEquals(List.of("T4 缺少八维原分", "T5 原分须为 0–5 的整数或 null", "T6 八项原分待补",
                "T7 零分冻结须提供理由"), batch.issues());
        assertEquals(response, Files.readString(Path.of(batch.report()).resolveSibling("research.json")));
    }

    @Test void anAmbiguousRowCannotOverwriteItsScoresOrDiscardItsNeighbors() throws IOException {
        var pool = new TopicPool(profile, RULES);
        var raw = response(row("first", "44444444"), row("bad", "55555555"),
                row("broken", "44444444"), row("last", "44444444"))
                .replace("\"title\":\"bad\"", "\"title\":\"bad\",\"points\":[0,0,0,0,0,0,0,0]")
                .replace("\"title\":\"broken\"", "\"title\":\"broken\\uD800\"");
        var batch = pool.accept(7, "", List.of(), raw);
        assertEquals(List.of("first", "last"), batch.cards().stream().map(TopicPool.Card::title).toList());
        assertEquals(List.of("T2 候选字段重复，未评分", "T3 字段无效 title"), batch.issues());
        assertEquals(raw, Files.readString(Path.of(batch.report()).resolveSibling("research.json")));
        assertThrows(IOException.class, () -> pool.accept(7, "", List.of(), raw.replace("\"cutoff\":",
                "\"cutoff\":\"2025-01-02\",\"cutoff\":")));
        assertEquals(List.of(batch), new TopicPool(profile, RULES).batches());
    }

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
    void suggestedFieldCountsAreStableEvenWhenMoreCardsQualify() throws IOException {
        var weights = new LinkedHashMap<String, Integer>();
        weights.put("图论", 1);
        weights.put("代数", 1);
        weights.put("分析", 1);
        assertEquals(Map.of("图论", 4, "代数", 3, "分析", 3), TopicPool.allocate(10, weights));
        assertThrows(IllegalArgumentException.class, () -> TopicPool.allocate(10, Map.of("图论", 0)));
        var pool = new TopicPool(profile, RULES);
        var batch = pool.accept(10, "", List.of(), Map.of("图论", 1, "分析", 9),
                response(row("one", "33333333"), row("two", "55555555")));
        assertEquals(Map.of("图论", 0, "分析", 9), batch.remaining());
        assertEquals(2, batch.cards().size());
        assertEquals(8, batch.deficit());
        assertTrue(batch.selectionSummary().contains("图论  ·  实得 2 张，建议 1 张，超过建议数 1 张"));
        assertEquals(batch, pool.batches().getFirst());
    }

    @Test
    void singleAdmitsExtraPositiveWeightTopicsOnlyAfterTheSameChecks() throws IOException {
        var pool = new TopicPool(profile, RULES);
        var batch = pool.accept(1, "数学", List.of(), Map.of("图论", 3, "分析", 1, "代数", 0), response(
                row("图", "44444444"), row("分析题", "44444444").put("field", "分析"),
                row("禁用题", "44444444").put("field", "代数"), row("其他题", "44444444").put("field", "几何"),
                row("图", "44444444"), row("来源不全", "44444444").put("source", "未知"),
                row("冻结", "44444444").put("freeze", "前作覆盖")));
        assertEquals(List.of("图", "分析题"), batch.cards().stream().map(TopicPool.Card::title).toList());
        assertEquals(List.of("T3 主领域已禁用", "T4 主领域不在目标内", "T5 与本批 T1 重复",
                "T6 缺少可定位的前作链接", "T7 冻结"), batch.issues());
        assertEquals(batch, new TopicPool(profile, RULES).latestReveal().orElseThrow());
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
    void hundredLocatesMixedExclusionsInSourceOrderAndPreservesHistoryOnReuse() throws IOException {
        var pool = new TopicPool(profile, RULES);
        var old = pool.add("old", "original question");
        var rows = new ObjectNode[100];
        for (int i = 0; i < rows.length; i++) rows[i] = row("题目 " + i, "44444444");
        rows[0].put("field", "其他");
        rows[1] = row("题目 0", "44444444");
        rows[2] = row("old", "44444444").put("previousId", old.id());
        rows[3] = row("old", "44444444").put("previousId", old.id()).put("change", "查到补遗");
        rows[9].put("overlap", "uncertain");
        rows[49].put("question", "题目 0");
        rows[93].put("decision", "优先审议");
        rows[99].remove("title");
        var batch = pool.accept(100, "", List.of(), Map.of("图论", 99, "分析", 1), response(rows));
        assertEquals(List.of("T1 主领域不在目标内", "T3 旧题复评缺少变化依据", "T10 与前作的重合情况待核",
                "T50 与本批 T2 重复", "T94 的处置 优先审议 与 B 档不符", "T100 缺少 title"), batch.issues());
        assertEquals(6, batch.deficit());
        assertEquals(94, batch.cards().size());
        assertEquals(Map.of("图论", 5, "分析", 1), batch.remaining());
        assertEquals(old.id(), batch.cards().get(1).id());
        assertEquals("original question", batch.cards().get(1).question());
        var summary = batch.selectionSummary();
        assertTrue(summary.contains("图论  ·  实得 94 张，建议 99 张"));
        assertEquals(summary, Files.readString(profile.resolve("topics").resolve(batch.id()).resolve("selection.txt")));
        pool.accept(10, "", List.of(), response(row("old", "55555555").put("previousId", old.id())
                .put("previousBatchId", batch.id()).put("change", "再核对")));
        var reopened = new TopicPool(profile, RULES);
        assertEquals("A", reopened.cards().getFirst().grade());
        assertEquals(batch, reopened.batches().getFirst());
        assertEquals("B", reopened.batches().getFirst().cards().get(1).grade());
    }

    @Test
    void zeroResultsKeepTheDeficitSeparateFromTheNumberOfRejectedCandidates() throws IOException {
        var pool = new TopicPool(profile, RULES);
        var batch = pool.accept(100, "", List.of(), response(row("empty", "4444444")));
        assertEquals(100, batch.deficit());
        assertTrue(batch.selectionSummary().contains("登记数量比目标少 99 题"));
        assertTrue(batch.selectionSummary().contains("未收录 1 题"));
        assertTrue(batch.report().isEmpty());
        assertEquals(batch.selectionSummary(), Files.readString(profile.resolve("topics").resolve(batch.id())
                .resolve("selection.txt")));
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
        assertThrows(IllegalArgumentException.class, () -> pool.request(0, "", List.of()));
        assertThrows(IllegalArgumentException.class, () -> pool.accept(10, "", List.of(), "{}"));
        assertThrows(IOException.class, () -> pool.accept(10, "", List.of(), response(row("x", "55555555"))));
        assertTrue(pool.cards().isEmpty());
        assertTrue(pool.batches().isEmpty());
    }

    @Test
    void renamedQuestionsStillBelongToTheSamePaperAcrossBatchesAndManualEntry() throws IOException {
        var pool = new TopicPool(profile, RULES);
        var original = pool.accept(10, "", List.of(), response(
                row("叶子计数", "44444444").put("question", "树上有多少叶子？"))).cards().getFirst();
        var revised = pool.accept(10, "", List.of(), response(
                row("树的叶数", "44444444").put("question", "如何界定叶数？")
                        .put("previousId", original.id()).put("previousBatchId", original.batchId())
                        .put("change", "改写题名并澄清假设"))).cards().getFirst();
        assertEquals(original.id(), revised.id());
        var reopened = new TopicPool(profile, RULES);
        reopened.trash(revised.id());
        assertThrows(IllegalStateException.class, () -> reopened.add("树上有多少叶子", "另一种表述"));
        assertThrows(IllegalStateException.class, () -> reopened.add("新题名", "树的叶数！"));
        reopened.restore(revised.id());
        reopened.markStarted(revised.id(), "p1");
        var next = reopened.accept(10, "", List.of(), response(
                row("叶子计数", "44444444"), row("换题名", "44444444").put("question", "树上有多少叶子？"),
                row("如何界定叶数", "44444444"), row("另一个问题", "44444444")));
        assertEquals(9, next.deficit());
        assertEquals(List.of("T1 重复题目已开题", "T2 重复题目已开题", "T3 重复题目已开题"), next.issues());
        assertEquals("另一个问题", next.cards().getFirst().title());
    }

    @Test
    void reappraisalChecksOriginalPaperAndPreservesAnotherCardsIdentity() throws IOException {
        var pool = new TopicPool(profile, RULES);
        var one = pool.add("匹配", "最长交错路");
        var two = pool.add("树", "叶数");
        var result = pool.accept(10, "", List.of("匹 配"), response(
                row("改名", "55555555").put("previousId", one.id()).put("change", "改写"),
                row("叶数", "55555555").put("previousId", one.id()).put("change", "更名"),
                row("树", "55555555").put("question", "匹配").put("previousId", two.id()).put("change", "改写")));
        assertEquals(10, result.deficit());
        assertEquals(List.of(one, two), pool.cards());
        assertTrue(result.issues().getFirst().contains("已知论文"));
    }

    @Test
    void aVetoFollowsTheReviewedRevisionEvenWhenBothFieldsAreRewritten() throws IOException {
        var pool = new TopicPool(profile, RULES);
        var manual = pool.add("多边形", "如何三角剖分？");
        var result = pool.accept(10, "", List.of(), response(
                row("凸多边形剖分", "55555550").put("freeze", "形式化路径缺失")
                        .put("previousId", manual.id()).put("previousBatchId", "").put("change", "限定为凸多边形"),
                row("多边形", "44444444").put("previousId", manual.id()).put("change", "更正假设")));
        assertEquals(10, result.deficit());
        var reopened = new TopicPool(profile, RULES);
        assertEquals("冻结", reopened.cards().getFirst().grade());
        assertThrows(IllegalStateException.class, () -> reopened.markStarted(manual.id(), "p1"));
        var recovery = reopened.accept(10, "", List.of(), response(
                row("多边形", "44444444").put("previousId", manual.id()).put("previousBatchId", result.id())
                        .put("change", "已核对前置引理")));
        assertEquals("B", recovery.cards().getFirst().grade());
    }

    @Test
    void cardDetailsCarryTheAuditedScoresAndFreezingReasonThroughReopening() throws IOException {
        var pool = new TopicPool(profile, RULES);
        var earlier = pool.add("路径", "旧的路径问题", "手录出处");
        var result = pool.accept(10, "", List.of(), response(
                row("树", "44445554").put("decision", "优先审议").put("grade", "D").put("total", 1),
                row("路径", "55555550").put("freeze", "约束无法形式化").put("reason", "先检查定义")));
        var reopened = new TopicPool(profile, RULES);
        var updated = reopened.cards().getFirst();
        assertEquals(earlier.id(), updated.id());
        assertEquals("手录出处", updated.source());
        assertEquals("冻结", updated.grade());
        assertTrue(updated.reason().contains("约束无法形式化"));
        assertTrue(updated.reason().contains("先检查定义"));
        assertTrue(updated.reason().contains("形式化可行性 0"));
        assertTrue(updated.reason().contains("https://example.org/test"));
        var rated = reopened.cards().getLast();
        assertEquals(result.cards().getFirst(), rated);
        assertEquals("A", rated.badge());
        assertTrue(rated.reason().contains("85 / 100"));
        assertTrue(rated.reason().contains("81 B"));
        assertTrue(rated.reason().contains("问题动机 4"));
        assertTrue(rated.reason().contains("证明路线 5"));
        assertTrue(rated.reason().contains("把握度 中"));
        assertTrue(rated.reason().contains("优先审议"));
        assertTrue(rated.reason().contains("T1"));
        assertEquals("第 2 节", rated.evidence());
    }

    @Test
    void deferredManualCardKeepsTheReviewedWordingForReuseAndLaterExclusion() throws IOException {
        var pool = new TopicPool(profile, RULES);
        var manual = pool.add("树的叶子", "最长路怎样结束？");
        var proposal = row("最长路端点", "22222222").put("question", "任意最长路的两端都是叶子吗？")
                .put("previousId", manual.id()).put("previousBatchId", "").put("change", "明确量词");
        var first = pool.accept(10, "", List.of(), response(proposal));
        var deferred = first.cards().getFirst();
        assertEquals("D", deferred.grade());
        assertEquals("X", deferred.badge());
        assertEquals(manual.title(), deferred.title());
        assertEquals(manual.question(), deferred.question());

        var reopened = new TopicPool(profile, RULES);
        reopened.trash(manual.id());
        assertThrows(IllegalStateException.class, () -> reopened.add("最长路端点！", "新描述"));
        reopened.restore(manual.id());
        assertThrows(IllegalStateException.class, () -> reopened.add("另一个名称", "任意最长路的两端都是叶子吗"));
        assertFalse(reopened.request(10, "", List.of()).contains("最长路端点"));

        var next = reopened.accept(10, "", List.of(), response(proposal
                .put("previousBatchId", first.id()).put("change", "核对端点相邻条件")));
        assertEquals(manual.id(), next.cards().getFirst().id());
        assertEquals(1, reopened.cards().size());
        var started = reopened.markStarted(manual.id(), "p1");
        assertEquals(started, reopened.markStarted(manual.id(), "p1"));
        var later = pool.accept(10, "", List.of(), response(
                row("最长路端点", "22222222"), row("新名称", "44444444").put("question", "任意最长路的两端都是叶子吗")));
        assertEquals(List.of("T1 重复题目已开题", "T2 重复题目已开题"), later.issues());
        assertEquals(10, later.deficit());
    }

    @Test
    void writtenAliasAndExplicitVetoCannotBeBypassedByRewordingOrChangingTheBadge() throws IOException {
        var pool = new TopicPool(profile, RULES);
        var manual = pool.add("手录题", "原始问题");
        var frozen = pool.accept(10, "", List.of(), response(
                row("重述甲", "55555550").put("freeze", "形式化缺口")
                        .put("previousId", manual.id()).put("previousBatchId", "").put("change", "限定对象")));
        var reopened = new TopicPool(profile, RULES);
        var bypass = reopened.accept(10, "", List.of(), response(row("重述甲", "22222222").put("change", "另有进展")));
        assertEquals(10, bypass.deficit());
        var blocked = reopened.accept(10, "", List.of("重述甲"), response(
                row("重述乙", "22222222").put("previousId", manual.id()).put("previousBatchId", frozen.id())
                        .put("change", "改换表述")));
        assertEquals(List.of("T1 原卡与已知论文重复"), blocked.issues());
        assertEquals(1, reopened.cards().size());
        assertEquals("冻结", reopened.cards().getFirst().grade());
    }

    @Test
    void profilesWithoutAliasesRemainReadableAndOrphanedAliasesDoNotSilentlyDisappear() throws IOException {
        var pool = new TopicPool(profile, RULES);
        var card = pool.add("题名", "问题");
        var file = profile.resolve("topics/pool.json");
        ObjectNode legacy = (ObjectNode) JSON.readTree(Files.readString(file));
        legacy.remove("aliases");
        Files.writeString(file, legacy.toString());
        assertEquals(List.of(card), new TopicPool(profile, RULES).cards());
        legacy.putObject("aliases").putArray("missing-card").add("原题");
        Files.writeString(file, legacy.toString());
        assertThrows(IOException.class, () -> pool.add("另一题", "另一问题"));
        assertEquals(legacy.toString(), Files.readString(file));
    }

    @Test
    void conflictingInitialScoresKeepTheMoreConservativeRowsEvidenceInEitherOrder() throws IOException {
        var high = row("同题", "45544444").put("decision", "优先审议").put("reason", "建议优先");
        var low = row("同题", "43544444").put("decision", "条件预研").put("reason", "排除更强归约");
        for (var order : List.of(response(high, low), response(low, high))) {
            Path home = Files.createTempDirectory(profile, "order");
            var batch = new TopicPool(home, RULES).accept(10, "", List.of(), order);
            assertEquals(2, batch.registered());
            assertEquals(1, batch.cards().size());
            assertEquals(1, batch.issues().size());
            var kept = batch.cards().getFirst();
            assertEquals("B", kept.grade());
            for (String text : List.of("本轮初评", "待独立复核", "新增内容相差 2 级", "总分相差 8 分",
                    "跨档", "80 / 100", "条件预研", "排除更强归约")) {
                assertTrue(kept.reason().contains(text), kept.reason());
            }
            var folder = Path.of(batch.report()).getParent();
            assertEquals(order, Files.readString(folder.resolve("research.json")));
            assertTrue(Files.readString(folder.resolve("selection.txt")).contains("回查原文"));
            assertTrue(Files.readString(folder.resolve("reviews.tsv")).contains("建议优先"));
            assertEquals(batch, new TopicPool(home, RULES).latestReveal().orElseThrow());
        }
    }

    @Test
    void anAliasCannotHideALowerGradeOrMergeUnrelatedQuestions() throws IOException {
        var high = row("同标题", "45544444").put("question", "甲问题");
        var bridge = row("同标题", "44444444").put("question", "乙问题");
        var low = row("另标题", "33333333").put("question", "乙问题");
        var unrelated = row("独立题目", "44444444");
        for (var order : List.of(response(high, unrelated, bridge, low),
                response(low, unrelated, bridge, high), response(bridge, unrelated, high, low))) {
            Path home = Files.createTempDirectory(profile, "aliases");
            var batch = new TopicPool(home, RULES).accept(10, "", List.of(), order);
            assertEquals(List.of("乙问题", "独立题目?", "甲问题"),
                    batch.cards().stream().map(TopicPool.Card::question).toList());
            assertEquals(List.of("C", "B", "A"), batch.cards().stream().map(TopicPool.Card::grade).toList());
            assertEquals(1, batch.issues().size());
            assertTrue(batch.cards().getFirst().reason().contains("跨档"));
        }
    }

    @Test
    void anyOneThresholdRequiresRecheckingWithoutTreatingRepeatsAsIndependentReviews() throws IOException {
        var pool = new TopicPool(profile, RULES);
        var first = row("相同", "44444444").put("reviewer", "self-declared").put("verified", true);
        var batch = pool.accept(10, "", List.of(), response(
                row("单项", "44444453"), row("单项", "44444435"),
                row("总分", "44444444"), row("总分", "34443334"),
                row("档位", "44445554"), row("档位", "44444555"),
                first, first.deepCopy().put("reviewer", "different"),
                row("冻结", "55555555"), row("冻结", "50555555").put("freeze", "前作已覆盖")));
        assertEquals(4, batch.cards().size());
        assertTrue(batch.cards().get(0).reason().contains("证明路线相差 2 级"));
        assertFalse(batch.cards().get(0).reason().contains("总分相差"));
        assertTrue(batch.cards().get(1).reason().contains("总分相差 8 分"));
        assertFalse(batch.cards().get(1).reason().contains("跨档"));
        assertTrue(batch.cards().get(2).reason().contains("跨档"));
        assertFalse(batch.cards().get(2).reason().contains("总分相差"));
        assertEquals("T8 与本批 T7 重复", batch.issues().get(3));
        assertTrue(batch.issues().get(4).contains("冻结意见不一致"));
        assertFalse(batch.cards().get(3).reason().contains("同轮初评"));
        assertTrue(batch.cards().stream().allMatch(c -> c.reason().contains("待独立复核")));
        assertThrows(IllegalStateException.class, () -> pool.add("冻结", "另一种说法"));
    }

    @Test
    void invalidAndStaleRowsDoNotDowngradeAnEligibleReappraisalOrExcludeAnotherCard() throws IOException {
        var pool = new TopicPool(profile, RULES);
        var card = pool.add("手录问题", "原问题", "手录来源");
        var current = row("新表述", "45544444").put("previousId", card.id())
                .put("previousBatchId", "").put("change", "条件已明确").put("evidence", "最新依据");
        var lower = row("新表述", "43544444").put("previousId", card.id())
                .put("previousBatchId", "").put("change", "有补充");
        var batch = pool.accept(10, "", List.of(), Map.of("图论", 1, "其他", 9), response(
                lower.deepCopy().put("field", "未知"), lower.deepCopy().put("previousBatchId", "old"),
                lower.deepCopy().put("source", "未知"), current, row("其他图", "44444444")));
        assertEquals(2, batch.cards().size());
        var kept = batch.cards().getFirst();
        assertEquals(card.id(), kept.id());
        assertEquals("A", kept.grade());
        assertEquals("最新依据", kept.evidence());
        assertEquals("手录来源", kept.source());
        assertTrue(kept.reason().contains("待独立复核"));
        assertFalse(kept.reason().contains("跨档"));
        assertEquals("其他图", batch.cards().getLast().title());
        assertEquals(List.of("T1 主领域不在目标内", "T2 原卡已更新，请按最新记录重新复评",
                "T3 缺少可定位的前作链接"), batch.issues());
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
