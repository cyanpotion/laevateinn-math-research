package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.xenoamess.cyan_potion.laevateinn.orchestration.OutboundMaterial;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Check;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Receipt;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ReviewEffortTest {
    private static final String PRIVATE = "私密原文 D:\\private\\draft.tex name@example.org 密钥=secret";
    private static final String OLD = "v1-" + "a".repeat(64);
    private static final String CURRENT = "v2-" + "b".repeat(64);
    private static final String LOCATIONS = """
            [{"evidenceLine":17},{"evidenceLine":17},{"evidenceLine":17},{"evidenceLine":31},{}]
            """;

    private static Stage.Context context(ResearchRun ready) {
        var sent = ready.dispatch(CURRENT, PRIVATE, ResearchRun.CallIds.random());
        // No notebook, home or account lookup is needed to summarize an already frozen packet.
        return new Stage.Context(null, null, null, sent, 2, 70, CURRENT);
    }

    private static ProofStage.ReviewMaterial material(String locations, String execution) {
        return new ProofStage.ReviewMaterial(CURRENT, 2, 5, locations, PRIVATE, PRIVATE, execution);
    }

    private static ResearchRun settle(ResearchRun ready, String initial, String saved, List<Receipt> receipts) {
        var sent = ready.dispatch(initial, PRIVATE);
        var result = new StepReport(saved, PRIVATE, StepReport.Meaning.INCOMPLETE, PRIVATE, List.of(PRIVATE), receipts);
        return sent.finish(sent.pending().id(), saved, result);
    }

    private static ResearchRun prove(ResearchRun ready, String revision) {
        var sent = ready.dispatch(revision, PRIVATE);
        String done = "本版全文所有数学结论均已完成形式化证明。";
        var receipts = StepReport.required(4).stream().map(check -> new Receipt(check, revision, PRIVATE, PRIVATE)).toList();
        return sent.finish(sent.pending().id(), new StepReport(revision, done, StepReport.Meaning.COMPLETE,
                done, List.of(), receipts));
    }

    @Test void countsSettlementsAndOnlyPairedComparisonReceiptsWithoutExposingTheirContents() throws IOException {
        var request = ResearchRun.start(PRIVATE, 3, 6).dispatch(OLD, PRIVATE);
        var retry = request.reject(request.pending().id(), PRIVATE).recover().dispatch(OLD, PRIVATE);
        var sent = retry.interrupted(retry.pending().id(), PRIVATE).recover().dispatch(OLD, PRIVATE);
        var quarantined = sent.instruct("id", PRIVATE).finish(sent.pending().id(), StepReport.unverified(OLD, PRIVATE));
        var compare = new Receipt(Check.REVISIONS, CURRENT, PRIVATE, PRIVATE);
        var build = new Receipt(Check.BUILD, CURRENT, PRIVATE, PRIVATE);
        var changed = settle(quarantined, OLD, CURRENT, List.of(compare, build));
        var kept = settle(changed, CURRENT, CURRENT, List.of(build, compare));
        var stale = settle(kept, CURRENT, CURRENT, List.of(compare, new Receipt(Check.BUILD, OLD, PRIVATE, PRIVATE)));
        var mixed = settle(stale, CURRENT, CURRENT, List.of(compare, new Receipt(Check.BUILD, CURRENT, "other", PRIVATE)));
        var review = prove(mixed.skip(), CURRENT);
        String summary = ReviewEffort.describe(context(review), null);
        assertTrue(summary.contains("优化 6，形式化 1（本版 1）"), summary);
        assertTrue(summary.contains("受理后中断 1 轮，提案被隔离 1 轮"), summary);
        assertTrue(summary.contains("改版 1 轮，同版核对 1 轮"), summary);
        assertTrue(summary.contains("核验耗时未知"), summary);
        assertFalse(summary.contains(OLD) || summary.contains(CURRENT) || summary.contains("私密原文"));
        OutboundMaterial.check(summary, true);
    }

    @Test void aDerivedGoalStartsItsOwnCountAndEarlierReviewRoundsCannotChangeTheReport() throws IOException {
        var original = ResearchRun.start(PRIVATE, 1, 1).dispatch(OLD, PRIVATE);
        var collision = new StepReport(OLD, PRIVATE, StepReport.Meaning.COLLISION, PRIVATE, List.of(),
                List.of(new Receipt(Check.OVERLAP, OLD, PRIVATE, PRIVATE)));
        var derived = original.finish(original.pending().id(), collision).derive().dispatch(CURRENT, PRIVATE);
        var journals = derived.interrupted(derived.pending().id(), PRIVATE).recover().skip();
        var optimize = settle(journals, CURRENT, CURRENT, List.of()).skip();
        var review = prove(settle(optimize, CURRENT, CURRENT, List.of()).skip(), CURRENT);
        var references = settle(review, CURRENT, CURRENT, List.of()).skip();
        String summary = ReviewEffort.describe(context(review), null);
        assertTrue(summary.contains("开题 1，选刊 1，优化 1，形式化 1（本版 1）"), summary);
        assertTrue(summary.contains("改版次数未知"), summary);
        assertEquals(summary, ReviewEffort.describe(context(references), null));
    }

    @Test void aNewEditionKeepsEarlierProofEffortSeparateAndSharesOnlySummariesOfTheCurrentPacket() throws IOException {
        var edit = prove(ResearchRun.start(PRIVATE, 4), OLD).dispatch(OLD, PRIVATE);
        var result = new StepReport(CURRENT, PRIVATE, StepReport.Meaning.INCOMPLETE, PRIVATE,
                List.of(ResearchRun.REVISION_PROOF_GAP), List.of(), 1);
        var revised = edit.finish(edit.pending().id(), CURRENT, result);
        var review = context(prove(revised, CURRENT));
        var proof = material(LOCATIONS, """
                {"mode":"native","nativeAudit":{"commands":[
                {"elapsedMillis":0},{"elapsedMillis":19},{"elapsedMillis":4,"diagnostics":"私密原文"}]}}
                """);
        String summary = ReviewEffort.describe(review, proof);
        assertTrue(summary.contains("形式化 2（本版 1）"), summary);
        assertTrue(summary.contains("5 项目标有 4 项标注论证起始行，1 处起始行对应多个目标"), summary);
        assertTrue(summary.contains("只是复用线索") && summary.contains("Solution.lean"), summary);
        assertTrue(summary.contains("3 条命令，耗时合计 23 毫秒"), summary);
        assertTrue(summary.contains("不能直接换算成效率分"), summary);
        assertFalse(summary.contains("私密原文") || summary.contains("17") || summary.contains("31"));
        assertEquals(summary, ReviewEffort.describe(review, proof));
    }

    @Test void incompleteOrUnusableObservationsNeverTurnIntoZeroCostOrAnEfficiencyVerdict() throws IOException {
        var review = context(ResearchRun.start(PRIVATE, 5));
        for (String execution : List.of("not json", "{\"mode\":\"sandbox\"}", """
                {"mode":"native","nativeAudit":{"commands":[{"elapsedMillis":10},{}]}}
                """, """
                {"mode":"native","nativeAudit":{"commands":[{"elapsedMillis":-1}]}}
                """, """
                {"mode":"native","nativeAudit":{"commands":[{"elapsedMillis":9223372036854775807},{"elapsedMillis":1}]}}
                """)) {
            String summary = ReviewEffort.describe(review, material("[]", execution));
            assertTrue(summary.contains("缺少已结算轮次记录"), summary);
            assertTrue(summary.contains("无法统计复用线索") && summary.contains("核验耗时未知"), summary);
            assertFalse(summary.contains("毫秒") || summary.contains("私密原文"), summary);
        }
    }

    @Test void anotherEditionsPacketCannotProvideEvenAnonymousCounts() {
        var review = context(ResearchRun.start(PRIVATE, 5));
        for (var proof : List.of(new ProofStage.ReviewMaterial(OLD, 2, 5, LOCATIONS, PRIVATE, PRIVATE, PRIVATE),
                new ProofStage.ReviewMaterial(CURRENT, 1, 5, LOCATIONS, PRIVATE, PRIVATE, PRIVATE))) {
            var failure = assertThrows(IOException.class, () -> ReviewEffort.describe(review, proof));
            assertFalse(failure.getMessage().contains(PRIVATE));
        }
        var changed = new Stage.Context(null, null, null, review.run(), 2, 70, OLD);
        assertThrows(IOException.class, () -> ReviewEffort.describe(changed, null));
    }

    @Test void emptyProofFieldsAndAnAmbiguousComparisonDoNotEraseRecordedRounds() throws IOException {
        var compare = new Receipt(Check.REVISIONS, CURRENT, PRIVATE, PRIVATE);
        var build = new Receipt(Check.BUILD, CURRENT, PRIVATE, PRIVATE);
        var pending = ResearchRun.start(PRIVATE, 3, 1);
        var incomplete = settle(pending, OLD, CURRENT, List.of(compare, build, compare));
        var review = context(prove(incomplete.skip(), CURRENT));
        var text = ReviewEffort.describe(review, material(null, null));
        assertTrue(text.contains("优化 1，形式化 1") && text.contains("改版次数未知"), text);
        assertTrue(text.contains("无法统计复用线索") && text.contains("核验耗时未知"), text);
        assertFalse(text.contains("改版 0 轮"));
    }
}
