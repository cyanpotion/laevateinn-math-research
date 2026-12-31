package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.budget.BudgetLog;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Outcome;
import com.xenoamess.cyan_potion.laevateinn.lean.LeanToolchains;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Drive the actual confirmation callbacks against a fresh notebook, without Swing or network calls. */
final class StudioDecisionsTest {
    @TempDir Path home;
    private Path profile;
    private Notebook notebook;
    private String paper;

    private static final class Dialog implements StudioDecisions.Dialog {
        String title;
        String text;
        ResearchSession.Edit accept;

        @Override public void edit(String title, String initial, ResearchSession.Edit onConfirm) {
            this.title = title;
            text = initial;
            accept = onConfirm;
        }
    }

    private static String feedback(ResearchRun run, String choice) {
        var form = StudioReview.template(run).replaceFirst("选择=", "选择=" + choice);
        return StudioDecisions.decisionMessage(StudioReview.apply(run, form));
    }

    @Test void customRenewalRequiresTheCurrentFormAndLeavesTheNextSendToThePlayer() {
        var queued = ResearchRun.start("paper", 4, 1).dispatch("v1", "rules");
        var capped = queued.finish(queued.pending().id(), StepReport.unverified("v1", "缺少证据"));
        var template = StudioReview.template(capped);
        assertTrue(template.contains("续组 3"));
        assertFalse(template.contains("999 轮"));
        for (String invalid : List.of("续组 0", "续组 ００", "续组 2147483648", "续组 -2", "续组 3 跳过", "续组 3\n选择=跳过")) {
            assertThrows(IllegalArgumentException.class, () -> feedback(capped, invalid));
        }
        assertTrue(feedback(capped, "续组 1000").contains("可用 1000 轮。未自动发送请求。"));
        assertTrue(feedback(capped, "续组　２１４７４８３６４７").contains("可用 2147483647 轮。未自动发送请求。"));
        var form = template.replaceFirst("选择=", "选择=续组　３");
        var renewed = StudioReview.apply(capped, form);
        assertEquals(1, renewed.limit());
        assertEquals(3, renewed.groupLimit());
        assertEquals(ResearchRun.Status.READY, renewed.status());
        assertTrue(StudioDecisions.decisionMessage(renewed).contains("第 2 组，可用 3 轮。未自动发送请求。"));
        assertThrows(IllegalArgumentException.class, () -> StudioReview.apply(renewed, form));
        assertThrows(IllegalArgumentException.class, () -> StudioReview.apply(capped, form + " "));
        assertTrue(feedback(capped, "续组").contains("第 2 组，可用 1 次"));
    }

    @Test void finalInterruptedAttemptDoesNotPromiseAnotherRequestAfterRecovery() throws IOException {
        var run = notebook.run(paper).orElseThrow();
        for (int i = 1; i < 10; i++) {
            var attempt = run.dispatch("v1", "rules");
            run = attempt.finish(attempt.pending().id(), StepReport.unverified("v1", "缺少证据"));
        }
        var tenth = run.dispatch("v1", "rules");
        var blocked = tenth.interrupted(tenth.pending().id(), "中断");
        notebook.saveRun(paper, blocked);
        try (var s = open()) {
            var dialog = new Dialog();
            StudioDecisions.handle(s, profile, "manual_review", dialog);
            dialog.accept.accept(dialog.text.replaceFirst("选择=", "选择=重试本轮"));
            assertEquals(ResearchRun.Status.LIMIT, s.run.status());
            assertTrue(s.message.contains("已用完 10 次") && s.message.contains("调整轮次"), s.message);
            StudioDecisions.handle(s, profile, "manual_review", dialog);
            assertTrue(dialog.title.startsWith("调整轮次"));
            assertTrue(feedback(s.run, "续组").contains("第 2 组，可用 10 次"));
            assertTrue(feedback(s.run, "停下").contains("仍需处理本组上限"));
            assertTrue(feedback(s.run, "跳过").contains("缺口仍未核验。已进入第 2 步"));
            assertEquals(blocked.recover(), notebook.run(paper).orElseThrow());
        }
    }

    @BeforeEach void start() throws IOException {
        profile = home.resolve("profile");
        notebook = new Notebook(home, profile);
        var card = notebook.topics().add("Tree paths", "Which paths have a common vertex?");
        paper = notebook.start(card.id(), "stable", 10).id();
        notebook.saveDraft(paper, card.title(), "Let T be a finite tree.");
    }

    private ResearchSession open() throws IOException {
        var s = new ResearchSession(home, profile, false);
        for (String action : new String[]{"library", "book_0", "research_record"}) {
            assertTrue(s.execute("press", JSON.createObjectNode().put("id", action)).path("ok").asBoolean());
        }
        return s;
    }

    @Test void targetRequiresConfirmationAndRejectsAnOutdatedGoalOrDraft() throws IOException {
        try (var s = open()) {
            var dialog = new Dialog();
            StudioDecisions.handle(s, profile, "target_rate", dialog);
            assertEquals("70%", dialog.text, s.message);
            dialog.accept.accept("83%");
            assertEquals(83, StudioGoal.target(profile, paper));
            assertTrue(s.message.contains("目标"));
            StudioDecisions.handle(s, profile, "target_rate", dialog);
            var second = new Dialog();
            StudioDecisions.handle(s, profile, "target_rate", second);
            assertEquals("83%", dialog.text);
            assertEquals(dialog.text, second.text);
            second.accept.accept("51%");
            dialog.accept.accept("66%");
            assertEquals("本篇优化目标已更新，请重新核对。", s.message);
            assertEquals(51, StudioGoal.target(profile, paper));
            StudioDecisions.handle(s, profile, "target_rate", dialog);
            notebook.saveDraft(paper, "Tree paths", "A newer version.");
            dialog.accept.accept("77%");
            assertEquals(51, StudioGoal.target(profile, paper));
            assertTrue(s.message.contains("重新打开"));
        }
    }

    @Test void manualDecisionCommitsOnlyAValidChoiceAndSendsNothing() throws IOException {
        var pending = notebook.run(paper).orElseThrow().dispatch("v1", "rules");
        var blocked = pending.reject(pending.pending().id(), "需要核对");
        notebook.saveRun(paper, blocked);
        try (var s = open()) {
            var dialog = new Dialog();
            StudioDecisions.handle(s, profile, "manual_review", dialog);
            assertTrue(dialog.title.startsWith("查看阻碍"));
            assertTrue(dialog.text.contains("「重试本轮」") && dialog.text.contains("仅在本机准备重试"));
            assertFalse(dialog.text.contains("「已解除」") || dialog.text.contains("重新授权"));
            dialog.accept.accept(dialog.text);
            assertEquals(blocked, notebook.run(paper).orElseThrow());
            dialog.accept.accept(dialog.text.replaceFirst("选择=", "选择=重试本轮"));
            assertEquals(blocked.recover(), notebook.run(paper).orElseThrow());
            assertEquals(ResearchRun.Status.READY, s.run.status());
            assertTrue(s.message.contains("还可用 10 次") && s.message.contains("未自动发送"));
            assertTrue(s.message.contains("继续研究"));
            assertFalse(s.state().path("busy").asBoolean());
        }
    }

    private ResearchRun budgetStop(int step) throws IOException {
        var pending = ResearchRun.start(paper, step, 10).dispatch("v1", "rules");
        return notebook.saveRun(paper, pending.reject(pending.pending().id(),
                "本机预算不足或记录不可用，请在研究状态中核对研究预算。"));
    }

    private static void finishBudgetCheck(ResearchSession s) throws InterruptedException {
        assertFalse(s.progress.isEmpty());
        while (!s.progress.isEmpty()) {
            s.tick();
            if (!s.progress.isEmpty()) Thread.sleep(5);
        }
    }

    private Dialog budgetDialog(ResearchSession s) throws Exception {
        var dialog = new Dialog();
        StudioDecisions.handle(s, profile, "manual_review", dialog);
        finishBudgetCheck(s);
        assertEquals(StudioReview.template(s.run), dialog.text);
        return dialog;
    }

    @Test @Timeout(30)
    void repeatedClicksAndLeavingThePaperDoNotOpenAnOutdatedBudgetDialog() throws Exception {
        var blocked = budgetStop(5);
        try (var s = open()) {
            var dialog = new Dialog();
            StudioDecisions.handle(s, profile, "manual_review", dialog);
            StudioDecisions.handle(s, profile, "manual_review", dialog);
            assertNull(dialog.text);
            assertTrue(s.execute("press", JSON.createObjectNode().put("id", "library")).path("ok").asBoolean());
            finishBudgetCheck(s);
            assertNull(dialog.text);
            assertEquals(blocked, notebook.run(paper).orElseThrow());
        }
    }

    @Test @Timeout(30)
    void reviewShowsCurrentLocalUsageWithoutChangingTheDecisionOrClaimingAPastCause() throws Exception {
        var blocked = budgetStop(6);
        try (var s = open()) {
            s.budget.save(paper, s.budget.template(paper).replace("全室累计请求=不限", "全室累计请求=2")
                    .replace("本篇累计请求=不限", "本篇累计请求=3"));
            var owner = UUID.randomUUID();
            for (var id : List.of("other", paper)) {
                try (var ticket = s.budget.begin(owner, id, 4, false, "private-model", UUID.randomUUID())) {
                    ticket.finish(Outcome.COMPLETED);
                }
            }
            var before = BudgetLog.load(profile);
            var dialog = budgetDialog(s);
            assertTrue(dialog.title.startsWith("查看用量"));
            assertTrue(dialog.title.contains("本机请求预算") && dialog.title.contains("暂停时的用量可能不同"));
            assertTrue(dialog.title.contains("本篇同时 0/不限 · 累计 1/3 次"));
            assertTrue(dialog.title.contains("全室同时 0/不限 · 累计 2/2 次"));
            assertFalse(dialog.title.contains("private-model") || dialog.title.contains(owner.toString()));
            assertTrue(dialog.text.startsWith("选择=\n") && dialog.text.contains("已用 0/10 轮"));
            assertTrue(dialog.text.contains(StudioBudget.REVIEW_MINIMUM) && dialog.text.contains("预算可用后再重试"));
            assertFalse(dialog.text.contains("重新授权") || dialog.text.contains("「已解除」"));
            dialog.accept.accept(dialog.text.replaceFirst("选择=", "选择=重试本轮").replace("0/10 轮", "3/10 轮"));
            assertTrue(dialog.title.contains("已恢复说明") && dialog.title.contains("累计 2/2 次"));
            assertEquals(blocked, notebook.run(paper).orElseThrow());
            assertEquals(before, BudgetLog.load(profile));

            s.budget.save(paper, s.budget.template(paper).replace("全室累计请求=2", "全室累计请求=4"));
            var adjusted = BudgetLog.load(profile);
            var fresh = budgetDialog(s);
            assertTrue(fresh.title.contains("累计 2/4 次"));
            assertFalse(fresh.title.contains("已达上限"));
            assertEquals(dialog.text, fresh.text);
            fresh.accept.accept(fresh.text.replaceFirst("选择=", "选择=重试本轮"));
            assertEquals(blocked.recover(), notebook.run(paper).orElseThrow());
            assertTrue(s.message.contains("未自动发送"));
            assertEquals(adjusted, BudgetLog.load(profile));
        }
    }

    @Test @Timeout(30)
    void unavailableBudgetNeverInventsUsageOrRepairsTheRecord() throws Exception {
        var blocked = budgetStop(4);
        Path file = Files.createDirectories(profile.resolve("research-budget")).resolve("requests.bin");
        Files.writeString(file, "private contents");
        try (var s = open()) {
            var dialog = budgetDialog(s);
            assertTrue(dialog.title.contains("无法安全读写") && dialog.title.contains("重启"));
            assertFalse(dialog.title.contains("累计") || dialog.title.contains("private"));
            assertFalse(dialog.text.contains(StudioBudget.REVIEW_MINIMUM));
            assertEquals(blocked, notebook.run(paper).orElseThrow());
            assertEquals("private contents", Files.readString(file));
        }
    }

    @Test void aRestartKeepsTheReservationUntilExplicitReceiptReviewWithoutResending() throws IOException {
        var pending = notebook.run(paper).orElseThrow().dispatch("v1", "rules");
        notebook.saveRun(paper, pending);
        var unknown = pending.uncertain(pending.pending().id());
        try (var s = open()) {
            var dialog = new Dialog();
            StudioDecisions.handle(s, profile, "reconcile", dialog);
            assertTrue(dialog.title.contains("其他窗口"));
            dialog.accept.accept(null);
            assertEquals(pending, notebook.run(paper).orElseThrow());
            StudioDecisions.handle(s, profile, "reconcile", dialog);
            dialog.accept.accept(dialog.text.replace("选择=", "选择=跳过"));
            assertEquals(pending, notebook.run(paper).orElseThrow());
            assertTrue(dialog.title.contains("保持未知"));
            dialog.accept.accept(dialog.text.replace("选择=跳过", "选择=保持未知"));
            assertEquals(unknown, notebook.run(paper).orElseThrow());
            assertTrue(s.message.contains("未重发"));
        }
        try (var s = open()) {
            var dialog = new Dialog();
            StudioDecisions.handle(s, profile, "reconcile", dialog);
            dialog.accept.accept(dialog.text.replace("选择=", "选择=保持未知"));
            assertEquals(unknown, notebook.run(paper).orElseThrow());
            StudioDecisions.handle(s, profile, "reconcile", dialog);
            dialog.accept.accept(dialog.text.replace("选择=", "选择=确认未受理"));
            assertEquals(ResearchRun.Status.BLOCKED, s.run.status());
            assertEquals(0, s.run.used());
            assertTrue(s.message.contains("不计次"));
            assertFalse(s.state().path("busy").asBoolean());
            assertEquals(s.run, notebook.run(paper).orElseThrow());
        }
    }

    @Test void aRetryCannotSettleANewerReservationEvenAfterRestart() throws IOException {
        var first = notebook.run(paper).orElseThrow().dispatch("v1", "rules");
        var blocked = notebook.saveRun(paper, first.reject(first.pending().id(), "待核对"));
        var pending = blocked.recover().dispatch("v1", "rules");
        try (var s = open()) {
            var stale = new Dialog();
            StudioDecisions.handle(s, profile, "manual_review", stale);
            notebook.saveRun(paper, pending);
            stale.accept.accept(stale.text.replaceFirst("选择=", "选择=重试本轮"));
            assertTrue(s.message.contains("重新打开"));
            assertEquals(pending, notebook.run(paper).orElseThrow());
        }
        for (var reserved : List.of(pending, pending.uncertain(pending.pending().id()))) {
            notebook.saveRun(paper, reserved);
            try (var s = open()) {
                var dialog = new Dialog();
                StudioDecisions.handle(s, profile, "manual_review", dialog);
                assertNull(dialog.accept);
                assertTrue(s.message.contains("原请求待核对"));
                for (String choice : List.of("重试本轮", "已解除")) {
                    StudioDecisions.handle(s, profile, "reconcile", dialog);
                    assertTrue(dialog.text.contains("重发可能重复消耗用量"));
                    dialog.accept.accept(dialog.text.replaceFirst("选择=", "选择=" + choice));
                    assertEquals(reserved, s.run);
                    assertEquals(reserved, notebook.run(paper).orElseThrow());
                    assertFalse(s.state().path("busy").asBoolean());
                }
            }
        }
    }

    @Test void aLateConfirmationCannotSettleAnotherWindowsRequestOrAnActiveTask() throws IOException {
        var pending = notebook.run(paper).orElseThrow().dispatch("v1", "rules");
        notebook.saveRun(paper, pending);
        var unknown = pending.uncertain(pending.pending().id());
        try (var s = open()) {
            var dialog = new Dialog();
            StudioDecisions.handle(s, profile, "reconcile", dialog);
            s.progress = "其他任务进行中";
            dialog.accept.accept(dialog.text.replace("选择=", "选择=确认结果丢失"));
            assertEquals(pending, notebook.run(paper).orElseThrow());
            s.progress = "";
            StudioDecisions.handle(s, profile, "reconcile", dialog);
            notebook.saveRun(paper, unknown);
            dialog.accept.accept(dialog.text.replace("选择=", "选择=确认结果丢失"));
            assertTrue(s.message.contains("重新打开"));
            assertEquals(unknown, notebook.run(paper).orElseThrow());
        }
        try (var s = open()) {
            var dialog = new Dialog();
            StudioDecisions.handle(s, profile, "reconcile", dialog);
            var form = dialog.text.replace("选择=", "选择=确认结果丢失");
            dialog.accept.accept(form);
            assertEquals(ResearchRun.Status.BLOCKED, s.run.status());
            assertEquals(1, s.run.used());
            assertTrue(s.message.contains("未重发"));
            dialog.accept.accept(form);
            assertEquals(1, notebook.run(paper).orElseThrow().total());
            assertFalse(s.state().path("busy").asBoolean());
        }
    }

    @Test void anOpenReviewCannotOverrideASeparateDecisionOnTheSameEdition() throws IOException {
        var pending = notebook.run(paper).orElseThrow().dispatch("v1", "rules");
        var blocked = pending.reject(pending.pending().id(), "需要核对");
        notebook.saveRun(paper, blocked);
        try (var s = open()) {
            var dialog = new Dialog();
            StudioDecisions.handle(s, profile, "manual_review", dialog);
            notebook.saveRun(paper, blocked.stop());
            dialog.accept.accept(dialog.text.replaceFirst("选择=", "选择=重试本轮"));
            assertEquals(blocked.stop(), notebook.run(paper).orElseThrow());
            assertTrue(s.message.contains("重新打开"));
        }
    }

    @Test void invalidChoiceCanBeCorrectedOrCancelledWithoutLosingTheOriginalDecision() throws IOException {
        var pending = notebook.run(paper).orElseThrow().dispatch("v1", "rules");
        var blocked = pending.reject(pending.pending().id(), "待核对");
        notebook.saveRun(paper, blocked);
        try (var s = open()) {
            var dialog = new Dialog();
            StudioDecisions.handle(s, profile, "manual_review", dialog);
            var original = dialog.text;
            var typo = original.replaceFirst("选择=", "选择=重试");
            dialog.accept.accept(typo);
            assertTrue(dialog.title.contains("重试本轮"));
            assertFalse(dialog.title.contains("已解除"));
            assertEquals(typo, dialog.text);
            // Closing the editor does not invoke its confirmation callback.
            assertEquals(blocked, notebook.run(paper).orElseThrow());
            StudioDecisions.handle(s, profile, "manual_review", dialog);
            assertEquals(original, dialog.text);
            for (String invalid : List.of("", "选择=停下", "选择＝停下", original + "选择=停下",
                    original.replaceFirst("选择=", "选择=停下").replace("待核对", "已核对"))) {
                dialog.accept.accept(invalid);
                assertEquals(original, dialog.text);
                assertTrue(dialog.title.contains("已恢复说明"));
                assertEquals(blocked, notebook.run(paper).orElseThrow());
            }
            dialog.accept.accept(typo);
            dialog.accept.accept(dialog.text.replace("选择=重试", "选择=重试本轮"));
            assertEquals(blocked.recover(), notebook.run(paper).orElseThrow());
            dialog.accept.accept(original.replaceFirst("选择=", "选择=停下"));
            assertEquals(blocked.recover(), notebook.run(paper).orElseThrow());
        }
    }

    @Test void retryUsesCollisionOptionsAndRechecksTheSavedRun() throws IOException {
        var pending = notebook.run(paper).orElseThrow().dispatch("v1", "rules");
        var report = new StepReport("v1", "该问题已经解决", StepReport.Meaning.COLLISION, "已经解决",
                List.of(), List.of(new StepReport.Receipt(StepReport.Check.OVERLAP, "v1", "审阅", "定理一")));
        var collision = pending.finish(pending.pending().id(), report);
        notebook.saveRun(paper, collision);
        try (var s = open()) {
            var dialog = new Dialog();
            StudioDecisions.handle(s, profile, "manual_review", dialog);
            assertTrue(dialog.title.startsWith("处理撞题"));
            dialog.accept.accept(dialog.text.replaceFirst("选择=", "选择=B"));
            assertTrue(dialog.title.contains("A 或 C"));
            assertEquals(collision, notebook.run(paper).orElseThrow());
            assertTrue(feedback(collision, "A").contains("衍生目标仍需另存并重新查重"));
            assertTrue(feedback(collision, "C").contains("记为失败。保留原稿和证据，未上架"));
            notebook.saveRun(paper, collision.pause());
            dialog.accept.accept(dialog.text.replaceFirst("选择=B", "选择=C"));
            assertTrue(s.message.contains("重新打开"));
            assertEquals(collision.pause(), notebook.run(paper).orElseThrow());
        }
    }

    @Test void submissionIsBoundToSavedVersionsAndOpensARedactedReport() throws IOException {
        try (var s = open()) {
            var dialog = new Dialog();
            StudioDecisions.handle(s, profile, "record_submission", dialog);
            String form = dialog.text.replace("期刊=", "期刊=Local Journal").replace("事件=", "事件=投稿")
                    .replace("稿号=", "稿号=LOCAL-SECRET");
            dialog.accept.accept(form.replace("版本=", "版本=2"));
            assertTrue(StudioSubmissions.report(profile, paper).contains("暂无"));
            dialog.accept.accept(form.replace("版本=", "版本=1"));
            assertEquals(ResearchSession.Screen.REPORT, s.screen, s.message);
            assertTrue(s.report.contains("Local Journal"));
            assertFalse(s.report.contains("LOCAL-SECRET"));
        }
    }

    @Test void correctUnusedPinNeedsTwoConfirmationsAndDoesNotOverwriteAnotherWindow() throws IOException {
        try (var s = open()) {
            var first = new Dialog();
            StudioDecisions.handle(s, profile, "pin_lean", first);
            first.accept.accept("v4.99999999.4");
            first.accept.accept(first.text);
            StudioDecisions.handle(s, profile, "pin_lean", first);
            first.accept.accept("v4.28.0");
            assertTrue(first.text.contains("v4.99999999.4") && first.text.contains("v4.28.0"));
            first.accept.accept(first.text + " ");
            assertTrue(LeanToolchains.readLock(s.paper.directory()).orElseThrow().endsWith("v4.99999999.4"));
            var second = new Dialog();
            StudioDecisions.handle(s, profile, "pin_lean", second);
            second.accept.accept("v4.29.0");
            second.accept.accept(second.text);
            assertTrue(s.message.contains("Git 历史"), s.message);
            first.accept.accept(first.text);
            assertTrue(s.message.contains("已变化"), s.message);
            assertEquals("leanprover/lean4:v4.29.0", LeanToolchains.readLock(s.paper.directory()).orElseThrow());
        }
    }

    @Test void proofWorkAppearingDuringConfirmationProtectsTheOriginalPin() throws IOException {
        try (var s = open()) {
            var d = new Dialog();
            StudioDecisions.handle(s, profile, "pin_lean", d);
            d.accept.accept("v4.28.0");
            d.accept.accept(d.text);
            StudioDecisions.handle(s, profile, "pin_lean", d);
            d.accept.accept("v4.29.0");
            notebook.store().saveEvidence(paper, "lean/DraftV001.lean", new byte[]{1});
            d.accept.accept(d.text);
            assertTrue(s.message.contains("已变化"), s.message);
            StudioDecisions.handle(s, profile, "pin_lean", (title, text, action) -> {
                throw new AssertionError("A project with proofs must keep its pin");
            });
            assertTrue(s.message.contains("保留原锁"), s.message);
            assertEquals("leanprover/lean4:v4.28.0", LeanToolchains.readLock(s.paper.directory()).orElseThrow());
        }
    }

    @Test void leanRequiresExactSecondConfirmationAndKeepsExistingPin() throws IOException {
        try (var s = open()) {
            var dialog = new Dialog();
            StudioDecisions.handle(s, profile, "pin_lean", dialog);
            dialog.accept.accept("stable");
            assertTrue(s.message.contains("自动核对"));
            dialog.accept.accept("v4.29.0-rc1");
            assertTrue(dialog.text.contains("预发布"));
            var dir = s.paper.directory();
            dialog.accept.accept(dialog.text + "changed");
            assertTrue(LeanToolchains.readLock(dir).isEmpty());
            dialog.accept.accept(dialog.text);
            assertEquals("leanprover/lean4:v4.29.0-rc1", LeanToolchains.readLock(dir).orElseThrow());
            StudioDecisions.handle(s, profile, "pin_lean", dialog);
            assertEquals("leanprover/lean4:v4.29.0-rc1", dialog.text);
            dialog.accept.accept(dialog.text);
            assertTrue(s.message.contains("已固定"));
        }
    }

    @Test void aStableCheckThatFinishesDuringEditingIsFrozenAtConfirmation() throws IOException {
        try (var s = open()) {
            var dialog = new Dialog();
            StudioDecisions.handle(s, profile, "pin_lean", dialog);
            assertEquals("stable", dialog.text);
            s.releases = new LeanToolchains.Catalog(List.of("v4.29.0"), java.time.Instant.now(), true);
            dialog.accept.accept("stable");
            assertTrue(dialog.text.contains("leanprover/lean4:v4.29.0"));
            s.releases = new LeanToolchains.Catalog(List.of("v4.30.0"), java.time.Instant.now(), true);
            dialog.accept.accept(dialog.text);
            assertEquals("leanprover/lean4:v4.29.0", LeanToolchains.readLock(s.paper.directory()).orElseThrow());
        }
    }
}
