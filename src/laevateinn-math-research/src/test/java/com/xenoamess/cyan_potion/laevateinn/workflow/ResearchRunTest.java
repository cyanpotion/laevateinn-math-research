package com.xenoamess.cyan_potion.laevateinn.workflow;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Action;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Status;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Check;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Meaning;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Receipt;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ResearchRunTest {
    private static final StepReport UNVERIFIED = StepReport.unverified("v1", "全部通过。");
    private static final String PROVED = "本版全文所有数学结论均已完成形式化证明。";
    private static final String AUDITED = "本版全篇参考文献及引用均已核验完成，无遗留问题。";

    @Test void ordinaryConversationDoesNotInvalidateAnyStageOrClaimAnAnswerFromTheReport() throws Exception {
        var json = new ObjectMapper();
        for (int step = 1; step <= 7; step++) {
            var reserved = ResearchRun.start("甲", step, 10).instruct("legacy", "旧要求").dispatch("v1", "rules-1");
            var question = ResearchRun.Instruction.chat("当前进展如何了", false);
            var talking = reserved.post(question);
            assertTrue(reserved.acceptsConversation(talking));
            assertEquals(1, talking.requirementCount());
            var next = talking.finish(reserved.pending().id(), UNVERIFIED);
            assertEquals(reserved.finish(reserved.pending().id(), UNVERIFIED).history().getLast().action(),
                    next.history().getLast().action());
            assertEquals(List.of(question), next.openMessages());
            assertEquals(next, json.readValue(json.writeValueAsBytes(next), ResearchRun.class));
        }
    }

    @Test void changesAreBoundToOriginalMessagesAndOnlyExplicitAcceptanceChangesRequirements() {
        var pending = ResearchRun.start("甲", 4, 10).dispatch("v1", "rules-1");
        var question = ResearchRun.Instruction.chat("进展如何？以后只研究连通图", false);
        var proposal = new ResearchRun.Proposal(0, "只研究连通图", "一般图", "连通图", "主定理");
        var answer = new ResearchRun.Instruction("a", "已经完成初稿", ResearchRun.MessageKind.ANSWER, question.id(), proposal);
        assertThrows(RuntimeException.class, () -> pending.post(answer));
        var received = pending.post(question).post(answer);
        assertEquals(0, received.requirementCount());
        assertTrue(received.openMessages().isEmpty());
        assertThrows(RuntimeException.class, () -> received.post(answer));
        assertEquals(answer, received.proposal().orElseThrow());
        var accept = new ResearchRun.Instruction("b", ResearchRun.changeText(answer), ResearchRun.MessageKind.ACCEPT, "a", null);
        var kept = received.post(new ResearchRun.Instruction("c", "保持", ResearchRun.MessageKind.DISMISS, "a", null));
        assertTrue(kept.proposal().isEmpty());
        assertThrows(RuntimeException.class, () -> kept.post(accept));
        var changed = received.post(accept);
        assertEquals(1, changed.requirementCount());
        assertFalse(pending.acceptsConversation(changed));
        assertEquals(Action.QUARANTINE, changed.finish(pending.pending().id(), UNVERIFIED).history().getLast().action());
        assertThrows(RuntimeException.class, () -> received.instruct("another", "其他要求").post(accept));
    }

    @Test void queueWaitsForTheNextWriterAndCanBeRecalledBeforeDispatch() {
        var pending = ResearchRun.start("甲", 4, 10).dispatch("v1", "rules-1");
        var question = ResearchRun.Instruction.chat("等下一轮再讨论", true);
        var queued = pending.post(question);
        assertTrue(queued.openMessages().isEmpty());
        assertEquals(question, queued.queuedMessage().orElseThrow());
        var cancel = new ResearchRun.Instruction("撤回", "撤回", ResearchRun.MessageKind.WITHDRAW, question.id(), null);
        assertTrue(queued.post(cancel).finish(pending.pending().id(), UNVERIFIED).openMessages().isEmpty());
        var ready = queued.finish(pending.pending().id(), UNVERIFIED);
        assertEquals(List.of(question), ready.openMessages());
        var next = ready.dispatch("v1", "rules-1");
        assertTrue(next.queuedMessage().isEmpty());
        assertThrows(RuntimeException.class, () -> next.post(cancel));
    }

    private static List<Receipt> verified(int step) {
        return StepReport.required(step).stream()
                .map(c -> new Receipt(c, "v1", c.name(), "records/" + c))
                .toList();
    }

    private static StepReport assessed(String text, List<Receipt> receipts) {
        return assessed(text, "", receipts);
    }

    private static StepReport assessed(String conclusion, String detail, List<Receipt> receipts) {
        return new StepReport("v1", conclusion + detail, Meaning.COMPLETE, conclusion, List.of(), receipts);
    }

    private static ResearchRun send(ResearchRun run, StepReport report) {
        var queued = run.dispatch("v1", "rules-1");
        return queued.finish(queued.pending().id(), report);
    }

    private static ResearchRun after(int step, int count) {
        var run = ResearchRun.start("甲", step, 10);
        for (int i = 0; i < count; i++) {
            run = send(run, UNVERIFIED);
        }
        return run;
    }

    private static ResearchRun reload(ResearchRun run) throws Exception {
        var mapper = new ObjectMapper();
        var loaded = mapper.readValue(mapper.writeValueAsBytes(run), ResearchRun.class);
        assertEquals(run, loaded);
        return loaded;
    }

    private static StepReport edited(String revision) {
        return new StepReport(revision, "修订稿已保存。", Meaning.INCOMPLETE, "修订稿已保存。",
                List.of(ResearchRun.REVISION_PROOF_GAP), List.of(), 1);
    }

    private static ResearchRun revise(ResearchRun ready, String from, String to) {
        var pending = ready.dispatch(from, "rules");
        return pending.finish(pending.pending().id(), to, edited(to));
    }

    private static StepReport proved(String revision) {
        var checks = verified(4).stream().map(r -> new Receipt(r.check(), revision, r.source(), r.location())).toList();
        return new StepReport(revision, PROVED, Meaning.COMPLETE, PROVED, List.of(), checks)
                .withOpinion(4, UUID.randomUUID(), "a".repeat(64));
    }

    private static ResearchRun prove(ResearchRun ready, String revision) {
        assertEquals(4, ready.step());
        var pending = ready.dispatch(revision, "proof-rules");
        return pending.finish(pending.pending().id(), proved(revision));
    }

    @Test
    void ordinaryPapersKeepWorkingThroughRoundBoundariesWithoutNewGrants() throws Exception {
        for (int step = 1; step <= 7; step++) {
            var run = ResearchRun.start("paper", step);
            assertTrue(run.unlimited());
            assertEquals("不限", run.groupLimitText());
            assertEquals("不限", run.limitText());
            for (int count = 0; count < 21; count++) run = send(run, UNVERIFIED);
            var active = reload(run.pause()).resume();
            assertEquals(Status.READY, active.status());
            assertEquals(21, active.used());
            assertEquals(1, active.group());
            assertEquals(step, active.step());
            assertThrows(IllegalStateException.class, active::skip);
            var dispatched = active.dispatch("v1", "rules");
            var interrupted = dispatched.interrupted(dispatched.pending().id(), "network");
            assertEquals(Status.BLOCKED, interrupted.status());
            assertEquals(Status.READY, reload(interrupted).recover().status());
        }
        for (int invalid : List.of(-2, 0)) {
            assertThrows(IllegalArgumentException.class, () -> ResearchRun.start("paper", 1, invalid));
        }
        assertThrows(IllegalArgumentException.class, () -> ResearchRun.start("draw", 0, -1));
    }

    @Test
    void proofAndRevisionKeepSeparateRenewalsAcrossReloads() throws Exception {
        var limit = send(ResearchRun.start("paper", 4, 1), UNVERIFIED);
        assertFalse(new ObjectMapper().writeValueAsString(limit).contains("nextLimit"));
        var proof = reload(limit.extend(3));
        assertEquals(1, proof.limit());
        assertEquals(3, proof.groupLimit());
        assertEquals(limit.total(), proof.total());
        assertEquals(limit.gaps(), proof.gaps());
        var review = reload(prove(send(proof, UNVERIFIED), "v1"));
        assertEquals(5, review.step());
        assertEquals(1, review.groupLimit());
        var last = revise(review, "v1", "v2");
        assertEquals(Status.LIMIT, last.status());
        var check = reload(last.extend(4));
        assertEquals(4, check.step());
        assertEquals(2, check.used());
        assertEquals(3, check.groupLimit());
        var back = reload(prove(check, "v2"));
        assertEquals(5, back.step());
        assertEquals(0, back.used());
        assertEquals(4, back.groupLimit());
        var exhausted = reload(revise(back, "v2", "v3"));
        assertEquals(4, exhausted.step());
        assertEquals(3, exhausted.used());
        assertEquals(Status.LIMIT, exhausted.status());
        var returned = reload(prove(exhausted.extend(2), "v3"));
        assertEquals(5, returned.step());
        assertEquals(1, returned.used());
        assertEquals(4, returned.groupLimit());
    }

    @Test
    void renewalExpiresAfterOneGroupAndRequiresAnExhaustedPaperStep() throws Exception {
        var ready = ResearchRun.start("paper", 6, 2);
        assertThrows(IllegalStateException.class, () -> ready.extend(1));
        var capped = send(send(ready, UNVERIFIED), UNVERIFIED);
        assertThrows(IllegalArgumentException.class, () -> capped.extend(0));
        assertThrows(IllegalArgumentException.class, () -> capped.extend(-1));
        assertEquals(1000, reload(capped.extend(1000)).groupLimit());
        assertThrows(IllegalStateException.class, () -> capped.pause().extend(1));
        var draw = send(ResearchRun.start("draw", 0, 1), UNVERIFIED);
        assertThrows(IllegalArgumentException.class, () -> draw.extend(1));
        var pending = reload(capped.extend(1).dispatch("v1", "rules"));
        var blocked = reload(pending.interrupted(pending.pending().id(), "中断"));
        assertEquals(Status.BLOCKED, blocked.status());
        assertEquals(1, blocked.groupLimit());
        var recovered = reload(blocked.recover());
        assertEquals(Status.LIMIT, recovered.status());
        assertEquals(1, recovered.used());
        var ordinary = reload(recovered.extend());
        assertEquals(3, ordinary.group());
        assertEquals(2, ordinary.groupLimit());
        assertEquals(1, ordinary.groupLimit(6, 2));
        assertEquals(0, ordinary.used());
        assertEquals(999, capped.extend(999).groupLimit());
    }

    @Test
    void aRevisedManuscriptReturnsToTheEditingStepWithItsSpentRoundsAfterReload() throws Exception {
        for (int step : List.of(5, 6)) {
            var ready = send(after(step, 10).extend(), UNVERIFIED);
            var calls = ResearchRun.CallIds.random();
            var reserved = ready.dispatch("v1", "rules", calls);
            var receipt = new ResearchRun.InstructionReceipt(calls.coordinator(), true, List.of());
            var proof = reload(reserved.finish(reserved.pending().id(), "v2", edited("v2"))
                    .withInstructionReceipt(reserved.pending(), receipt));
            var event = proof.history().getLast();
            assertTrue(ResearchRun.requiresRevisionProof(event));
            assertEquals(step, event.step());
            assertEquals(receipt, event.instructionReceipt());
            assertEquals(4, proof.step());
            assertEquals(0, proof.used());
            assertEquals(List.of(ResearchRun.REVISION_PROOF_GAP), proof.gaps());
            assertEquals(12, proof.total());
            assertSame(proof, proof.finish(reserved.pending().id(), "v2", edited("v2")));

            var rejected = proof.dispatch("v2", "proof-rules");
            var again = reload(rejected.recover().reject(rejected.pending().id(), "未受理").recover());
            assertEquals(0, again.used());
            var back = reload(prove(again, "v2"));
            assertEquals(Status.READY, back.status());
            assertEquals(step, back.step());
            assertEquals(2, back.group());
            assertEquals(2, back.used());
            assertEquals(3, back.dispatch("v2", "rules").pending().number());
            assertEquals(13, back.total());
        }
    }

    @Test
    void repeatedRevisionsCannotRenewEitherGroupWithoutAnExplicitExtension() throws Exception {
        var reviewing = prove(ResearchRun.start("paper", 4, 2), "v1");
        var proof = revise(reviewing, "v1", "v2");
        assertEquals(1, proof.used());
        var last = proof.dispatch("v2", "proof-rules");
        var exhausted = last.finish(last.pending().id(), StepReport.unverified("v2", "还需修正量词。"));
        assertEquals(Status.LIMIT, exhausted.status());
        assertThrows(IllegalStateException.class, exhausted::skip);
        var restored = prove(reload(exhausted.extend()), "v2");
        assertEquals(5, restored.step());
        assertEquals(1, restored.group());
        assertEquals(1, restored.used());

        var capped = reload(revise(restored, "v2", "v3"));
        assertEquals(5, capped.step());
        assertEquals(Status.LIMIT, capped.status());
        assertThrows(IllegalStateException.class, () -> capped.dispatch("v3", "rules"));
        var continued = reload(capped.stop().instruct("m", "核对全部假设").resume().extend());
        assertEquals(4, continued.step());
        assertEquals(2, continued.group());
        assertEquals(1, continued.used());
        var fresh = prove(continued, "v3");
        assertEquals(5, fresh.step());
        assertEquals(2, fresh.group());
        assertEquals(0, fresh.used());

        var atLimit = reload(revise(fresh, "v3", "v4"));
        assertEquals(4, atLimit.step());
        assertEquals(2, atLimit.group());
        assertEquals(Status.LIMIT, atLimit.status());
        assertEquals(3, atLimit.extend().group());
        var back = prove(atLimit.extend(), "v4");
        assertEquals(5, back.step());
        assertEquals(2, back.group());
        assertEquals(1, back.used());
        assertEquals(8, back.total());
    }

    @Test
    void aLateProofPassAndAnOptionalReviewSkipStillReturnToTheAudit() throws Exception {
        var capped = revise(ResearchRun.start("paper", 5, 1), "v1", "v2");
        var proof = reload(capped.skip());
        assertEquals(4, proof.step());
        assertEquals(Set.of(5), proof.skipped());
        var audit = prove(proof, "v2");
        assertEquals(6, audit.step());
        assertEquals(1, audit.group());
        var changed = revise(audit, "v2", "v3");
        assertEquals(6, changed.step());
        assertEquals(Status.LIMIT, changed.status());
        assertThrows(IllegalStateException.class, changed::skip);
        var spent = reload(changed.extend());
        assertEquals(4, spent.step());
        assertEquals(Status.LIMIT, spent.status());
        var reserved = spent.extend().dispatch("v3", "proof-rules");
        var held = reload(reserved.pause().finish(reserved.pending().id(), proved("v3")));
        assertEquals(Status.PAUSED, held.status());
        assertEquals(4, held.step());
        var back = reload(held.resume());
        assertEquals(6, back.step());
        assertEquals(2, back.group());
        assertEquals(0, back.used());
        assertEquals(Set.of(5), back.skipped());
        assertEquals(4, back.total());
    }

    @Test
    void onlyALocallyConfirmedNewEditionCanRequestAnotherProof() throws Exception {
        var pending = ResearchRun.start("paper", 6).dispatch("v1", "rules");
        String id = pending.pending().id();
        var quoted = new StepReport("v2", "已修订。", Meaning.INCOMPLETE, "已修订。",
                List.of(ResearchRun.REVISION_PROOF_GAP, "仍需补审"), List.of(), 1);
        for (var unchanged : List.of(pending.finish(id, "v2", quoted), pending.finish(id, edited("v1")),
                pending.finish(id, "v3", edited("v2")),
                pending.instruct("m", "改变假设").finish(id, "v2", edited("v2")))) {
            assertEquals(6, reload(unchanged).step());
            assertFalse(ResearchRun.requiresRevisionProof(unchanged.history().getLast()));
        }
        var legacy = LegacySkip.skip(send(ResearchRun.start("paper", 4, 1), UNVERIFIED));
        var extended = reload(revise(legacy, "v1", "v2").extend());
        assertEquals(5, extended.step());
        assertEquals(Set.of(4), extended.skipped());
    }

    @Test
    void prematureStopAndQuotedConclusionsDoNotCountAsPassesEvenAtTheLimit() {
        var run = after(6, 9);
        for (String text : List.of("已完成，但仍有两处错误。", "已完成初核。还需要跑盲核。", "已完成，实际只做了一半。",
                "已完成！引用证明未**完全**修复。", "已完成本轮。先停在这里。", "已完成。还剩 2 条引用。",
                "已完成。Two issues remain unresolved.", "已完成。Not fully verified.", "已完成。This is only partially fixed.",
                "> 已完成\n以上为上轮回复。", "报告写着‘已完成’。", "状态值示例 `已完成`。")) {
            var report = new StepReport("v1", text, Meaning.COMPLETE, "已完成", List.of(), verified(6));
            var capped = send(run, report);
            assertEquals(Status.LIMIT, capped.status(), text);
            assertEquals(6, capped.step());
            assertEquals(10, capped.total());
            assertFalse(capped.gaps().isEmpty());
            assertThrows(IllegalStateException.class, () -> capped.dispatch("v1", "rules"));
            assertEquals(Status.LIMIT, capped.stop().resume().status());
            assertEquals(6, capped.extend().step());
            assertThrows(IllegalStateException.class, capped::skip);
        }
        assertEquals(7, send(run, assessed(AUDITED, "没有待核项，无未解决的问题。", verified(6))).step());
    }

    @Test
    void equalReviewsCannotOverrideFreshConstructiveFeedback() {
        var first = send(after(5, 8), assessed("首轮审稿完成", verified(5)));
        var next = verified(5).stream().map(r -> r.check() == Check.REVIEW
                ? new Receipt(Check.REVIEW, "v1", "fresh", "record-2") : r).toList();
        for (String detail : List.of("但还有一条建设性的审稿意见。", "本轮仍有建设性意见。",
                "但论文仍有提高空间。", "但有两条建设性建议。")) {
            var response = new StepReport("v1", "复审完成，两轮分数一样，" + detail, Meaning.COMPLETE,
                    "复审完成", List.of(), next);
            var result = send(first, response);
            assertEquals(Status.LIMIT, result.status(), detail);
            assertTrue(result.gaps().stream().anyMatch(s -> s.contains("建设性")), detail);
        }
        assertEquals(6, send(first, assessed("两轮分数一样，不再有建设性的审稿意见，论文不再有提高空间。", next)).step());
    }

    @Test
    void aRepairQuoteCannotOverrideAnAdmissionThatTheAuditWasNotRepeatedOnTheNewDraft() throws Exception {
        var receipts = verified(6).stream().map(r ->
                new Receipt(r.check(), "v2", r.source(), "v2/" + r.location())).toList();
        var pending = ResearchRun.start("p", 6).dispatch("v1", "rules");
        for (String detail : List.of("独立盲核沿用旧稿，本版未重跑。", "盲核表仍沿用上一版。",
                "全量初核没有重做。", "修改后未重新执行独立盲核。")) {
            var report = new StepReport("v2", "引用已修复。" + detail, Meaning.COMPLETE, "引用已修复",
                    List.of(), receipts);
            var retry = reload(pending.finish(pending.pending().id(), "v2", report));
            assertEquals(6, retry.step(), detail);
            assertEquals(Action.RETRY, retry.history().getLast().action());
            assertTrue(retry.gaps().stream().anyMatch(s -> s.contains("盲核")), detail);
            var again = retry.dispatch("v2", "rules");
            var fresh = new StepReport("v2", AUDITED + "引用已修复。正文修改后重新完成了全量初核和独立盲核。",
                    Meaning.COMPLETE, AUDITED, List.of(), receipts);
            assertEquals(7, again.finish(again.pending().id(), "v2", fresh).step());
        }
        assertEquals(7, send(after(6, 0), assessed(AUDITED, "独立盲核未沿用旧稿，初核与盲核均已完成。未重跑无关实验。",
                verified(6))).step());
        assertEquals(7, send(after(6, 0), assessed(AUDITED, "盲核表沿用旧版的格式，已重新完成初核与盲核。", verified(6))).step());
    }

    @Test
    void skippedReviewDoesNotEndCitationChecksOrAuthorizeAnOlderFinalEdition() throws Exception {
        var skipped = reload(after(5, 10).skip());
        var incomplete = new StepReport("v1", "引用已修复。本轮先到这里，独立盲核留到下一轮。",
                Meaning.COMPLETE, "引用已修复", List.of(), verified(6));
        var next = send(skipped, incomplete);
        assertEquals(6, next.step());
        assertEquals(Status.READY, next.status());
        assertTrue(next.gaps().stream().anyMatch(s -> s.contains("盲核")));
        for (int i = 1; i < 10; i++) next = send(next, incomplete);
        assertEquals(Status.LIMIT, next.status());
        next = reload(next.extend());
        assertEquals(2, next.group());
        assertEquals(0, next.used());
        for (int i = 0; i < 9; i++) next = send(next, incomplete);
        var ready = send(next, assessed(AUDITED, verified(6)));
        assertEquals(7, ready.step());
        assertEquals(30, ready.total());
        assertEquals(Set.of(5), ready.skipped());
        var finalAttempt = ready.dispatch("v1", "rules-1");
        var stale = reload(finalAttempt.finish(finalAttempt.pending().id(), "v2", assessed("已整理", verified(7))));
        assertEquals(Action.QUARANTINE, stale.history().getLast().action());
        assertEquals(Status.READY, stale.status());
        var fresh = stale.dispatch("v2", "rules-1");
        var evidence = verified(7).stream()
                .map(r -> new Receipt(r.check(), "v2", r.source(), "v2/" + r.location())).toList();
        var complete = new StepReport("v2", "已整理新版经验", Meaning.COMPLETE, "已整理新版经验", List.of(), evidence);
        var done = fresh.finish(fresh.pending().id(), complete);
        assertEquals(Status.SHELVED, done.status());
        assertEquals(Set.of(5), done.skipped());
        assertEquals(32, done.total());
    }

    @Test
    void reopeningACappedLessonStartsANewAuditGroupAndClearsOnlyItsOwnSkip() throws Exception {
        var reviewSkipped = send(ResearchRun.start("paper", 5, 1), UNVERIFIED).skip();
        var oldAudit = send(send(reviewSkipped, UNVERIFIED).extend(), UNVERIFIED);
        var oldAttempt = oldAudit.history().getLast().attempt();
        var lessons = LegacySkip.skip(oldAudit).instruct("fix", "重新核对第一个来源");
        var capped = send(lessons, UNVERIFIED);
        assertEquals(Set.of(5, 6), capped.skipped());
        assertEquals(Status.LIMIT, capped.status());
        assertTrue(capped.canReaudit());

        var reopened = reload(capped.reaudit());
        assertEquals(6, reopened.step());
        assertEquals(3, reopened.group());
        assertEquals(Status.READY, reopened.status());
        assertEquals(0, reopened.used());
        assertEquals(capped.limit(), reopened.limit());
        assertEquals(capped.total(), reopened.total());
        assertEquals(capped.instructions(), reopened.instructions());
        assertEquals(capped.history(), reopened.history().subList(0, capped.history().size()));
        assertEquals(Action.REAUDIT, reopened.history().getLast().action());
        assertEquals(7, reopened.history().getLast().step());
        assertTrue(reopened.gaps().isEmpty());
        assertEquals(Set.of(5), reopened.skipped());
        assertFalse(reopened.canReaudit());
        assertThrows(IllegalStateException.class, reopened::reaudit);

        var fresh = reload(reopened.dispatch("v1", "new-policy"));
        assertEquals(1, fresh.pending().number());
        assertNotEquals(oldAttempt.id(), fresh.pending().id());
        var report = assessed(AUDITED, verified(6));
        assertSame(fresh, fresh.finish(oldAttempt.id(), report));
        var skippedAgain = LegacySkip.skip(fresh.finish(fresh.pending().id(), UNVERIFIED));
        assertEquals(Set.of(5, 6), skippedAgain.skipped());
        var next = reload(skippedAgain.reaudit());
        assertEquals(4, next.group());
        var passed = send(next, report);
        assertEquals(7, passed.step());
        assertEquals(Set.of(5), passed.skipped());
        assertEquals(Status.SHELVED, send(passed, assessed("已整理经验", verified(7))).status());
    }

    @Test
    void reauditRequiresAnIdleUnheldLessonWithAnActualAuditDecision() throws Exception {
        var pending = ResearchRun.start("paper", 6).dispatch("v1", "old-policy");
        var audit = assessed(AUDITED, verified(6));
        var held = pending.pause().finish(pending.pending().id(), audit);
        var ready = reload(held.resume());
        assertEquals(7, ready.step());
        assertTrue(ready.canReaudit());
        assertEquals(2, ready.reaudit().group());
        var lesson = ready.dispatch("v1", "lessons");
        var blocked = lesson.reject(lesson.pending().id(), "引用核验规范已变更");
        assertTrue(blocked.canReaudit());
        assertEquals(6, reload(blocked.reaudit()).step());
        var collision = send(ready, new StepReport("v1", "前作已覆盖", Meaning.COLLISION, "已覆盖",
                List.of(), List.of(new Receipt(Check.OVERLAP, "v1", "reader", "source"))));
        var shelved = send(ready, assessed("已整理经验", verified(7)));
        for (var denied : List.of(ResearchRun.start("imported", 7), after(7, 10), held, ready.pause(),
                ready.stop(), lesson, lesson.recover(), blocked.stop(), collision, collision.abandon(), shelved)) {
            assertFalse(denied.canReaudit(), denied.status().name());
            assertThrows(IllegalStateException.class, denied::reaudit);
        }
    }

    @Test
    void journalSurveyDoesNotClaimThatTheAuthorAlreadyMetSubmissionDuties() {
        var run = ResearchRun.start("paper", 2, 1);
        String summary = "投稿前须由作者完成匿名稿和 AI 披露。尚未声称作者已履行这些义务。三档比较及首投建议已完成。";
        var complete = assessed(summary, verified(2));
        assertTrue(complete.positiveConclusion(2));
        assertEquals(3, send(run, complete).step());
        assertFalse(complete.positiveConclusion(1));
        assertEquals(Status.LIMIT, send(run, assessed(summary, List.of())).status());
        String passive = "三档比较及首投建议已完成。投稿前须披露 AI 工具、用途及数学贡献。上述义务尚未声明为已履行。";
        assertEquals(3, send(run, assessed(passive, verified(2))).step());
        assertFalse(assessed(passive, verified(5)).positiveConclusion(5));
        for (var gap : List.of("费用尚未核实。", "尚未声称作者已履行这些义务所需的检查已完成。",
                "尚未查明 AI 政策。", "仍需核对本刊名额。", "上述义务尚未核实。",
                "上述义务尚未声明为已履行的条件尚未查明。", "核查费用的义务尚未声明为已履行。")) {
            var incomplete = assessed(passive + gap, verified(2));
            assertFalse(incomplete.positiveConclusion(2), gap);
            assertEquals(Status.LIMIT, send(run, incomplete).status());
        }
    }

    @Test
    void journalRecommendationMayExcludeAnAlternativeWithUnconfirmedLengthOnlyInStepTwo() {
        var run = ResearchRun.start("paper", 2, 1);
        String summary = "建议首投 Elemente der Mathematik，采用普通讲解文章路线，不以尚未核定篇幅的 Short Note 路线为前提。";
        for (String text : List.of(summary, "首投建议已完成。不以尚未确认篇幅上限的短文稿型为前提。",
                "建议采用常规论文路线；不以篇幅尚未核定的 Brief Communication 路线为前提。")) {
            var report = assessed(text, verified(2));
            assertTrue(report.positiveConclusion(2), text);
            assertEquals(3, send(run, report).step());
            for (int step : List.of(0, 1, 3, 4, 5, 6, 7)) assertFalse(report.positiveConclusion(step), text);
        }
        for (var check : List.of(Check.JOURNAL, Check.POLICY, Check.CAPACITY, Check.COST, Check.ESTIMATE)) {
            var partial = verified(2).stream().filter(r -> r.check() != check).toList();
            var held = send(run, assessed(summary, partial));
            assertEquals(2, held.step());
            assertTrue(held.gaps().contains("缺少核验 · " + check.description()));
        }
    }

    @Test
    void rejectedFormatCannotHideOutstandingPolicyChecksOrAConditionalRecommendation() {
        var run = ResearchRun.start("paper", 2, 1);
        String excluded = "不以尚未核定篇幅的 Short Note 路线为前提";
        for (String detail : List.of("以尚未核定篇幅的 Short Note 路线为前提。", "尚未核定所选稿型的篇幅。",
                "不以尚未核定费用的 Short Note 路线为前提。", "不以尚未核定篇幅和 AI 政策的短文稿型为前提。",
                "不以尚未核定篇幅的费用路线为前提。", "若" + excluded + "，才可选定首投。", excluded + "时才可完成。",
                excluded + "？", "如果政策允许，" + excluded + "。", "费用尚未核实，" + excluded + "。",
                excluded + "。AI 政策尚未核实。", excluded + "；仍需核查名额。", excluded + "。冷却期尚未查明。")) {
            var report = assessed("选刊已完成。", detail, verified(2));
            assertFalse(report.positiveConclusion(2), detail);
            assertEquals(Status.LIMIT, send(run, report).status(), detail);
        }
    }

    @Test
    void optionalOfficialVerificationDoesNotMaskLocalShortfalls() {
        var run = ResearchRun.start("paper", 4, 1);
        String report = "本机两项已完成，尚未进行 Palomar 官方核验。";
        assertEquals(5, send(run, assessed(PROVED, report, verified(4))).step());
        assertEquals(Status.LIMIT, send(run, assessed(PROVED, report + "有三个本机目标未通过。", verified(4))).status());
    }

    @Test
    void settledBlockedAnswerAtLimitOffersDecisionWithoutFakeRecovery() {
        var blocked = new StepReport("v1", "需要原件", Meaning.BLOCKED, "需要原件", List.of("R1"), List.of());
        var first = send(ResearchRun.start("p", 6, 2), blocked);
        assertEquals(Status.BLOCKED, first.status());
        var last = send(first.recover(), blocked);
        assertEquals(Status.LIMIT, last.status());
        assertTrue(last.gaps().contains("R1"));
        assertSame(last, last.recover());
        assertEquals(2, last.total());
        assertEquals(2, last.extend().group());
        assertThrows(IllegalStateException.class, last::skip);
    }

    @Test
    void copiedReviewSessionOrChangedRulesCannotCompleteAnAudit() {
        var first = send(ResearchRun.start("p", 5, 2), assessed("已完成", verified(5)));
        for (String source : List.of("REVIEW", "ＲＥＶＩＥＷ", "RE\u200bVIEW", "fresh")) {
            var receipts = StepReport.required(5).stream().map(c ->
                    new Receipt(c, "v1", c == Check.REVIEW ? source : c.name(), "second/" + c)).toList();
            var next = assessed("已完成", receipts);
            var pending = first.dispatch("v1", "rules-2");
            assertEquals(Status.LIMIT, pending.finish(pending.pending().id(), next).status());
            assertEquals(source.equals("fresh") ? 6 : 5, send(first, next).step());
        }
    }

    @Test
    void ninthAndTenthAreAssessedBeforeApplyingLimit() throws Exception {
        var tables = new ArrayList<>(verified(6));
        tables.removeIf(r -> r.check() == Check.BLIND);
        var ninth = send(after(6, 8), assessed(AUDITED, tables));
        assertEquals(Status.READY, ninth.status());
        assertEquals(9, ninth.used());
        assertTrue(ninth.gaps().stream().anyMatch(s -> s.contains("盲核表")));

        var passed = send(ninth, assessed(AUDITED, verified(6)));
        assertEquals(7, passed.step());
        assertEquals(0, passed.used());
        assertEquals(10, passed.total());

        tables.add(new Receipt(Check.BLIND, "v0", "blind", "records/old"));
        var capped = reload(send(ninth, assessed(AUDITED, tables)));
        assertEquals(Status.LIMIT, capped.status());
        assertTrue(capped.gaps().stream().anyMatch(s -> s.contains("版本")));
        assertThrows(IllegalStateException.class, () -> capped.dispatch("v1", "rules-1"));
        assertEquals(Status.LIMIT, capped.stop().resume().status());
        assertThrows(IllegalStateException.class, capped::skip);
        assertTrue(capped.skipped().isEmpty());
        var next = capped.extend();
        assertEquals(2, next.group());
        assertEquals(0, next.used());
        for (int i = 0; i < 10; i++) {
            next = send(next, UNVERIFIED);
        }
        assertEquals(20, next.total());
        assertEquals(Status.LIMIT, next.status());
    }

    @Test
    void citationAuditAcceptsExplicitZeroCountsOnlyWithTheOtherEvidencePresent() {
        var ninth = after(6, 9);
        for (String cleared : List.of(Check.ZERO_ERRORS.description() + "。", "待核项已全部清零。",
                "待核项为 0。", "未披露二手转引、虚构文献及错误归属、未解决实质性引用错误三类均为零。")) {
            assertEquals(7, send(ninth, assessed(AUDITED, cleared, verified(6))).step(), cleared);
        }
        for (String remaining : List.of("待核项尚未清零。", "仍有待核项。", "待核项为 01。",
                "待核项清零后即可结束。", "待核项清零，但仍有一条待核项。", "目标是待核项清零。")) {
            assertEquals(Status.LIMIT, send(ninth, assessed(AUDITED, remaining, verified(6))).status(), remaining);
        }
        var partial = verified(6).stream().filter(r -> r.check() != Check.ZERO_ERRORS).toList();
        assertEquals(Status.LIMIT, send(ninth, assessed(AUDITED, Check.ZERO_ERRORS.description(), partial)).status());
    }

    @Test
    void blindReviewRequiresDistinctSessionsAndReports() {
        var tables = new ArrayList<>(verified(6));
        var initial = tables.stream().filter(r -> r.check() == Check.INITIAL).findFirst().orElseThrow();
        tables.removeIf(r -> r.check() == Check.BLIND);
        for (var duplicate : List.of(new Receipt(Check.BLIND, "v1", initial.source(), "blind"),
                new Receipt(Check.BLIND, "v1", "blind", initial.location()))) {
            tables.add(duplicate);
            var returned = send(after(6, 0), assessed(AUDITED, tables));
            assertEquals(6, returned.step());
            assertTrue(returned.gaps().stream().anyMatch(s -> s.contains("独立性")));
            tables.removeLast();
        }
    }

    @Test
    void cosmeticChangesCannotTurnOneSessionOrTableIntoAnIndependentBlindReview() {
        String uuid = "cf36ea92-cc5a-4bb9-9896-207191a57c44";
        var evidence = new ArrayList<>(verified(6));
        evidence.removeIf(r -> r.check() == Check.INITIAL || r.check() == Check.BLIND);
        evidence.add(new Receipt(Check.INITIAL, "v1", uuid, "records/initial"));
        for (var duplicate : List.of(
                new Receipt(Check.BLIND, "v1", uuid + "\u00a0", "second"),
                new Receipt(Check.BLIND, "v1", uuid.toUpperCase(java.util.Locale.ROOT), "second"),
                new Receipt(Check.BLIND, "v1", "independent", "records/ｉnitial"),
                new Receipt(Check.BLIND, "v1", "independent", "records/ini\u200btial"),
                new Receipt(Check.BLIND, "v1", "independent", "\u200b"))) {
            evidence.add(duplicate);
            assertTrue(assessed(AUDITED, evidence).gaps(6).stream().anyMatch(s -> s.contains("独立性")));
            evidence.removeLast();
        }
        evidence.add(new Receipt(Check.BLIND, "v1", "independent", "records/blind"));
        assertTrue(assessed(AUDITED, evidence).gaps(6).isEmpty());
    }

    @Test
    void onlyACompleteLocallySupportedReplyCanAdvance() {
        for (int step = 0; step <= 7; step++) {
            assertEquals(step, send(after(step, 0), UNVERIFIED).step());
            assertFalse(assessed("全部通过。", List.of()).gaps(step).isEmpty());
        }
        assertFalse(assessed("整体进展顺利，但形式化并没有完全做完。", verified(4)).gaps(4).isEmpty());
        assertFalse(assessed("如果下次重放成功就可以结束。", verified(4)).gaps(4).isEmpty());
        assertFalse(assessed("参考文献已修复，仍有两处拿不到全文。", verified(6)).gaps(6).isEmpty());
        assertTrue(assessed(PROVED, "本机两项已全部通过。未执行官方核验。", verified(4)).gaps(4).isEmpty());
        var problems = new StepReport("v1", AUDITED, Meaning.COMPLETE, AUDITED, List.of("R2"), verified(6));
        assertEquals(List.of("R2"), problems.gaps(6));
        var misquoted = new StepReport("v1", "我在写", Meaning.COMPLETE, "已写完", List.of(), verified(1));
        assertEquals(1, send(after(1, 0), misquoted).step());
        var quoted = new StepReport("v1", "他只说“已写完”。", Meaning.COMPLETE, "已写完", List.of(), verified(1));
        assertEquals(1, send(after(1, 0), quoted).step());
    }

    @Test
    void independentAuditNeedsTwoDifferentMainTaskRounds() {
        var first = assessed("审稿完成", verified(5));
        var once = send(after(5, 0), first);
        assertEquals(5, once.step());
        assertEquals(5, send(once, first).step());
        var receipts = new ArrayList<>(verified(5));
        receipts.removeIf(r -> r.check() == Check.REVIEW);
        receipts.add(new Receipt(Check.REVIEW, "v1", "reviewer", "record-2"));
        var second = assessed("复审完成", receipts);
        assertEquals(6, send(once, second).step());
        assertEquals(5, send(once.instruct("m1", "改变假设"), second).step());
    }

    private static Receipt reviewSheet(ResearchRun pending) {
        String reader = ResearchRun.automaticReviewer(pending.pending().calls().independent().toString());
        return new Receipt(Check.REVIEW, "v1", reader, "research/reviews/" + reader + ".json");
    }

    private static ResearchRun firstClearReview() {
        var sent = ResearchRun.start("p", 5).dispatch("v1", "rules", ResearchRun.CallIds.random());
        var sheet = reviewSheet(sent);
        var report = new StepReport("v1", "本轮协调复核完成。未发现需要改稿的实质问题，无新增待修事项。",
                Meaning.COMPLETE, "本轮协调复核完成", List.of("请在同一冻结稿上独立复审。"),
                List.of(sheet, new Receipt(Check.NO_IMPROVEMENTS, "v1", sheet.source(), sheet.location())), 1);
        return sent.finish(sent.pending().id(), report);
    }

    @Test
    void firstClearReviewOnlyRequestsTheOutstandingChecksAfterReopening() throws Exception {
        var once = reload(firstClearReview());
        var event = once.history().getLast();
        assertEquals(Action.RETRY, event.action());
        assertEquals(5, once.step());
        assertEquals(Status.READY, once.status());
        assertEquals(List.of("请在同一冻结稿上独立复审。", "缺少核验 · " + Check.EQUAL_REVIEWS.description(),
                "缺少核验 · " + Check.RECHECKED.description(), "须在两次独立轮次分别提交审稿记录"), once.gaps());
        assertEquals(once.gaps(), event.gaps());
        assertFalse(event.report().positiveConclusion(5));
    }

    @Test
    void aSecondIndependentReviewOnTheSameEditionPassesOnlyWithTheLocalRecheck() throws Exception {
        var once = reload(firstClearReview());
        var sent = once.dispatch("v1", "rules", ResearchRun.CallIds.random());
        var sheet = reviewSheet(sent);
        var receipts = new ArrayList<>(List.of(sheet,
                new Receipt(Check.EQUAL_REVIEWS, "v1", "ReviewScorer", sheet.location()),
                new Receipt(Check.NO_IMPROVEMENTS, "v1", sheet.source(), sheet.location())));
        String summary = "同版复审完成。无新增待修事项。";
        var unchecked = assessed(summary, receipts);
        assertThrows(IllegalArgumentException.class,
                () -> unchecked.withReviewDecision("a".repeat(64), "b".repeat(64)));
        assertEquals(5, sent.finish(sent.pending().id(), unchecked).step());

        String main = ResearchRun.automaticReviewer(sent.pending().calls().coordinator().toString());
        receipts.add(new Receipt(Check.RECHECKED, "v1", main, sheet.location()));
        var approved = assessed(summary, receipts).withReviewDecision("a".repeat(64), "b".repeat(64));
        var passed = reload(sent.finish(sent.pending().id(), approved));
        assertEquals(Action.PASS, passed.history().getLast().action());
        assertEquals(6, passed.step());
        assertTrue(passed.gaps().isEmpty());
        assertEquals(once.history(), passed.history().subList(0, once.history().size()));
    }

    @Test
    void reopeningAnOlderReviewPreservesItsOriginalDiagnostics() throws Exception {
        var mapper = new ObjectMapper();
        var archive = mapper.valueToTree(firstClearReview());
        String original = "回复仍含条件或未完成事项，请核对全文";
        ((ArrayNode) archive.path("gaps")).insert(1, original);
        ((ArrayNode) archive.at("/history/1/gaps")).insert(1, original);
        var restored = reload(mapper.treeToValue(archive, ResearchRun.class));
        assertEquals(original, restored.gaps().get(1));
        assertEquals(restored.gaps(), restored.history().getLast().gaps());
        assertEquals(5, restored.step());
    }

    @Test
    void ambiguousReviewCannotServeAsTheFirstOfTwoIndependentAuditsAfterRestart() throws Exception {
        var duplicate = new ArrayList<>(verified(5));
        duplicate.add(new Receipt(Check.REVIEW, "v1", "reviewer-2", "records/second"));
        var second = verified(5).stream().map(r -> r.check() == Check.REVIEW
                ? new Receipt(Check.REVIEW, "v1", "reviewer-2", "records/second") : r).toList();
        var first = send(ResearchRun.start("p", 5), assessed("第一轮审稿完成", duplicate));
        var retry = send(reload(first), assessed("第二轮审稿完成", second));
        assertEquals(5, retry.step());
        assertTrue(retry.gaps().contains("须在两次独立轮次分别提交审稿记录"));
        assertEquals(6, send(retry, assessed("第三轮审稿完成", verified(5))).step());
    }

    @Test
    void aLatePassWaitsForResumeAndCanBeSuperseded() throws Exception {
        var queued = after(7, 9).dispatch("v1", "rules");
        var stopped = reload(queued.stop().finish(queued.pending().id(), assessed("已整理", verified(7))));
        assertEquals(Status.STOPPED, stopped.status());
        assertEquals(10, stopped.used());
        assertEquals(Status.SHELVED, stopped.resume().status());
        assertEquals(10, stopped.resume().total());
        assertEquals(Status.LIMIT, stopped.instruct("m1", "补记一项").resume().status());
    }

    @Test
    void aJustifiedStopIsPossibleEvenWhenTargetIsUnmet() {
        var receipts = new ArrayList<>(verified(3));
        var text = "估计只有 62%，但主线已经讲透，再加内容会偏题。";
        assertFalse(assessed(text, receipts).gaps(3).isEmpty());
        receipts.add(new Receipt(Check.EXHAUSTED, "v1", "editor", "record"));
        assertEquals(4, send(after(3, 0), assessed(text, receipts)).step());
    }

    @Test
    void collisionAndPlayerHoldTakePriorityOverTheLimit() throws Exception {
        var report = new StepReport("v1", "核心问题已被解决", Meaning.COLLISION, "已被解决",
                List.of(), List.of(new Receipt(Check.OVERLAP, "v1", "reviewer", "theorem-4")));
        var queued = after(6, 9).dispatch("v1", "rules");
        var paused = queued.pause().finish(queued.pending().id(), report);
        assertEquals(Status.PAUSED, paused.status());
        var decision = reload(paused).resume();
        assertEquals(Status.COLLISION, decision.status());
        assertEquals(10, decision.used());
        assertThrows(IllegalStateException.class, decision::skip);
        assertThrows(IllegalStateException.class, decision::extend);
        assertEquals(Status.FAILED, decision.abandon().status());
        var derived = decision.derive();
        assertEquals(1, derived.step());
        assertEquals(0, derived.used());
        assertEquals(10, derived.total());
        assertEquals(1, send(derived, assessed("写完了", verified(1))).step());
    }

    @Test
    void onlyOneCurrentOverlapCanTriggerTheCollisionDecisionDuringProofChecking() throws Exception {
        var old = new Receipt(Check.OVERLAP, "v1", "reader", "previous-theorem");
        var current = new Receipt(Check.OVERLAP, "v2", "reader", "theorem-4");
        var pending = ResearchRun.start("p", 4).dispatch("v2", "rules");
        var id = pending.pending().id();
        for (var invalid : List.of(List.of(old), List.of(current, current), List.of(old, current),
                List.of(current, old), List.of(old, current, current))) {
            var report = new StepReport("v2", "前作已覆盖核心命题", Meaning.COLLISION, "前作已覆盖", List.of(), invalid);
            var retry = reload(pending.finish(id, "v2", report));
            assertEquals(Status.READY, retry.status());
            assertEquals(4, retry.step());
            assertEquals(1, retry.used());
            assertEquals(report.gaps(4), retry.gaps());
            assertThrows(IllegalStateException.class, retry::derive);
            assertThrows(IllegalStateException.class, retry::abandon);
        }
        var confirmed = new StepReport("v2", "前作已覆盖核心命题", Meaning.COLLISION, "前作已覆盖",
                List.of(), List.of(current));
        var decision = reload(pending.finish(id, "v2", confirmed));
        assertEquals(Status.COLLISION, decision.status());
        assertEquals(List.of(confirmed.quote()), decision.gaps());
    }

    @Test
    void staleOrAmbiguousDerivativeEvidenceCannotUnlockSkippingTheCollision() throws Exception {
        var overlap = new Receipt(Check.OVERLAP, "v1", "reader", "theorem-4");
        var collision = send(ResearchRun.start("p", 1, 1), new StepReport("v1", "前作已覆盖",
                Meaning.COLLISION, "前作已覆盖", List.of(), List.of(overlap)));
        var derived = reload(collision.derive());
        var saved = new Receipt(Check.DERIVATIVE, "v1", "editor", "new-goal");
        var old = new Receipt(Check.DERIVATIVE, "v0", "editor", "old-goal");
        for (var invalid : List.of(List.of(old), List.of(saved, saved), List.of(old, saved))) {
            var evidence = new ArrayList<>(verified(1));
            evidence.addAll(invalid);
            var decision = send(derived, assessed("新目标已保存", evidence));
            assertEquals(Status.COLLISION, decision.status());
            assertThrows(IllegalStateException.class, decision::skip);
            assertEquals(2, decision.total());
        }
        var complete = new ArrayList<>(verified(1));
        complete.add(saved);
        assertEquals(2, send(derived, assessed("新目标已保存", complete)).step());
    }

    @Test
    void ambiguousTransportRetainsItsSlotAndConfirmedRefusalReleasesIt() throws Exception {
        var queued = after(2, 9).dispatch("v1", "rules");
        String first = queued.pending().id();
        var unknown = reload(queued).recover();
        assertEquals(Status.UNKNOWN, unknown.status());
        assertEquals(9, unknown.used());
        assertSame(unknown, unknown.recover());
        assertThrows(IllegalStateException.class, () -> unknown.dispatch("v1", "rules"));
        var rejected = unknown.reject(first, "拒绝授权");
        assertEquals(Status.BLOCKED, rejected.status());
        assertEquals(9, rejected.total());
        var paused = rejected.pause().recover();
        assertEquals(Status.PAUSED, paused.status());
        var retry = paused.resume().dispatch("v2", "rules-2");
        String second = retry.pending().id();
        assertNotEquals(first, second);
        assertSame(retry, retry.finish(first, UNVERIFIED));
        var interrupted = retry.interrupted(second, "受理后断线");
        assertSame(interrupted, interrupted.interrupted(second, "迟到的回执"));
        assertEquals(Status.LIMIT, interrupted.recover().status());
        assertEquals(10, interrupted.total());
    }

    @Test
    void interventionsAndRevisionDriftQuarantineTheOldProposal() throws Exception {
        var queued = after(1, 0).dispatch("v1", "rules-1");
        var revised = reload(queued.instruct("m1", "改变假设"));
        assertSame(revised, revised.instruct("m1", "改变假设"));
        assertThrows(IllegalArgumentException.class, () -> revised.instruct("m1", "另一条消息"));
        var response = assessed("已经写好", verified(1));
        var returned = revised.finish(queued.pending().id(), response);
        assertEquals(1, returned.step());
        assertEquals(1, returned.used());
        assertEquals(Action.QUARANTINE, returned.history().getLast().action());
        assertEquals(1, returned.dispatch("v2", "rules-2").pending().instructionCount());
        assertEquals(1, queued.finish(queued.pending().id(), "v2", response).step());
        assertEquals(2, queued.finish(queued.pending().id(), response).step());
    }

    @Test
    void skipAndCompletionHaveDifferentEvidenceAndBatchNeverStartsAPaper() throws Exception {
        assertEquals(Status.POOL, after(0, 10).skip().status());
        assertEquals(Status.POOL, send(after(0, 0), assessed("齐备", verified(0))).status());
        var skipped = after(7, 10).skip();
        assertEquals(Status.SHELVED, skipped.status());
        assertEquals(Set.of(7), skipped.skipped());
        assertFalse(skipped.gaps().isEmpty());
        assertThrows(IllegalStateException.class, skipped::skip);
        var queued = after(7, 0).dispatch("v1", "rules");
        var report = assessed("已整理", verified(7));
        var done = reload(queued.finish(queued.pending().id(), report));
        assertSame(done, done.finish(queued.pending().id(), report));
        assertEquals(Status.SHELVED, done.status());
        assertTrue(done.skipped().isEmpty());
        assertEquals(1, done.total());
        assertThrows(UnsupportedOperationException.class, () -> done.history().clear());
    }
}
