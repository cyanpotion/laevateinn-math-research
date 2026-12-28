package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot.Unavailable.Issue;
import com.xenoamess.cyan_potion.laevateinn.lesson.LessonBook;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.workflow.LegacySkip;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Check;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Receipt;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class StudioStepChecklistTest {
    private static final String PRIVATE = "private-manuscript";

    @Test void recoveredTransportRecordsAreNotCountedAsCurrentManuscriptGaps() {
        var sent = ResearchRun.start(PRIVATE, 5, 2).dispatch("v", PRIVATE);
        var stopped = sent.interrupted(sent.pending().id(), Issue.NO_SOURCE.acceptedGap());
        var pending = stopped.recover().dispatch("v", PRIVATE);
        var blocked = pending.interrupted(pending.pending().id(), Issue.INVALID_TOOL_CALL.acceptedGap());
        var text = StudioStepChecklist.report(blocked);
        assertTrue(text.contains("有阻碍待处理") && text.contains("工具调用记录异常"));
        assertFalse(text.contains("当前待核 2 项") || text.contains(Issue.NO_SOURCE.label()));
        var limit = blocked.recover();
        var fresh = limit.extend().dispatch("v", PRIVATE);
        assertTrue(StudioStepChecklist.report(limit.extend()).contains("当前步骤，等待派发"));
        for (var run : List.of(limit, limit.extend(), fresh, fresh.uncertain(fresh.pending().id()))) {
            var history = StudioStepChecklist.report(run);
            assertTrue(history.contains("上次请求的阻碍已解除"));
            assertFalse(history.contains("当前待核 2 项") || history.contains(PRIVATE)
                    || history.contains(Issue.INVALID_TOOL_CALL.label()));
        }
        var result = fresh.finish(fresh.pending().id(), StepReport.unverified("v", PRIVATE));
        var report = StudioStepChecklist.report(result);
        assertTrue(report.contains("当前待核 " + result.gaps().size() + " 项"));
        assertFalse(report.contains("上次请求的阻碍已解除"));
    }

    private static StepReport complete(int step, String round) {
        return complete(step, round, PRIVATE);
    }

    private static StepReport complete(int step, String round, String revision) {
        var receipts = StepReport.required(step).stream().map(check ->
                new Receipt(check, revision, PRIVATE + check + round, "file-" + check + round)).toList();
        String done = switch (step) {
            case 4 -> "本版全文所有数学结论均已完成形式化证明。";
            case 6 -> "本版全篇参考文献及引用均已核验完成，无遗留问题。";
            default -> "已完成。";
        };
        return new StepReport(revision, done, StepReport.Meaning.COMPLETE, done, List.of(), receipts);
    }

    private static ResearchRun settle(ResearchRun run, StepReport report) {
        var pending = run.dispatch(report.revision(), PRIVATE);
        return pending.finish(pending.pending().id(), report);
    }

    private static ResearchRun revise(ResearchRun run, boolean local) {
        var pending = run.dispatch(PRIVATE, PRIVATE);
        return revise(pending, PRIVATE + "-new", local);
    }

    private static ResearchRun revise(ResearchRun pending, String revision, boolean local) {
        var edit = new StepReport(revision, PRIVATE, StepReport.Meaning.INCOMPLETE, PRIVATE,
                List.of(PRIVATE, ResearchRun.REVISION_PROOF_GAP), List.of(), local ? 1 : 0);
        return pending.finish(pending.pending().id(), edit.revision(), edit);
    }

    private static StepReport proof(String revision) {
        return complete(4, "proof", revision).withOpinion(4, UUID.randomUUID(), "a".repeat(64));
    }

    @Test void theTimelineLinksTheLastVerifiedEditionToItsReviewEditAfterReopen(@TempDir Path home)
            throws Exception {
        var profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        var id = book.start(book.topics().add("Trees", "Count the edges.").id(), "stable", 30).id();
        book.saveDraft(id, 0, "Trees", "Consider a tree.");
        var first = LessonBook.revision(book.store(), id);
        var review = settle(ResearchRun.start(id, 4, 30), proof(first));
        var pending = review.dispatch(first, PRIVATE);
        book.saveDraft(id, 1, "Trees", "Consider a finite tree.");
        var second = LessonBook.revision(book.store(), id);
        var retry = revise(pending, second, true);
        for (int i = 0; i < 13; i++) retry = settle(retry, StepReport.unverified(second, PRIVATE));
        book.saveRun(id, retry.pause());
        var reopened = new Notebook(home, profile).run(id).orElseThrow();
        String text = StudioTimeline.report(reopened);
        String link = "第 1 版已通过第 4 步全文核验。第 5 步修稿后，第 2 版待补验。";
        assertTrue(text.contains(link) && text.indexOf(link) < text.indexOf("最近记录"));
        assertFalse(text.contains(PRIVATE) || text.contains(first) || text.contains(second));
        var verifying = reopened.resume().dispatch(second, PRIVATE);
        assertTrue(StudioTimeline.report(verifying).contains(link));

        var held = verifying.pause().finish(verifying.pending().id(), proof(second));
        assertFalse(StudioStepChecklist.report(held).contains("修稿后补验新版"));
        assertFalse(StudioTimeline.report(held).contains(link));
        var back = held.resume();
        assertEquals(5, back.step());
        var noEdit = settle(back, StepReport.unverified(second, PRIVATE));
        String resumed = StudioTimeline.report(noEdit);
        assertTrue(resumed.contains("第 2 版已通过第 4 步全文核验。当前为第 5 步审稿。"));
        assertFalse(resumed.contains(link));
    }

    @Test void aProofHistoryCaptionNeedsAnUnbrokenChainOfLocalRevisions() {
        String first = "v7-" + "7".repeat(64);
        String second = "v8-" + "8".repeat(64);
        var initial = ResearchRun.start(PRIVATE, 4);
        var review = settle(initial, proof(first));
        var request = review.dispatch(first, PRIVATE);
        var revised = revise(request, second, true);
        String caption = "第 7 版已通过第 4 步全文核验。第 5 步修稿后，第 8 版待补验。";
        assertTrue(StudioTimeline.report(revised).contains(caption));
        var lastRound = settle(ResearchRun.start(PRIVATE, 4, 1), proof(first));
        var capped = revise(lastRound.dispatch(first, PRIVATE), second, true);
        assertEquals(5, capped.step());
        assertTrue(StudioTimeline.report(capped).contains(caption));
        assertTrue(StudioTimeline.report(capped.extend()).contains(caption));
        for (var unsupported : List.of(
                revise(ResearchRun.start(PRIVATE, 5).dispatch(first, PRIVATE), second, true),
                revise(request, second, false), revise(request, "v7-" + "0".repeat(64), true),
                revise(request, PRIVATE, true), revise(review.dispatch("v7-" + "1".repeat(64), PRIVATE), second, true),
                revised.dispatch("v8-" + "9".repeat(64), PRIVATE),
                settle(initial, complete(4, "legacy", first)), settle(initial, proof(PRIVATE)))) {
            String text = StudioTimeline.report(unsupported);
            assertFalse(text.contains("已通过第 4 步全文核验") || text.contains(PRIVATE));
        }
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
        assertTrue(report.contains("审计与修稿  ·  尚未进入"));
        assertTrue(report.contains("核验参考文献  ·  尚未进入"));
        assertEquals(2, report.lines().filter(line -> line.contains(Check.MODEL_OPINION.description())).count());
        assertFalse(report.contains("已验收"));
        assertFalse(report.contains(PRIVATE));
    }

    @Test void aReviewEditShowsWhereProofWillReturnEvenAfterARejectedProof() {
        var review = ResearchRun.start(PRIVATE, 5);
        var proof = revise(review, true);
        var retry = settle(proof, StepReport.unverified(PRIVATE + "-new", PRIVATE));
        for (var run : List.of(proof, retry.pause(), retry.dispatch(PRIVATE + "-new", PRIVATE))) {
            var text = StudioStepChecklist.report(run);
            assertTrue(text.contains("第 5 步修稿后补验新版"));
            assertTrue(text.contains("审计与修稿  ·  已修稿，第 4 步后重新审阅新版"));
            assertTrue(text.contains("核验参考文献  ·  尚未进入"));
            assertFalse(text.contains(PRIVATE));
        }
        var back = settle(retry, complete(4, "proof", PRIVATE + "-new"));
        var restored = StudioStepChecklist.report(back);
        assertTrue(restored.contains("本机形式化  ·  当时已验收"));
        assertTrue(restored.contains("审计与修稿  ·  当前步骤"));
        assertFalse(restored.contains("补验新版"));
    }

    @Test void anAuditEditKeepsEarlierReviewCreditOnItsOriginalEdition() {
        var first = settle(ResearchRun.start(PRIVATE, 5), complete(5, "first"));
        var audit = settle(first, complete(5, "second"));
        var proof = revise(audit, true);
        var text = StudioStepChecklist.report(proof);
        assertTrue(text.contains("第 6 步修稿后补验新版"));
        assertTrue(text.contains("审计与修稿  ·  旧版已验收，新版待第 6 步补审"));
        assertTrue(text.contains("核验参考文献  ·  已修稿，第 4 步后重新核验引用"));
        assertFalse(text.contains(PRIVATE));
        var back = settle(proof, complete(4, "proof", PRIVATE + "-new"));
        assertTrue(StudioStepChecklist.report(back).contains("核验参考文献  ·  当前步骤"));
    }

    @Test void aRealEditAtTheLimitKeepsProofDueEvenWhenReviewIsSkipped() {
        var review = ResearchRun.start(PRIVATE, 5, 1);
        var capped = revise(review, true);
        var waiting = StudioStepChecklist.report(capped);
        assertTrue(waiting.contains("本机形式化  ·  新版待补验"));
        assertTrue(waiting.contains("审计与修稿  ·  已达本组上限"));
        var skipped = StudioStepChecklist.report(capped.skip());
        assertTrue(skipped.contains("审计与修稿  ·  人工跳过，未核实"));
        assertTrue(skipped.contains("核验参考文献  ·  新版证明通过后进入"));
        assertFalse(skipped.contains("重新审阅新版"));
        assertFalse(skipped.contains(PRIVATE));
        var quoted = StudioStepChecklist.report(revise(review, false));
        assertTrue(quoted.contains("本机形式化  ·  无本目标验收记录"));
        assertFalse(quoted.contains("新版待补验"));
    }

    @Test void aRevisionAtTheCustomReviewLimitKeepsTheProofAndReviewGroupsSeparate() {
        var missing = StepReport.unverified(PRIVATE, PRIVATE);
        var proof = settle(ResearchRun.start(PRIVATE, 4, 1), missing).extend(3);
        var review = settle(proof, complete(4, "proof"));
        assertTrue(StudioStepChecklist.report(review).contains("审计与修稿  ·  当前步骤，等待派发  ·  第1组　已计 0/1 轮"));
        var second = settle(review, missing).extend(2);
        var capped = revise(settle(second, missing), true);
        var waiting = StudioStepChecklist.report(capped);
        assertTrue(waiting.contains("本机形式化  ·  新版待补验"));
        assertTrue(waiting.contains("审计与修稿  ·  已达本组上限，待人工决定  ·  第2组　已计 2/2 轮"));
        var recheck = capped.extend(4);
        assertTrue(StudioResearch.guidance(recheck, false, true).contains("第 5 步已续组 4 轮"));
        assertTrue(StudioStepChecklist.report(recheck).contains("本机形式化  ·  当前步骤，待补核  ·  第2组　已计 1/3 轮"));
        var resumed = settle(recheck, complete(4, "again", PRIVATE + "-new"));
        assertTrue(StudioStepChecklist.report(resumed).contains("审计与修稿  ·  当前步骤，等待派发  ·  第3组　已计 0/4 轮"));
        assertTrue(StudioTimeline.report(resumed).contains("第 4 步  2 组 第 2 / 3 轮  ·  预留请求"));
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

    @Test void incompleteProofDistinguishesReportedIssuesFromLocalEvidenceWithoutQuotingTheDraft() {
        var gaps = java.util.stream.IntStream.range(0, 9).mapToObj(i -> PRIVATE + i).toList();
        var run = ResearchRun.start(PRIVATE, 4, 1);
        var report = new StepReport(PRIVATE, PRIVATE, StepReport.Meaning.INCOMPLETE, PRIVATE, gaps, List.of(), 1);
        String text = StudioStepChecklist.report(settle(run, report));
        assertTrue(text.contains("当前待核 12 项"), text);
        assertTrue(text.contains("答复列出 8 项 · 本机反馈 1 项 · 验收条件 3 项"), text);
        assertFalse(text.contains(PRIVATE));
        var legacy = new StepReport(PRIVATE, PRIVATE, StepReport.Meaning.INCOMPLETE, PRIVATE, gaps, List.of());
        String old = StudioStepChecklist.report(settle(run, legacy));
        assertTrue(old.contains("当前待核 12 项"));
        assertFalse(old.contains("答复列出"));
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
