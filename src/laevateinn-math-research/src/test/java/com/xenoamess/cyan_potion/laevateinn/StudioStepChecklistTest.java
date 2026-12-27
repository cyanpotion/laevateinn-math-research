package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.workflow.LegacySkip;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Check;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Receipt;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class StudioStepChecklistTest {
    private static final String PRIVATE = "private-manuscript";

    private static StepReport complete(int step, String round) {
        var receipts = StepReport.required(step).stream().map(check ->
                new Receipt(check, PRIVATE, PRIVATE + check + round, "file-" + check + round)).toList();
        String done = switch (step) {
            case 4 -> "本版全文所有数学结论均已完成形式化证明。";
            case 6 -> "本版全篇参考文献及引用均已核验完成，无遗留问题。";
            default -> "已完成。";
        };
        return new StepReport(PRIVATE, done, StepReport.Meaning.COMPLETE, done, List.of(), receipts);
    }

    private static ResearchRun settle(ResearchRun run, StepReport report) {
        var pending = run.dispatch(PRIVATE, PRIVATE);
        return pending.finish(pending.pending().id(), report);
    }

    @Test void importedRunDoesNotGrantCreditAndAlwaysShowsCurrentMaterialRequirements() {
        assertTrue(StudioStepChecklist.report(null).contains("无法判断"));
        String report = StudioStepChecklist.report(ResearchRun.start(PRIVATE, 4));
        for (int step = 0; step <= 7; step++) {
            assertTrue(report.contains("第 " + step + " 步"));
            for (var check : StepReport.required(step)) assertTrue(report.contains(check.description()));
        }
        assertTrue(report.contains("同刊估计达标或主线收束依据与风险"));
        assertTrue(report.contains("同一规范下两次独立审稿"));
        assertTrue(report.contains("初核与盲核的会话和表格各自独立"));
        assertTrue(report.contains("选题  ·  抽题批次另记"));
        assertTrue(report.contains("选刊  ·  无本目标验收记录"));
        assertTrue(report.contains("本机形式化  ·  当前步骤"));
        assertFalse(report.contains("已验收"));
        assertFalse(report.contains(PRIVATE));
    }

    @Test void deferredShelfNeverCertifiesOldReferencesEvenAfterAnExplicitLessonSkip() {
        var ready = settle(ResearchRun.start(PRIVATE, 6, 1), complete(6, "audit"));
        var held = settle(ready, complete(7, "lesson")).deferForAudit();
        assertTrue(held.canReaudit());
        assertTrue(held.auditNeedsRecheck());
        assertTrue(StudioReview.template(held).contains("引用待重核"));
        assertTrue(StudioDecisions.decisionMessage(held).contains("未上架"));
        assertTrue(StudioReview.guidance(held).getFirst().contains("重核引用"));
        var shelf = held.skip();
        assertTrue(StudioStepChecklist.report(shelf).contains("引用待重核"));
        assertTrue(StudioTimeline.report(shelf).contains("仍适用，待重核"));
        assertFalse(StudioTimeline.report(shelf).contains("同版已记录初核与独立盲核"));
        assertFalse(StudioTimeline.report(shelf).contains(PRIVATE));
        assertFalse(held.reaudit().auditNeedsRecheck());
        assertFalse(settle(held.extend(), complete(7, "again")).auditNeedsRecheck());
    }

    @Test void batchAndLastStepSkipShowTheirRealDestinationWithoutVerification() {
        for (int step : new int[]{0, 7}) {
            var limit = settle(ResearchRun.start(PRIVATE, step, 1), StepReport.unverified(PRIVATE, PRIVATE));
            String before = StudioStepChecklist.report(limit);
            assertTrue(before.contains("已达本组上限"));
            assertTrue(before.contains("当前待核 " + limit.gaps().size() + " 项"));
            assertTrue(before.contains("缺少核验"));
            String after = StudioStepChecklist.report(limit.skip());
            assertTrue(after.contains("人工跳过，未核实"));
            assertTrue(after.contains(step == 0 ? "已入思维池" : "已上架"));
            assertFalse(after.contains("已验收"));
            assertFalse(after.contains(PRIVATE));
        }
    }

    @Test void onlyALocalLessonBlockMarksTheAuditStaleUntilReauditOrSuccess() {
        var ready = settle(ResearchRun.start(PRIVATE, 6, 1), complete(6, "audit"));
        var gaps = List.of(ResearchRun.LESSON_AUDIT_GAP, "其他缺口");
        var modelOnly = settle(ready, new StepReport(PRIVATE, PRIVATE, StepReport.Meaning.BLOCKED, PRIVATE,
                gaps, List.of(), 1));
        assertFalse(modelOnly.skip().auditNeedsRecheck());
        var blocked = settle(ready, new StepReport(PRIVATE, PRIVATE, StepReport.Meaning.BLOCKED, PRIVATE,
                gaps, List.of(), 2));
        var form = StudioReview.template(blocked);
        assertTrue(form.contains("重核引用"));
        assertTrue(StudioStepChecklist.report(blocked).contains("引用待重核"));
        var skipped = StudioReview.apply(blocked, form.replaceFirst("选择=", "选择=跳过"));
        assertTrue(StudioStepChecklist.report(skipped).contains("引用待重核"));
        assertTrue(StudioTimeline.report(skipped).contains("仍适用，待重核"));
        assertFalse(StudioTimeline.report(skipped).contains("同版已记录初核与独立盲核"));
        var again = StudioReview.apply(blocked, form.replaceFirst("选择=", "选择=重核引用"));
        assertEquals(6, again.step());
        assertFalse(again.auditNeedsRecheck());
        assertFalse(settle(blocked.extend(), complete(7, "again")).auditNeedsRecheck());
    }

    @Test void independentRoundsAreNeededAndAnInterveningInstructionCancelsAHeldPass() {
        var first = settle(ResearchRun.start(PRIVATE, 5), complete(5, "first"));
        assertFalse(StudioStepChecklist.report(first).contains("已验收"));
        var pending = first.dispatch(PRIVATE, PRIVATE);
        var held = pending.pause().finish(pending.pending().id(), complete(5, "second"));
        assertTrue(StudioStepChecklist.report(held).contains("已暂停，当时已验收，恢复后推进"));
        assertTrue(StudioStepChecklist.report(held.resume()).contains("审计与修稿  ·  当时已验收"));
        assertFalse(StudioStepChecklist.report(held.instruct(PRIVATE, PRIVATE).resume()).contains("已验收"));
    }

    @Test void aDerivativeStartsWithNoInheritedSkipOrPass() {
        var reviewed = settle(ResearchRun.start(PRIVATE, 1, 1), complete(1, ""));
        var run = settle(reviewed, StepReport.unverified(PRIVATE, PRIVATE)).skip();
        var overlap = new StepReport(PRIVATE, PRIVATE, StepReport.Meaning.COLLISION, PRIVATE, List.of(),
                List.of(new Receipt(Check.OVERLAP, PRIVATE, PRIVATE, PRIVATE)));
        var collision = settle(run, overlap);
        String before = StudioStepChecklist.report(collision);
        assertTrue(before.contains("开题与初稿  ·  当时已验收"));
        assertTrue(before.contains("选刊  ·  人工跳过，未核实"));
        assertTrue(before.contains("撞题"));
        assertFalse(before.contains(PRIVATE));
        String after = StudioStepChecklist.report(collision.derive());
        assertFalse(after.contains("人工跳过"));
        assertFalse(after.contains("已验收"));
        assertTrue(after.contains(Check.DERIVATIVE.description()));
        assertTrue(StudioStepChecklist.report(collision.abandon()).contains("已终止，未上架"));
    }

    @Test void pauseDoesNotHideAnUnresolvedRequestOrExposeFreeTextFromTheRun() {
        var run = ResearchRun.start(PRIVATE, 6).instruct(PRIVATE, PRIVATE).dispatch(PRIVATE, PRIVATE);
        var stopped = run.stop().recover();
        assertTrue(StudioStepChecklist.report(stopped).contains("已停止，送达情况未知"));
        var blocked = stopped.reject(run.pending().id(), PRIVATE);
        String report = StudioStepChecklist.report(blocked);
        assertTrue(report.contains("当前待核 1 项"));
        assertTrue(report.contains("有阻碍待处理"));
        assertFalse(report.contains(PRIVATE));
    }

    @Test void oldProofReceiptsRequireTheFullIntersectionAndRemainUnverifiedWhenSkipped() {
        String done = complete(4, "old").quote();
        var report = new StepReport(PRIVATE, done, StepReport.Meaning.COMPLETE, done, List.of(),
                List.of(new Receipt(Check.INVENTORY, PRIVATE, PRIVATE, PRIVATE),
                        new Receipt(Check.LOCAL_PROOFS, "old", PRIVATE, PRIVATE)));
        var limit = settle(ResearchRun.start(PRIVATE, 4, 1), report);
        assertTrue(StudioStepChecklist.report(limit).contains("当前待核 2 项"));
        String skipped = StudioStepChecklist.report(LegacySkip.skip(limit));
        assertTrue(skipped.contains("跳过时待核 2 项"));
        assertTrue(skipped.contains("回执版本不符  " + Check.LOCAL_PROOFS.description()));
        assertTrue(skipped.contains("同一编号两项都通过"));
        assertTrue(skipped.contains("只验本机"));
        assertFalse(skipped.contains(PRIVATE));
        String fixed = StudioStepChecklist.report(settle(limit.extend(), complete(4, "new")));
        assertTrue(fixed.contains("本机形式化  ·  当时已验收"));
        assertFalse(fixed.contains("回执版本不符"));
    }

    @Test void normalizedSessionAliasesAndMidAuditStopsExplainDifferentFailures() {
        var receipts = complete(6, "one").receipts().stream().map(receipt -> switch (receipt.check()) {
            case INITIAL -> new Receipt(Check.INITIAL, PRIVATE, "Review", "table-a");
            case BLIND -> new Receipt(Check.BLIND, PRIVATE, "Ｒe view", "table-b");
            default -> receipt;
        }).toList();
        var audit = new StepReport(PRIVATE, "已完成。盲核留到明天。", StepReport.Meaning.COMPLETE,
                "已完成", List.of(), receipts);
        String report = StudioStepChecklist.report(settle(ResearchRun.start(PRIVATE, 6), audit));
        assertTrue(report.contains("独立性未通过"));
        assertTrue(report.contains("另开只读会话"));
        assertTrue(report.contains("核验中途停下"));
        assertFalse(report.contains("已验收"));
        assertFalse(report.contains(PRIVATE));
    }

    @Test void unresolvedTextCannotImpersonateACompositeCheck() {
        var complete = complete(6, "one");
        var receipts = new java.util.ArrayList<>(complete.receipts());
        receipts.add(receipts.stream().filter(r -> r.check() == Check.METRICS).findFirst().orElseThrow());
        var report = new StepReport(PRIVATE, "已完成。", StepReport.Meaning.COMPLETE, "已完成",
                List.of("缺少核验 · " + Check.BLIND.description(), "请核对盲核会话和表格的独立性", PRIVATE), receipts);
        String text = StudioStepChecklist.report(settle(ResearchRun.start(PRIVATE, 6), report));
        assertTrue(text.contains("回执重复  " + Check.METRICS.description()));
        assertFalse(text.contains("另开只读会话"));
        assertFalse(text.contains("缺少核验"));
        assertFalse(text.contains(PRIVATE));
    }
}
