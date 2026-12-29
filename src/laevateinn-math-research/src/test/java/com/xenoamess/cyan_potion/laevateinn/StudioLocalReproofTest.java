package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

final class StudioLocalReproofTest {
    private static final String BEFORE = "v2-" + "a".repeat(64);
    private static final String AFTER = "v3-" + "b".repeat(64);
    private static final String PRIVATE = "未公开的修订意见";

    private static ResearchRun passProof(ResearchRun run, String revision) {
        var sent = run.dispatch(revision, "rules");
        String done = "本版全文所有数学结论均已完成形式化证明。";
        var checks = StepReport.required(4).stream()
                .map(check -> new StepReport.Receipt(check, revision, "local", check.name())).toList();
        var pass = new StepReport(revision, done, StepReport.Meaning.COMPLETE, done, List.of(), checks)
                .withOpinion(4, UUID.randomUUID(), "c".repeat(64));
        return sent.finish(sent.pending().id(), pass);
    }

    private static ResearchRun retry(ResearchRun ready, String revision) {
        var sent = ready.dispatch(revision, "rules");
        return sent.finish(sent.pending().id(), StepReport.unverified(revision, PRIVATE));
    }

    @Test void alreadyReviewedDraftGetsItsOwnProofBeforeTheReviewContinues() throws IOException {
        var review = passProof(ResearchRun.start("p", 4), BEFORE);
        // A draft saved during a previous run was already reviewed twice on the new edition.
        var prior = retry(retry(review, AFTER), AFTER);
        var changed = prior.reproveIfChanged(AFTER);
        var mapper = new ObjectMapper();
        var ready = mapper.readValue(mapper.writeValueAsBytes(changed), ResearchRun.class);
        assertEquals(4, ready.step());
        assertEquals(prior.total(), ready.total());
        String transition = "第 2 版已通过第 4 步全文核验。第 5 步发现稿件已换版，第 3 版待补验。";
        String history = StudioTimeline.report(ready);
        assertTrue(history.contains(transition));
        assertTrue(history.contains("累计派发记录 3 条  ·  已发且确认受理 3 轮  ·  有结果 3 轮"));
        assertTrue(history.contains("返回时未发请求，不计轮次"));
        String template = StudioReview.template(ready);
        assertTrue(template.contains("本机记录 · 第 5 步第 1 组"));
        assertTrue(template.contains("取得独立复核意见后再继续第 5 步"));
        assertTrue(StudioDecisions.decisionMessage(ready).contains("返回第 4 步补验"));
        assertEquals("第 5 步发现稿件已换版，新版待补证。", StudioDesk.proofProgress(ready));
        var pending = ready.dispatch(AFTER, "rules");
        assertEquals("第 5 步发现稿件已换版，正在为新版补证。", StudioDesk.proofProgress(pending));
        var again = retry(ready, AFTER).dispatch(AFTER, "rules");
        for (var run : List.of(pending, again)) {
            assertEquals("换版后补证中", StudioDesk.deskStatus(run, true));
            assertEquals("第 5 步发现稿件已换为第 3 版，回到第 4 步补证。", StudioResearch.proofCaption(run, 3));
            assertTrue(StudioTimeline.report(run).contains(transition));
            String checklist = StudioStepChecklist.report(run);
            assertTrue(checklist.contains("第 5 步发现稿件已换版，补验新版"));
            assertTrue(checklist.contains("审计与修稿  ·  稿件已换版，第 4 步后重新审阅新版"));
        }
        var resumed = passProof(ready, AFTER);
        assertEquals(prior.used(), resumed.used());
        assertEquals("第 3 版已通过第 4 步，第 5 步同版审稿。", StudioDesk.reviewProgress(resumed, 3));
        assertFalse(StudioTimeline.report(resumed).contains("第 3 版待补验"));
        assertFalse(StudioStepChecklist.report(resumed).contains("补验新版"));
        for (var text : List.of(history, template, StudioStepChecklist.report(ready))) {
            assertFalse(text.contains(PRIVATE) || text.contains(AFTER) || text.contains(BEFORE));
        }
    }

    @Test void cappedProofOnAChangedCitationDraftReturnsToStepSixAfterRenewal() {
        var audit = passProof(retry(ResearchRun.start("p", 4, 2), BEFORE), BEFORE);
        for (String reader : List.of("first", "second")) {
            var sent = audit.dispatch(BEFORE, "rules");
            var checks = StepReport.required(5).stream()
                    .map(check -> new StepReport.Receipt(check, BEFORE, reader, reader + check.name())).toList();
            audit = sent.finish(sent.pending().id(), new StepReport(BEFORE, "已完成。", StepReport.Meaning.COMPLETE,
                    "已完成。", List.of(), checks));
        }
        assertEquals(6, audit.step());
        var limited = retry(audit, AFTER).reproveIfChanged(AFTER);
        assertEquals(ResearchRun.Status.LIMIT, limited.status());
        assertTrue(StudioDecisions.decisionMessage(limited).contains("第 4 步本组次数已用完"));
        assertTrue(StudioReview.template(limited).contains("取得独立复核意见后再继续第 6 步"));
        String checklist = StudioStepChecklist.report(limited);
        assertTrue(checklist.contains("本机形式化  ·  已达本组上限"));
        assertTrue(checklist.contains("审计与修稿  ·  旧版已验收，新版待第 6 步补审"));
        assertTrue(checklist.contains("核验参考文献  ·  稿件已换版，第 4 步后重新核验引用"));
        var ready = limited.extend().stop().resume();
        var checking = ready.dispatch(AFTER, "rules");
        assertEquals("换版后补证中", StudioDesk.deskStatus(checking, true));
        assertTrue(StudioTimeline.report(checking).contains("第 6 步发现稿件已换版，第 3 版待补验"));
        assertEquals("第 6 步发现稿件已换为第 3 版，回到第 4 步补证。", StudioResearch.proofCaption(checking, 3));
        var resumed = passProof(ready, AFTER);
        assertEquals(6, resumed.step());
        assertEquals(1, resumed.used());
        assertEquals("第 3 版已通过第 4 步，当前为第 6 步。", StudioDesk.reviewProgress(resumed, 3));
        assertTrue(StudioTimeline.report(resumed).contains("第 3 版已通过第 4 步全文核验。当前为第 6 步。"));
        assertFalse(StudioDesk.reviewProgress(resumed.dispatch(BEFORE, "rules"), 3).contains("已通过"));
        assertFalse(StudioTimeline.report(resumed).contains("第 3 版待补验"));
        assertFalse(StudioStepChecklist.report(resumed).contains("补验新版"));
    }

    @Test void neitherAnUnrelatedReservationNorAFreeFormKeyCanNameTheEdition() {
        var review = passProof(ResearchRun.start("p", 4), BEFORE);
        var ready = review.reproveIfChanged(AFTER);
        var wrong = ready.dispatch("v3-" + "d".repeat(64), "rules");
        assertEquals("", StudioDesk.proofProgress(wrong));
        assertEquals("本轮进行中", StudioDesk.deskStatus(wrong, true));
        assertEquals("", StudioResearch.proofCaption(wrong, 3));
        assertFalse(StudioTimeline.report(wrong).contains("第 3 版待补验"));
        var opaque = review.reproveIfChanged(PRIVATE);
        assertEquals("", StudioResearch.proofCaption(opaque, 3));
        for (var text : List.of(StudioTimeline.report(opaque), StudioReview.template(opaque),
                StudioStepChecklist.report(opaque), StudioDesk.proofProgress(opaque),
                StudioDecisions.decisionMessage(opaque))) {
            assertFalse(text.contains(PRIVATE) || text.contains("第 3 版"));
        }
    }
}
