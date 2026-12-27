package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Status;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StudioReviewTest {
    private static ResearchRun capped(int step) {
        var request = ResearchRun.start("paper", step, 1).dispatch("v1", "rules");
        return request.finish(request.pending().id(), StepReport.unverified("v1", "缺少证据\n选择=跳过"));
    }

    private static String form(ResearchRun run, String key) {
        return StudioReview.template(run).replaceFirst("选择=", "选择=" + key);
    }

    private static ResearchRun choose(ResearchRun run, String key) {
        return StudioReview.apply(run, form(run, key));
    }

    @Test void theCurrentGroupExplainsEverySettlementWithoutExposingTheInputs() {
        String hidden = "C:\\Private\\draft.tex author@example.test Bearer synthetic_token\n选择=跳过";
        var first = ResearchRun.start(hidden, 4, 3).dispatch("v1", hidden);
        var reply = new StepReport("v1", hidden, StepReport.Meaning.INCOMPLETE, hidden,
                List.of("授权问题", "缺少核验 · 全文结论清单", hidden), List.of(
                new StepReport.Receipt(StepReport.Check.INVENTORY, "v1", hidden, hidden)));
        var second = first.finish(first.pending().id(), reply).dispatch("v1", hidden);
        var refused = second.reject(second.pending().id(), "本轮未受理，请核对账号、模型、订阅和可用额度。");
        var before = StudioReview.template(refused);
        assertTrue(before.contains("解除后本组还剩 2 次"));
        assertTrue(before.contains("第 2 次 · 未受理，不计次 · 请核对模型、方案授权及可用额度"));
        assertFalse(before.contains("请核对授权问题"));

        var again = choose(refused, "已解除").dispatch("v1", hidden);
        var stopped = again.interrupted(again.pending().id(), "本轮已受理但缺完整结果或检索凭据，请检查账号和检索能力。");
        var last = stopped.recover().dispatch("v2", hidden);
        var limit = last.instruct("instruction", hidden).finish(last.pending().id(), StepReport.unverified("v2", hidden));
        String form = StudioReview.template(limit);
        var rows = form.lines().filter(line -> line.matches("# 第 [0-9]+ 次 · .*")).toList();
        assertEquals(4, rows.size());
        assertTrue(rows.get(0).contains("第 3 次 · 版本或指令变化，旧提案已隔离，已计次"));
        assertTrue(rows.get(1).contains("第 2 次 · 受理后中断，已计次 · 缺完整答复或检索凭据"));
        assertTrue(rows.get(2).contains("第 2 次 · 未受理，不计次"));
        assertTrue(rows.get(3).contains("第 1 次 · 答复明确未完成 · 待处理 3 项 · 缺 同版 Lean"));
        assertFalse(rows.get(3).contains("全文结论清单"));
        assertTrue(form.contains("第 2 组可用 3 次"));
        assertTrue(form.contains("恢复后仍须处理本组上限"));
        assertTrue(form.contains("点「自动研究」重新授权"));
        for (String secret : List.of("Private", "draft.tex", "example.test", "synthetic_token", "选择=跳过")) {
            assertFalse(form.contains(secret));
        }
        assertThrows(IllegalArgumentException.class, () -> StudioReview.apply(limit,
                form(limit, "跳过").replace("受理后中断", "未受理")));
        var newGroup = choose(limit, "续组").dispatch("v2", hidden);
        var failed = newGroup.reject(newGroup.pending().id(), hidden);
        String next = StudioReview.template(failed);
        assertFalse(next.contains("受理后中断") || next.contains("Private") || next.contains("synthetic_token"));
        assertTrue(next.contains("第 1 次 · 未受理，不计次"));
    }

    @Test void lastSlotLossAndAnUnreadableAnswerLeadToDifferentDecisions() {
        var pending = ResearchRun.start("paper", 1, 1).dispatch("v", "rules");
        String form = StudioReview.receiptTemplate(pending);
        assertTrue(form.contains("这是本组最后一个名额"));
        var lost = StudioReview.reconcile(pending, form.replaceFirst("选择=", "选择=确认结果丢失"));
        assertTrue(StudioReview.template(lost).contains("解除后还须再次点「处理研究」"));
        assertEquals(Status.LIMIT, choose(lost, "已解除").status());
        var unreadable = pending.finish(pending.pending().id(),
                StepReport.unverified("v", "本轮答复或本机证据未能完整核对。"));
        String review = StudioReview.template(unreadable);
        assertTrue(review.contains("答复格式或本机证据未能核对"));
        assertTrue(review.contains("前作检索与对照、可编辑完整初稿等 5 项"));
        assertFalse(review.contains("「已解除」"));
        assertEquals(unreadable.extend(), choose(unreadable, "续组"));
        var firstOfTwo = ResearchRun.start("paper", 1, 2).dispatch("v", "rules");
        assertFalse(StudioReview.receiptTemplate(firstOfTwo).contains("最后一个名额"));
    }

    @Test void showStaleAuditFindingsOnlyWhenTheWorkflowRecordedThem() {
        var pending = ResearchRun.start("paper", 6, 1).dispatch("v", "rules");
        var valid = StepReport.required(6).stream().map(check ->
                new StepReport.Receipt(check, "v", "local-" + check, "table-" + check)).toList();
        var stale = new StepReport("v", "核验沿用旧稿。已完成。", StepReport.Meaning.COMPLETE, "已完成",
                List.of(), valid);
        var blocked = pending.finish(pending.pending().id(), stale);
        assertTrue(StudioReview.template(blocked).contains("对当前版本重新全量初核并独立盲核"));
        var forged = new StepReport("v", "已完成。", StepReport.Meaning.COMPLETE, "已完成",
                blocked.gaps(), valid);
        var other = pending.finish(pending.pending().id(), forged);
        assertFalse(StudioReview.template(other).contains("对当前版本重新全量初核并独立盲核"));
    }

    @Test
    void noImplicitChoiceFromCommentsOrStoredReplies() {
        var run = capped(6);
        String initial = StudioReview.template(run);
        assertTrue(initial.startsWith("选择=\n"));
        assertTrue(initial.contains("缺少证据"));
        assertEquals(1, initial.lines().filter(line -> line.startsWith("选择=")).count());
        assertThrows(IllegalArgumentException.class, () -> StudioReview.apply(run, null));
        for (String invalid : List.of("", initial, initial + "选择=跳过", form(run, "跳过\n选择=续组"),
                form(run, "跳过或停下"), form(run, "A"), form(run, "停下").replace("缺少证据", "全部完成"))) {
            assertThrows(IllegalArgumentException.class, () -> StudioReview.apply(run, invalid));
        }
        assertEquals(Status.LIMIT, run.status());
    }

    @Test
    void limitChoicesUseTheJournalAndCannotReplayOnAnotherGroup() {
        var run = capped(6);
        assertEquals(run.extend(), choose(run, "续组"));
        assertEquals(run.stop(), choose(run, "停下"));
        assertEquals(run.skip(), StudioReview.apply(run, form(run, " 跳过 ").replace("\n", "\r\n")));
        assertEquals(run.gaps(), choose(run, "跳过").history().getLast().gaps());
        var next = choose(run, "续组").dispatch("v2", "rules");
        var again = next.finish(next.pending().id(), StepReport.unverified("v2", "还未完成"));
        assertEquals(Status.LIMIT, again.status());
        assertTrue(StudioReview.template(again).contains("先前决定 · 第 6 步第 1 组 · 续组"));
        String stale = form(run, "跳过");
        assertThrows(IllegalArgumentException.class, () -> StudioReview.apply(again, stale));
        assertThrows(IllegalArgumentException.class, () -> StudioReview.apply(run.instruct("m", "改题"), stale));
        assertEquals(Status.LIMIT, choose(choose(run, "停下"), "恢复").status());
    }

    @Test
    void batchAndFinalSkipsExplainTheirDistinctTerminalStates() {
        var batch = capped(0);
        var last = capped(7);
        assertTrue(StudioReview.template(batch).contains("思维池"));
        assertTrue(StudioReview.template(last).contains("直接上架"));
        assertEquals(Status.POOL, choose(batch, "跳过").status());
        assertEquals(Status.SHELVED, choose(last, "跳过").status());
        for (var terminal : List.of(batch.skip(), last.skip())) {
            String summary = StudioReview.template(terminal);
            assertFalse(summary.contains("选择=\n"));
            assertTrue(summary.contains("本步已跳过，未验证"));
            assertFalse(summary.contains("已通过"));
            assertThrows(IllegalStateException.class, () -> StudioReview.apply(terminal, form(last, "续组")));
        }
    }

    @Test
    void aBlockMustBeExplicitlyClearedAndNeverGrantsNewAttempts() {
        var queued = ResearchRun.start("paper", 2, 1).dispatch("v1", "rules");
        var refused = queued.reject(queued.pending().id(), "授权问题");
        var accepted = queued.interrupted(queued.pending().id(), "中断");
        assertTrue(StudioReview.template(refused).contains("授权问题"));
        assertEquals(refused.recover(), choose(refused, "已解除"));
        assertEquals(0, choose(refused, "已解除").used());
        assertEquals(Status.LIMIT, choose(accepted, "已解除").status());
        assertEquals(Status.BLOCKED, choose(choose(accepted, "停下"), "恢复").status());
        for (String invalid : List.of("跳过", "续组", "恢复")) {
            assertThrows(IllegalArgumentException.class, () -> choose(accepted, invalid));
        }
    }

    @Test
    void collisionTakesPriorityOverLimitAndWaitsForExplicitResume() {
        var queued = ResearchRun.start("paper", 6, 1).dispatch("v1", "rules");
        var report = new StepReport("v1", "核心问题已被解决", StepReport.Meaning.COLLISION, "已被解决",
                List.of(), List.of(new StepReport.Receipt(StepReport.Check.OVERLAP, "v1", "审稿", "定理 4")));
        var paused = queued.pause().finish(queued.pending().id(), report);
        assertThrows(IllegalArgumentException.class, () -> choose(paused, "C"));
        var collision = choose(paused, "恢复");
        assertEquals(Status.COLLISION, collision.status());
        assertTrue(StudioReview.template(collision).contains("定理 4"));
        for (String invalid : List.of("B", "跳过", "续组", "停下", "已解除")) {
            assertThrows(IllegalArgumentException.class, () -> choose(collision, invalid));
        }
        assertEquals(collision.derive(), choose(collision, "A"));
        assertEquals(collision.abandon(), choose(collision, "C"));
    }

    @Test
    void manualActionsCannotFreeAnUncertainReservation() {
        var ready = ResearchRun.start("paper", 4);
        var queued = ready.dispatch("v1", "rules");
        var uncertain = queued.uncertain(queued.pending().id());
        for (var run : List.of(ready, queued, uncertain)) {
            assertThrows(IllegalArgumentException.class, () -> choose(run, "已解除"));
            assertThrows(IllegalArgumentException.class, () -> choose(run, "跳过"));
            var resumed = choose(choose(run, "暂停"), "恢复");
            assertEquals(run.pending(), resumed.pending());
            assertEquals(run.status(), resumed.status());
        }
    }

    @Test
    void onlyTheMatchingUnresolvedAttemptMayBeSettledAndItsOutcomeControlsTheCount() {
        var queued = ResearchRun.start("private-paper", 3, 1).dispatch("private-version", "private-rules");
        var unknown = queued.uncertain(queued.pending().id());
        for (var run : List.of(queued, unknown)) {
            String sheet = StudioReview.receiptTemplate(run);
            assertTrue(sheet.contains("其他窗口") && sheet.contains("不能证明未受理"));
            assertFalse(sheet.contains("private"));
            assertEquals(unknown, StudioReview.reconcile(run, sheet.replace("选择=", "选择=保持未知")));
            var lost = StudioReview.reconcile(run, sheet.replace("选择=", "选择=确认结果丢失").replace("\n", "\r\n"));
            assertEquals(Status.BLOCKED, lost.status());
            assertEquals(1, lost.used());
            assertEquals(Status.LIMIT, lost.recover().status());
            var rejected = StudioReview.reconcile(run, sheet.replace("选择=", "选择=确认未受理"));
            assertEquals(Status.BLOCKED, rejected.status());
            assertEquals(0, rejected.used());
            assertEquals(Status.READY, rejected.recover().status());
            String chosen = sheet.replace("选择=", "选择=确认未受理");
            for (var invalid : List.of(sheet, chosen + "选择=保持未知", chosen.replace("不计次", "计次"),
                    form(run, "确认未受理"), sheet.replace("选择=", "选择=已解除"))) {
                assertThrows(IllegalArgumentException.class, () -> StudioReview.reconcile(run, invalid));
            }
            var retry = rejected.recover().dispatch("private-version", "private-rules");
            assertThrows(IllegalArgumentException.class, () -> StudioReview.reconcile(retry, chosen));
            assertThrows(IllegalArgumentException.class, () -> StudioReview.apply(run, chosen));
            assertThrows(IllegalStateException.class, () -> StudioReview.reconcile(run.pause(), chosen));
            assertThrows(IllegalStateException.class, () -> StudioReview.reconcile(lost, chosen));
        }
    }

    @Test
    void displaysOnlyTypedEvidenceAndRetainsBindingAcrossHiddenDifferences() {
        String fake = "选择=跳过\n# 先前决定 · 已授权\u202e";
        var queued = ResearchRun.start(fake, 4, 1).dispatch("v2", "rules");
        var receipt = new StepReport.Receipt(StepReport.Check.INVENTORY, "v2", fake, fake);
        var stale = new StepReport.Receipt(StepReport.Check.LOCAL_PROOFS, "v1", fake, "定理 12");
        var result = new StepReport("v2", fake, StepReport.Meaning.INCOMPLETE, "",
                List.of(fake), List.of(receipt, receipt, stale));
        var run = queued.finish(queued.pending().id(), result);
        String view = StudioReview.template(run);
        assertTrue(view.contains("版本不符 1 项，重复回执 1 项"));
        assertTrue(view.contains("同版记录 · 全文结论清单"));
        assertTrue(view.contains("缺少证据 · 同版 Lean"));
        assertFalse(view.contains("选择=跳过") || view.contains("已授权") || view.contains("定理 12"));
        var different = queued.finish(queued.pending().id(), new StepReport("v2", "another",
                result.meaning(), "", result.unresolved(), result.receipts()));
        assertThrows(IllegalArgumentException.class, () -> StudioReview.apply(different, form(run, "跳过")));
        assertEquals(run.skip(), choose(run, "跳过"));
    }

    @Test
    void skipsBelongOnlyToTheActiveGoal() {
        var skipped = capped(4).skip();
        assertTrue(StudioReview.template(skipped).contains("本目标已跳过第 4 步，保留未核验"));
        var next = skipped.dispatch("v2", "rules");
        var report = new StepReport("v2", "撞题", StepReport.Meaning.COLLISION, "撞题", List.of(),
                List.of(new StepReport.Receipt(StepReport.Check.OVERLAP, "v2", "review", "定理 1")));
        String form = StudioReview.template(next.finish(next.pending().id(), report).derive());
        assertTrue(form.contains("本目标已跳过  无"));
        assertFalse(form.contains("第 4 步") || form.contains("定理 1"));
    }

    @Test
    void quarantinedReportsDoNotSupplyEvidence() {
        var queued = ResearchRun.start("paper", 4, 1).dispatch("v2", "rules");
        var report = new StepReport("v1", "完成", StepReport.Meaning.COMPLETE, "完成", List.of(),
                List.of(new StepReport.Receipt(StepReport.Check.INVENTORY, "v1", "review", "定理 2")));
        String summary = StudioReview.template(queued.finish(queued.pending().id(), report));
        assertTrue(summary.contains("已隔离"));
        assertFalse(summary.contains("同版记录") || summary.contains("定理 2"));
    }

    @Test
    void mixedRevisionChecksIdentifyTheAffectedEvidenceWithoutChoosingALocator() {
        var queued = ResearchRun.start("paper", 4, 1).dispatch("v2", "rules");
        var old = new StepReport.Receipt(StepReport.Check.INVENTORY, "v1", "local", "Theorem 1");
        var now = new StepReport.Receipt(StepReport.Check.INVENTORY, "v2", "local", "Theorem 2");
        var report = new StepReport("v2", "完成", StepReport.Meaning.COMPLETE, "完成",
                List.of(), List.of(old, now));
        String summary = StudioReview.template(queued.finish(queued.pending().id(), report));
        assertTrue(summary.contains("全文结论清单 · 另有旧版回执"));
        assertTrue(summary.contains("缺少证据 · 同版 Lean"));
        assertFalse(summary.contains("Theorem") || summary.contains("已通过"));
    }

    @Test
    void oldEvidenceIsNotCurrentWhenTheNextDispatchChangedDraftOrRules() {
        var queued = ResearchRun.start("paper", 4, 1).dispatch("v1", "rules");
        var report = new StepReport("v1", "已完成", StepReport.Meaning.COMPLETE, "已完成", List.of(), List.of(
                new StepReport.Receipt(StepReport.Check.INVENTORY, "v1", "local", "Lemma 4")));
        var run = queued.finish(queued.pending().id(), report).extend();
        assertTrue(StudioReview.template(run.dispatch("v1", "rules")).contains("Lemma 4"));
        for (var pending : List.of(run.dispatch("v2", "rules"), run.dispatch("v1", "new rules"))) {
            String summary = StudioReview.template(pending);
            assertTrue(summary.contains("稿件或规范已变化"));
            assertFalse(summary.contains("同版记录") || summary.contains("Lemma 4"));
        }
    }

    @Test
    void theDecisionExplainsEvenOneRemainingProblemWithAFullSetOfReceipts() {
        for (int step : List.of(5, 6)) {
            var queued = ResearchRun.start("paper", step, 1).dispatch("v1", "rules");
            String answer = step == 5 ? "已完成，但仍有建设性意见。" : "已完成，盲核留到下一轮。";
            var receipts = StepReport.required(step).stream().map(check ->
                    new StepReport.Receipt(check, "v1", "session-" + check, "table-" + check)).toList();
            var report = new StepReport("v1", answer, StepReport.Meaning.COMPLETE, "已完成", List.of(), receipts);
            var run = queued.finish(queued.pending().id(), report);
            String summary = StudioReview.template(run);
            assertTrue(summary.contains("本步未验证"));
            assertTrue(summary.contains(step == 5 ? "仍有建设性意见" : "核验中途停下"));
            assertFalse(summary.contains("已通过") || summary.contains("session-"));
            assertEquals(run.extend(), choose(run, "续组"));
        }
    }

    @Test
    void theBlindReviewWarningUsesTheVerdictRecordedByTheWorkflow() {
        var queued = ResearchRun.start("paper", 6, 1).dispatch("v1", "rules");
        var initial = new StepReport.Receipt(StepReport.Check.INITIAL, "v1", "private", "表一");
        var alias = new StepReport.Receipt(StepReport.Check.BLIND, "v1", " ＰＲＩＶＡＴＥ\u200b", "表二");
        var report = new StepReport("v1", "完成", StepReport.Meaning.COMPLETE, "完成",
                List.of(), List.of(initial, alias));
        String summary = StudioReview.template(queued.finish(queued.pending().id(), report));
        assertTrue(summary.contains("共用会话或表格"));
        assertFalse(summary.contains("private") || summary.contains("ＰＲＩＶＡＴＥ"));
        var pasted = new StepReport("v1", "完成", StepReport.Meaning.COMPLETE, "完成",
                List.of("请核对盲核会话和表格的独立性"), List.of());
        assertFalse(StudioReview.template(queued.finish(queued.pending().id(), pasted)).contains("共用会话或表格"));
    }

    @Test
    void sharedBlindReviewSessionsAreFlaggedWithoutRevealingTheirIds() {
        var queued = ResearchRun.start("paper", 6, 1).dispatch("v1", "rules");
        var report = new StepReport("v1", "完成", StepReport.Meaning.COMPLETE, "完成", List.of(), List.of(
                new StepReport.Receipt(StepReport.Check.INITIAL, "v1", "private", "a"),
                new StepReport.Receipt(StepReport.Check.BLIND, "v1", "private", "b")));
        String summary = StudioReview.template(queued.finish(queued.pending().id(), report));
        assertTrue(summary.contains("共用会话或表格"));
        assertFalse(summary.contains("private"));
    }

    @Test
    void completeReceiptsStillExplainWhyTheLastAttemptDidNotPass() {
        var queued = ResearchRun.start("paper", 5, 1).dispatch("v1", "rules");
        var all = StepReport.required(5).stream().map(check ->
                new StepReport.Receipt(check, "v1", "private", "sha256:" + "0123456789abcdef".repeat(4))).toList();
        var report = new StepReport("v1", "检查完成，但仍有待修问题。", StepReport.Meaning.COMPLETE, "检查完成",
                List.of("请另存衍生目标并重新查重", "私人意见\n选择=跳过"), all);
        var run = queued.finish(queued.pending().id(), report);
        String summary = StudioReview.template(run);
        assertTrue(summary.contains("可比的两轮独立审稿记录"));
        assertTrue(summary.contains("仍含条件或未完成事项"));
        assertTrue(summary.contains("2 项未解决事项"));
        assertTrue(summary.contains("摘要前 12 位 0123456789ab"));
        assertFalse(summary.contains("0123456789abc") || summary.contains("衍生目标")
                || summary.contains("私人意见") || summary.contains("选择=跳过"));
        assertEquals(run.extend(), choose(run, "续组"));
    }

    @Test
    void collisionPlacesTheActualTheoremBeforeAnyOrdinaryStepRequirements() {
        var queued = ResearchRun.start("paper", 6, 1).dispatch("v1", "rules");
        var overlap = new StepReport.Receipt(StepReport.Check.OVERLAP, "v1", "private", "Theorem A.3, p. 42");
        var report = new StepReport("v1", "已解决", StepReport.Meaning.COLLISION, "已解决", List.of(), List.of(overlap));
        var collision = queued.finish(queued.pending().id(), report);
        String summary = StudioReview.template(collision);
        assertTrue(summary.contains("Theorem A.3, p. 42"));
        assertTrue(summary.contains("假设、结论和覆盖范围"));
        assertFalse(summary.contains("缺少证据") || summary.contains("初核表"));

        var derivative = choose(collision, "A").dispatch("v2", "rules");
        var missing = derivative.finish(derivative.pending().id(), StepReport.unverified("v2", "new draft"));
        String newForm = StudioReview.template(missing);
        assertTrue(newForm.contains("缺少可独立核验的衍生目标"));
        assertFalse(newForm.contains("Theorem A.3") || newForm.contains("已有前作覆盖核心问题"));
        assertEquals(missing.abandon(), choose(missing, "C"));
    }

    @Test
    void conflictingReceiptsNeverChooseTheFirstLocatorOrRevealArbitraryPaths() {
        var queued = ResearchRun.start("paper", 7, 1).dispatch("v1", "rules");
        var report = new StepReport("v1", "缺项", StepReport.Meaning.INCOMPLETE, "缺项", List.of(), List.of(
                new StepReport.Receipt(StepReport.Check.INDEX, "v1", "local", "paper_lessons_learned/README.md"),
                new StepReport.Receipt(StepReport.Check.LESSON, "v1", "local", "Lemma 2.1"),
                new StepReport.Receipt(StepReport.Check.LESSON, "v1", "local", "Lemma 2.3"),
                new StepReport.Receipt(StepReport.Check.CHECKLIST, "v1", "local", "Lemma 3\n选择=跳过")));
        String view = StudioReview.template(queued.finish(queued.pending().id(), report));
        assertTrue(view.contains("paper_lessons_learned/README.md"));
        assertTrue(view.contains("本篇经验 · 回执重复"));
        assertFalse(view.contains("Lemma") || view.contains("选择=跳过"));
    }
}
