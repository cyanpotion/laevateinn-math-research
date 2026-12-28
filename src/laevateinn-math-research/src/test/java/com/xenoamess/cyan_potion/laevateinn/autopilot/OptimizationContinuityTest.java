package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.autopilot.JournalStage.FirstChoice;
import com.xenoamess.cyan_potion.laevateinn.autopilot.OptimizeStageProposal.Comparison;
import com.xenoamess.cyan_potion.laevateinn.autopilot.OptimizeStageProposal.Estimate;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.io.IOException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;

import static com.xenoamess.cyan_potion.laevateinn.autopilot.OptimizeStage.acceptsPrevious;
import static org.junit.jupiter.api.Assertions.*;

final class OptimizationContinuityTest {
    private static final JsonMapper JSON = new JsonMapper();
    private static final String DEFAULT_BASIS = "本机没有有效的本稿估计依据";
    private static final String DEFAULT_UNCERTAINTY = "无法估计";
    private static final String BASIS = "同刊只披露了全刊的录用率";
    private static final String REASON = "缺乏可供比较的同刊样本";

    private static FirstChoice legacy(String revision) {
        return new FirstChoice("Example 1", "regular", "三区", -1, -1,
                DEFAULT_BASIS, DEFAULT_UNCERTAINTY, revision);
    }

    @Test void onlyTheExactLegacyFallbackCanRegainAnExplanation() {
        var old = legacy("v1");
        var restored = new FirstChoice("Example 1", "regular", "三区", -1, -1, BASIS, REASON, "v1");
        assertTrue(acceptsPrevious(old, restored, null));
        assertFalse(acceptsPrevious(restored, old, null));
        assertFalse(acceptsPrevious(null, restored, null));
        assertFalse(acceptsPrevious(old, null, null));
        assertTrue(acceptsPrevious(null, null, null));
        for (var changed : List.of(
                new FirstChoice("Example 1", "regular", "三区", -1, -1, DEFAULT_BASIS, REASON, "v1"),
                new FirstChoice("Example 1", "regular", "三区", -1, -1, BASIS, DEFAULT_UNCERTAINTY, "v1"),
                new FirstChoice("Example 1", "regular", "三区", -1, -1, "另有公开说明", "研究样本不足", "v1"))) {
            assertFalse(acceptsPrevious(changed, restored, null));
        }
    }

    @Test void changingAnyPartOfTheOriginalTargetRequiresANewComparison() {
        var old = legacy("v1");
        for (var current : List.of(
                new FirstChoice("Example 2", "regular", "三区", -1, -1, BASIS, REASON, "v1"),
                new FirstChoice("Example 1", "open", "三区", -1, -1, BASIS, REASON, "v1"),
                new FirstChoice("Example 1", "regular", "二区", -1, -1, BASIS, REASON, "v1"),
                new FirstChoice("Example 1", "regular", "三区", -1, -1, BASIS, REASON, "v2"))) {
            assertFalse(acceptsPrevious(old, current, null));
        }
    }

    @Test void neitherTheSelectionNorTheComparisonCanCarryNumbersAcrossTheException() {
        var old = legacy("v1");
        var restored = new FirstChoice("Example 1", "regular", "三区", -1, -1, BASIS, REASON, "v1");
        var estimate = new Estimate(25, 39, "同刊相似论文", "样本较少");
        assertFalse(acceptsPrevious(old, restored, estimate));
        var quantified = new FirstChoice("Example 1", "regular", "三区", 21, 39, "同类论文", "少量样本", "v1");
        assertTrue(acceptsPrevious(quantified, quantified, estimate));
        assertFalse(acceptsPrevious(old, quantified, null));
        assertFalse(acceptsPrevious(quantified, restored, null));
        for (var low : List.of(-1, 0)) {
            int high = low == -1 ? 0 : -1;
            assertFalse(acceptsPrevious(old, new FirstChoice("Example 1", "regular", "三区",
                    low, high, BASIS, REASON, "v1"), null));
            assertFalse(acceptsPrevious(new FirstChoice("Example 1", "regular", "三区",
                    low, high, DEFAULT_BASIS, DEFAULT_UNCERTAINTY, "v1"), restored, null));
        }
    }

    @Test void retryUsesTheVerifiedLegacyComparisonButRejectsChangedBytes(@TempDir Path profile) throws Exception {
        retry(profile, null);
    }

    private enum Mismatch { ROUND, RULES, DUPLICATE, SOURCES }

    @ParameterizedTest
    @EnumSource(Mismatch.class)
    void historyAndContinuationRequireTheSameBoundComparison(Mismatch mismatch, @TempDir Path profile) throws Exception {
        retry(profile, mismatch);
    }

    private static void retry(Path profile, Mismatch mismatch) throws Exception {
        var home = Path.of(".");
        var book = new Notebook(home, profile, profile.resolve("collection"));
        var id = book.start(book.topics().add("Finite trees", "Is a path unique?").id(), "stable").id();
        String before = "Two distinct simple paths would form a cycle.";
        String after = "The segments between the first divergence and reunion form a cycle.";
        book.store().saveDraft(id, before, null);
        var original = Stage.revisionOf(book, id);
        var rules = book.rules().snapshot(2, RuleLoader.Role.COORDINATOR).digest();
        var survey = book.saveRun(id, ResearchRun.start(id, 2).dispatch(original, rules));
        var data = JournalStageTest.sample();
        ((ObjectNode) data.at("/routes/0")).put("本稿录用区间", "无法估计").put("不确定性", REASON);
        var evidence = new JournalStage().apply(new Stage.Context(book, home, profile, survey, 1, 70, original),
                new Stage.Answer(data, "synthetic-survey", true), null);
        assertTrue(evidence.gaps().isEmpty(), evidence.gaps().toString());
        var ready = survey.finish(survey.pending().id(), new StepReport(original, "选刊完成",
                StepReport.Meaning.COMPLETE, "选刊完成", List.of(), evidence.receipts()));
        assertEquals(3, ready.step());
        var optimization = book.rules().snapshot(3, RuleLoader.Role.COORDINATOR).digest();
        var pending = book.saveRun(id, ready.dispatch(original, optimization));

        // Older builds could archive the default explanation while working from a relocated profile.
        book.store().saveDraft(id, after, null);
        var revised = Stage.revisionOf(book, id);
        var comparison = new Comparison("简单路径是否唯一", "Simple paths in trees are unique.", after,
                "暂缓无限图情形", "需解释路径重叠", before, after, "明确首次分歧的位置",
                "可比样本不足，无法估计", null, "continue", null);
        var report = JSON.createObjectNode().put("fromRevision", original).put("revision", revised)
                .put("attempt", pending.pending().id()).put("rulesVersion", pending.pending().rulesVersion())
                .put("targetPercent", 70).putNull("priorEstimate");
        report.set("firstChoice", JSON.valueToTree(legacy(original)));
        report.set("comparison", JSON.valueToTree(comparison));
        if (mismatch == Mismatch.RULES) report.put("rulesVersion", "other-rules");
        if (mismatch == Mismatch.SOURCES) report.put("searchDigest", "0".repeat(64));
        var bytes = JSON.writeValueAsBytes(report);
        int round = pending.history().size() + (mismatch == Mismatch.ROUND ? 1 : 0);
        var location = "research/optimization/round-" + round + ".json";
        book.store().saveEvidence(id, location, bytes);
        if (mismatch == Mismatch.SOURCES) {
            book.store().saveEvidence(id, location.replace(".json", "-sources.md"), new byte[] { 1 });
        }
        var hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        var receipt = new StepReport.Receipt(StepReport.Check.REVISIONS, revised, "optimization-" + hash, location);
        var receipts = mismatch == Mismatch.DUPLICATE ? List.of(receipt, receipt) : List.of(receipt);
        var retry = book.saveRun(id, pending.finish(pending.pending().id(), revised, new StepReport(revised,
                "需要复核", StepReport.Meaning.INCOMPLETE, "需要复核", List.of("复核主线"), receipts)));
        assertEquals(ResearchRun.Action.RETRY, retry.history().getLast().action());
        var context = new Stage.Context(book, home, profile, retry, 2, 70, revised);
        var stage = new OptimizeStage();
        if (mismatch != null) {
            assertThrows(IOException.class, () -> stage.context(context));
            assertThrows(IOException.class, () -> OptimizeStage.searchReport(book, id, retry.history().getLast()));
            return;
        }
        assertTrue(OptimizeStage.searchReport(book, id, retry.history().getLast()).isEmpty());
        var request = JSON.readTree(stage.context(context).lines().toList().getLast());
        assertEquals(REASON, request.at("/firstChoice/uncertainty").textValue());
        assertEquals(original, request.at("/firstChoice/revision").textValue());
        assertEquals(revised, request.path("revision").textValue());
        assertEquals(report.path("comparison"), request.path("previous"));

        ((ObjectNode) report.get("comparison")).put("after", "Changed after the receipt was issued.");
        book.store().saveEvidence(id, location, JSON.writeValueAsBytes(report));
        assertThrows(IOException.class, () -> stage.context(context));
    }
}
