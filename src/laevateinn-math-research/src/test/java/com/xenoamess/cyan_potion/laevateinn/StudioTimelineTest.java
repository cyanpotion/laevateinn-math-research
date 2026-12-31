package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xenoamess.cyan_potion.laevateinn.auditdesk.ReviewDesk;
import com.xenoamess.cyan_potion.laevateinn.auditdesk.ReviewStageArchive;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot.Unavailable.Issue;
import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.workflow.LegacySkip;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StudioTimelineTest {
    private static final String PRIVATE = "Bearer not-for-the-screen";
    private static final String OPTIMIZATION = "需核实同刊估计达标或主线已讲透且无可执行改进";

    @Test
    void localRetryUsesATurnWithoutClaimingAModelAnswer() {
        var first = ResearchRun.start(PRIVATE, 1, 3).dispatch("v1", PRIVATE);
        var retry = first.finish(first.pending().id(), StepReport.localRetry("v1", PRIVATE));
        String timeline = StudioTimeline.report(retry);
        assertTrue(timeline.contains("已发且确认受理 1 轮  ·  有结果 0 轮"), timeline);
        assertTrue(timeline.contains("本机检查未通过，本轮结果未采纳"), timeline);
        assertFalse(timeline.contains("回复明确未完成") || timeline.contains(PRIVATE), timeline);

        var second = retry.dispatch("v1", PRIVATE);
        var reply = new StepReport("v1", PRIVATE, StepReport.Meaning.INCOMPLETE, PRIVATE, List.of(), List.of());
        timeline = StudioTimeline.report(second.finish(second.pending().id(), reply));
        assertTrue(timeline.contains("已发且确认受理 2 轮  ·  有结果 1 轮"), timeline);
        assertTrue(timeline.contains("回复明确未完成") && timeline.contains("本机检查未通过"), timeline);
        assertFalse(timeline.contains(PRIVATE), timeline);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"ReviewScorer", StepReport.ADJUDICATION})
    void pairedReviewsDoNotHideUnresolvedReviewComments(String source, @org.junit.jupiter.api.io.TempDir Path root) throws Exception {
        var book = new Notebook(root, root);
        String id = book.start(book.topics().add("Trees", "How many leaves?").id(), "", 3).id();
        book.saveDraft(id, "Trees", "Consider a finite tree.");
        String comment = "请核实单点树的约定。";
        String reviewId = "auto-" + UUID.randomUUID();
        String form = ReviewDesk.template(book, id, 1, Path.of(""), root)
                .replace("审稿编号=", "审稿编号=" + reviewId)
                .replace("证据基准=", "证据基准=references-1")
                .replaceAll("(?m)^((?:基础|已验证贡献)·[^=\\n]+)=$", "$1=4")
                .replaceAll("(?m)^(依据·[^=\\n]+)=$", "$1=附件 B 第 3 行")
                .replaceFirst("(?m)^意见=", "意见=" + comment)
                .replace("无建设性意见=", "无建设性意见=否").replace("无实质改进空间=", "无实质改进空间=否");

        ReviewStageArchive.save(book, id, 1, Path.of(""), root, reviewId,
                ReviewStageArchive.withDecision(form, reviewId, "auto-" + UUID.randomUUID(), true,
                        "a".repeat(64), "b".repeat(64)));
        book.saveDraft(id, "Trees", "Consider a finite tree with one vertex.");
        String revision = Stage.revisionOf(book, id);
        var request = ResearchRun.start(id, 5, 3).dispatch(revision, PRIVATE);
        String latest = "auto-" + UUID.randomUUID();
        String location = "research/reviews/" + latest + ".json";
        var receipts = List.of(new StepReport.Receipt(StepReport.Check.REVIEW, revision, latest, location),
                new StepReport.Receipt(StepReport.Check.EQUAL_REVIEWS, revision, source, location));
        var report = new StepReport(revision, PRIVATE, StepReport.Meaning.COMPLETE, PRIVATE, List.of(), receipts);
        var reviewed = book.saveRun(id, request.finish(request.pending().id(), report));
        String display = StudioTimeline.report(reviewed, book, root);
        boolean adjudicated = StepReport.ADJUDICATION.equals(source);
        assertEquals(!adjudicated, display.contains("上次审稿已取得同版两轮独审回执"), display);
        assertEquals(adjudicated, display.contains("上次审稿原分不同，主笔已逐项复核"), display);
        assertFalse(display.contains("同分"), display);
        assertTrue(display.contains("待核对的旧版意见 1 条，本版意见 0 条"), display);
        assertFalse(display.contains(comment) || display.contains(PRIVATE) || display.contains(latest));
        assertFalse(StudioTimeline.report(request, book, root).contains("待核对的旧版意见"));
    }

    @Test
    void pointsToTheLocalComparisonOnlyForAMissingReviewPair() {
        var request = ResearchRun.start(PRIVATE, 5, 2).dispatch("v1", PRIVATE);
        var pair = StepReport.Check.EQUAL_REVIEWS;
        for (boolean missing : List.of(true, false)) {
            var receipts = StepReport.required(5).stream().filter(check -> !missing || check != pair)
                    .map(check -> new StepReport.Receipt(check, "v1", PRIVATE, PRIVATE)).toList();
            var report = new StepReport("v1", PRIVATE, StepReport.Meaning.INCOMPLETE, PRIVATE,
                    List.of("缺少核验 · " + pair.description(), PRIVATE), receipts);
            var retry = request.finish(request.pending().id(), report);
            String text = StudioTimeline.report(retry);
            assertEquals(missing, text.contains("研究助手 → 审稿轮次"));
            assertEquals(missing, text.contains("主笔按证据逐项复核评分差异，分数可以不同"));
            assertEquals(missing, text.contains("结论分歧和实质问题须解决后才能通过"));
            assertFalse(text.contains(PRIVATE));
        }
    }

    @Test void reopeningAnOlderJournalDisplaysTheCurrentRuleWithoutChangingItsStoredGaps() throws Exception {
        var sent = ResearchRun.start("paper", 5, 2).dispatch("v1", "rules");
        var report = new StepReport("v1", PRIVATE, StepReport.Meaning.INCOMPLETE, "", List.of(PRIVATE), List.of());
        var mapper = new ObjectMapper();
        String old = "同版相邻两轮原分相同或逐项裁定后同分";
        String current = StepReport.Check.EQUAL_REVIEWS.description();
        String saved = mapper.writeValueAsString(sent.finish(sent.pending().id(), report)).replace(current, old);
        var reopened = mapper.readValue(saved, ResearchRun.class);
        String display = StudioTimeline.report(reopened);
        assertTrue(display.contains("缺少核验 · " + current), display);
        assertTrue(display.contains("分数可以不同"), display);
        assertFalse(display.contains("同分") || display.contains(PRIVATE), display);
        assertTrue(reopened.gaps().contains("缺少核验 · " + old));
        assertEquals(saved, mapper.writeValueAsString(reopened));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"相邻可比审稿原分逐项相同", "同版相邻两轮原分相同或逐项裁定后同分"})
    void oldReviewGapLabelsAreTranslatedOnlyInTheLocalVerifierSuffix(String label) {
        String old = "缺少核验 · " + label;
        String current = StepReport.Check.EQUAL_REVIEWS.description();
        var report = new StepReport("v1", PRIVATE, StepReport.Meaning.INCOMPLETE, "", List.of(old), List.of());
        var gaps = List.of(old, old, "回执重复 · " + label, "回执版本不符 · " + label, old + PRIVATE);
        for (int step : List.of(5, 6)) {
            var saved = new ResearchRun.Event(ResearchRun.Action.RETRY, step, 1, null, null, report, gaps, null);
            assertEquals(List.of("缺少核验 · " + current, "回执重复 · " + current,
                    "回执版本不符 · " + current, old + PRIVATE), StudioReview.localChecks(saved));
            assertEquals(gaps, saved.gaps());
            assertEquals(List.of(old), report.unresolved());
        }
    }

    private static ResearchRun optimization(List<String> unresolved, int localCount) {
        var pending = ResearchRun.start(PRIVATE, 3, 1).dispatch("v1", PRIVATE);
        var receipts = StepReport.required(3).stream()
                .map(check -> new StepReport.Receipt(check, "v1", PRIVATE, PRIVATE)).toList();
        var report = new StepReport("v1", "已完成", StepReport.Meaning.COMPLETE,
                "已完成", unresolved, receipts, localCount);
        return pending.finish(pending.pending().id(), report);
    }

    @Test
    void theOptimizationStageAndTheReceiptCheckDescribeOneOutstandingItem() {
        var capped = optimization(List.of(OPTIMIZATION), 1);
        for (var run : List.of(capped, capped.pause(), capped.extend(), capped.skip())) {
            String text = StudioTimeline.report(run);
            assertEquals(1, text.lines().filter(line -> line.contains("需核对录用目标或主线收束依据")).count());
            assertTrue(text.contains("仍有 1 项待核"));
            assertFalse(text.contains("另有 1 项") || text.contains("2 项") || text.contains(PRIVATE));
        }
        // Both local records stay in their original positions for replay and approval.
        assertEquals(List.of(OPTIMIZATION, OPTIMIZATION), capped.gaps());
        var event = capped.history().getLast();
        assertEquals(List.of(OPTIMIZATION), event.report().localGaps());
        assertEquals(List.of(OPTIMIZATION), StudioReview.localChecks(event));
    }

    @Test
    void aMatchingModelGapOrUnattributedLegacyGapStillCountsSeparately() {
        for (var capped : List.of(optimization(List.of(OPTIMIZATION), 0),
                optimization(List.of(OPTIMIZATION, OPTIMIZATION), 1))) {
            for (var run : List.of(capped, capped.skip())) {
                String text = StudioTimeline.report(run);
                assertTrue(text.contains("仍有 2 项待核"));
                assertTrue(text.contains("另有 1 项，详情未在此展开"));
                assertFalse(text.contains(OPTIMIZATION) || text.contains(PRIVATE));
            }
        }
    }

    @Test
    void neverDisplayModelSuppliedLocalCheckLabelsEvenAfterSkipping() {
        var pending = ResearchRun.start(PRIVATE, 4, 1).dispatch("v1", PRIVATE);
        var report = new StepReport("v1", PRIVATE, StepReport.Meaning.INCOMPLETE, PRIVATE,
                List.of("缺少核验 · 全文结论清单", "请核对盲核会话和表格的独立性", "回执重复 · 可读 PDF", PRIVATE),
                List.of(new StepReport.Receipt(StepReport.Check.INVENTORY, "v1", PRIVATE, PRIVATE)));
        var capped = pending.finish(pending.pending().id(), report);
        for (var run : List.of(capped, capped.pause(), LegacySkip.skip(capped), LegacySkip.skip(capped.stop().resume()))) {
            String text = StudioTimeline.report(run);
            assertTrue(text.contains("缺少核验 · 同版 Lean"));
            assertFalse(text.contains("全文结论清单") || text.contains("回执重复") || text.contains("盲核会话"));
            assertFalse(text.contains(PRIVATE));
        }
    }

    @Test
    void neverAttributeAnEarlierBudgetTextToAnUnrelatedInterruptedAttempt() {
        var pending = ResearchRun.start(PRIVATE, 6, 3).dispatch("v", PRIVATE);
        var model = new StepReport("v", PRIVATE, StepReport.Meaning.INCOMPLETE, PRIVATE,
                List.of("本机预算不足或记录不可用，请在研究状态中核对研究预算。"), List.of());
        var second = pending.finish(pending.pending().id(), model).dispatch("v", PRIVATE);
        var unknown = second.uncertain(second.pending().id());
        String waiting = StudioTimeline.report(unknown);
        assertTrue(waiting.contains("研究记录 → 核对请求"));
        assertFalse(waiting.contains("预算") || waiting.contains("打开论文目录"));
        var settled = unknown.interrupted(second.pending().id(), PRIVATE);
        String result = StudioTimeline.report(settled);
        assertTrue(result.contains("受理后中断") && result.contains("打开论文目录"));
        assertFalse(result.contains("预算") || result.contains(PRIVATE));
    }


    @Test
    void heldLastRoundShowsTheResumeAndLimitDecisionsInOrder() {
        var pending = ResearchRun.start(PRIVATE, 1, 1).dispatch("v", PRIVATE);
        var paused = pending.pause().interrupted(pending.pending().id(), PRIVATE);
        String view = StudioTimeline.report(paused);
        assertTrue(view.contains("「恢复研究」") && view.indexOf("「恢复研究」") < view.indexOf("核对本轮情况"));
        assertTrue(view.contains("继续前还须决定续组、停下或跳过"));
        assertFalse(view.contains("「已解除」") || view.contains("「处理研究」"));
        assertFalse(view.contains(PRIVATE));
        assertFalse(StudioTimeline.report(paused.resume()).contains("「恢复研究」"));
        String recovered = StudioTimeline.report(paused.resume().recover());
        assertTrue(recovered.contains("本组已达上限") && !recovered.contains("「已解除」"));
    }

    @Test
    void missingAndNewRunsNeverImplyProgress() {
        assertTrue(StudioTimeline.report(null).contains("无法判断进度"));
        String text = StudioTimeline.report(ResearchRun.start(PRIVATE, 4));
        assertTrue(text.contains("第 4 步  本机形式化"));
        assertTrue(text.contains("已用 0 轮，轮次不限"));
        assertTrue(StudioTimeline.report(ResearchRun.start(PRIVATE, 4, 10)).contains("已用 0 / 10 轮"));
        assertTrue(text.contains("暂无研究事件"));
        assertFalse(text.contains("通过"));
        assertFalse(text.contains(PRIVATE));
    }

    @Test
    void distinguishesReservationsRefusalsAndInterruptionsEvenWhilePaused() {
        var queued = ResearchRun.start(PRIVATE, 1, 3).dispatch(PRIVATE, PRIVATE);
        var unknown = queued.uncertain(queued.pending().id()).pause();
        String waiting = StudioTimeline.report(unknown);
        assertTrue(waiting.contains("已暂停"));
        assertTrue(waiting.contains("尚未确认请求是否受理"));
        assertTrue(waiting.contains("已用 0 / 3 轮  ·  另预留 1 轮"));
        assertFalse(waiting.contains(PRIVATE));
        var retry = unknown.reject(queued.pending().id(), PRIVATE).recover().resume().dispatch(PRIVATE, PRIVATE);
        String text = StudioTimeline.report(retry.interrupted(retry.pending().id(), PRIVATE));
        assertTrue(text.contains("累计派发记录 2 条  ·  已发且确认受理 1 轮  ·  有结果 0 轮"));
        assertTrue(text.contains("未受理 1 次"));
        assertTrue(text.contains("受理后中断 1 轮"));
        assertTrue(text.indexOf("受理后中断，未取得结果") < text.indexOf("未受理，已释放预留"));
        assertFalse(text.contains(PRIVATE));
    }

    @Test
    void showsVerifiedLabelsOnlyAndNeverEchoesTheClaimedResult() {
        var queued = ResearchRun.start(PRIVATE, 6, 1).instruct(PRIVATE, PRIVATE).dispatch(PRIVATE, PRIVATE);
        var report = new StepReport(PRIVATE, "全部通过。" + PRIVATE, StepReport.Meaning.COMPLETE, "全部通过",
                List.of("缺少核验 · " + PRIVATE), List.of());
        var capped = queued.finish(queued.pending().id(), report);
        String text = StudioTimeline.report(capped);
        assertTrue(text.contains("有结果 1 轮"));
        assertTrue(text.contains("本组已达上限"));
        assertTrue(text.contains("全篇参考文献及引用") && text.contains("续组、暂停或停下"));
        assertFalse(text.contains("或跳过本步"));
        assertTrue(text.contains("缺少核验 · 独立只读全量盲核表"));
        assertTrue(text.contains("第 1 条本地指令"));
        assertFalse(text.contains(PRIVATE));
        assertFalse(text.contains("全部通过"));
        assertFalse(text.contains("验收通过"));
        String skipped = StudioTimeline.report(LegacySkip.skip(capped));
        assertTrue(skipped.contains("人工跳过第 6 步，仍未核实"));
        assertTrue(skipped.contains("第 7 步"));
        assertFalse(skipped.contains("验收通过"));
        assertTrue(StudioTimeline.report(capped.extend()).contains("第 2 组  ·  已用 0 / 1 轮"));
    }

    @Test
    void collisionDecisionSurvivesAHoldWithoutShowingThePrivateSource() {
        var queued = ResearchRun.start(PRIVATE, 2, 1).dispatch(PRIVATE, PRIVATE);
        var report = new StepReport(PRIVATE, PRIVATE, StepReport.Meaning.COLLISION, PRIVATE, List.of(),
                List.of(new StepReport.Receipt(StepReport.Check.OVERLAP, PRIVATE, PRIVATE, PRIVATE)));
        var decision = queued.finish(queued.pending().id(), report);
        String text = StudioTimeline.report(decision.stop());
        assertTrue(text.contains("已停止"));
        assertTrue(text.contains("寻找衍生问题"));
        assertFalse(text.contains("继续一组"));
        assertFalse(text.contains(PRIVATE));
        assertTrue(StudioTimeline.report(decision.abandon()).contains("未上架"));
    }

    @Test
    void skippedStepEvidenceSurvivesTheEventWindowButNotAChangeOfResearchTarget() {
        var run = ResearchRun.start(PRIVATE, 4, 1);
        for (int step = 4; step <= 5; step++) {
            var attempt = run.dispatch(PRIVATE, PRIVATE);
            run = LegacySkip.skip(attempt.finish(attempt.pending().id(), StepReport.unverified(PRIVATE, PRIVATE)));
        }
        for (int i = 0; i < 30; i++) run = run.instruct("note-" + i, PRIVATE);
        String text = StudioTimeline.report(run);
        assertTrue(text.contains("人工跳过第 4、5 步，仍未核实"));
        assertTrue(text.contains("第 4 步  本机形式化  ·  第 1 组已达上限"));
        assertTrue(text.contains("缺少核验 · 全文结论清单"));
        assertTrue(text.contains("第 5 步  审计与修稿  ·  第 1 组已达上限"));
        assertTrue(text.contains("缺少核验 · 独立审稿原分"));
        assertFalse(text.contains(PRIVATE));

        var pending = run.dispatch(PRIVATE, PRIVATE);
        var collision = new StepReport(PRIVATE, PRIVATE, StepReport.Meaning.COLLISION, PRIVATE, List.of(),
                List.of(new StepReport.Receipt(StepReport.Check.OVERLAP, PRIVATE, PRIVATE, PRIVATE)));
        String derivative = StudioTimeline.report(pending.finish(pending.pending().id(), collision).derive());
        assertTrue(derivative.contains("原目标的跳过记录不沿用"));
        assertFalse(derivative.contains("缺少核验 · 独立审稿原分"));
        assertFalse(derivative.contains("缺少核验 · 全文结论清单"));
        assertFalse(derivative.contains(PRIVATE));
    }

    @Test
    void aLegacyDisconnectDoesNotIdentifyWhereTheStreamStoppedOrAllowResumption() throws Exception {
        var sent = ResearchRun.start(PRIVATE, 2, 1).dispatch(PRIVATE, PRIVATE);
        var interrupted = sent.interrupted(sent.pending().id(), "本轮已受理，连接中断，未采用结果。");
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        var reopened = mapper.readValue(mapper.writeValueAsBytes(interrupted), ResearchRun.class);
        for (String text : List.of(StudioTimeline.report(reopened), StudioReview.template(reopened))) {
            assertTrue(text.contains("连接中断") && text.contains("记录未说明断开的具体原因"));
            assertTrue(text.contains("已计次，不会自动重发") && text.contains("不能凭编号续接回复"));
            assertFalse(text.contains("结束标记") || text.contains("超时") || text.contains(PRIVATE));
        }
        assertEquals(1, reopened.used());
        var next = reopened.recover().extend().dispatch(PRIVATE, PRIVATE);
        String waiting = StudioTimeline.report(next);
        assertTrue(waiting.contains("受理后中断，未取得结果 · 连接中断"));
        assertFalse(waiting.contains("记录未说明断开的具体原因"));
        assertTrue(waiting.contains("另预留 1 轮") && waiting.contains("不能凭编号续接回复"));
        assertEquals(1, next.total());
    }

    @Test
    void reopenedGenericAndSpecificProtocolErrorsStayWithTheirOwnAttempts() throws Exception {
        String generic = "本轮已受理，回执格式异常，未采用结果。";
        String specific = Issue.SEQUENCE_REPEATED.acceptedGap();
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        for (boolean genericLast : List.of(true, false)) {
            var first = ResearchRun.start(PRIVATE, 2, 2).dispatch(PRIVATE, PRIVATE);
            var failed = first.interrupted(first.pending().id(), genericLast ? specific : generic);
            var second = failed.recover().dispatch(PRIVATE, PRIVATE);
            var settled = second.interrupted(second.pending().id(), genericLast ? generic : specific);
            var reopened = mapper.readValue(mapper.writeValueAsBytes(settled), ResearchRun.class);
            assertEquals(2, reopened.used());
            for (String text : List.of(StudioTimeline.report(reopened), StudioReview.template(reopened))) {
                assertEquals(genericLast, text.contains("记录未说明格式异常的具体原因"));
                assertEquals(!genericLast, text.contains("无法核实回复事件的顺序"));
                assertEquals(1, text.lines().filter(line -> line.endsWith(" · 回执格式异常")).count());
                assertEquals(1, text.lines().filter(line -> line.endsWith(" · " + Issue.SEQUENCE_REPEATED.label())).count());
                assertFalse(text.contains(PRIVATE) || text.contains("JSON"));
            }
        }
    }

    @Test
    void restoredPendingRequestMustBeReconciledBeforeAnyNewAttempt() {
        var pending = ResearchRun.start(PRIVATE, 4, 1).dispatch(PRIVATE, PRIVATE).stop().recover().resume();
        String waiting = StudioTimeline.report(pending);
        assertTrue(waiting.contains("保留原请求，未重发"));
        assertTrue(waiting.contains("尚未确认请求是否受理"));
        assertTrue(waiting.contains("不能凭编号续接回复") && waiting.contains("不自动重发"));
        assertFalse(waiting.contains("解除阻碍后重新派发"));
        var retry = pending.reject(pending.pending().id(), PRIVATE).recover().pause().resume().dispatch(PRIVATE, PRIVATE);
        String resent = StudioTimeline.report(retry);
        assertTrue(resent.contains("解除阻碍后重新派发"));
        assertTrue(resent.contains("已用 0 / 1 轮  ·  另预留 1 轮"));
        assertFalse(resent.contains(PRIVATE));

        var limit = retry.interrupted(retry.pending().id(), PRIVATE).recover().stop();
        assertTrue(StudioTimeline.report(limit).contains("恢复后可选择续组、暂停或停下"));
        String extended = StudioTimeline.report(limit.resume().extend().dispatch(PRIVATE, PRIVATE));
        assertTrue(extended.contains("本组已达上限，人工同意续至第 2 组"));
        assertTrue(extended.contains("新一组首次派发"));
        assertTrue(extended.contains("累计派发记录 3 条  ·  已发且确认受理 1 轮"));
        assertFalse(extended.contains(PRIVATE));
    }

    private static ResearchRun finish(ResearchRun run, String revision, boolean complete) {
        var sent = run.dispatch(revision, PRIVATE);
        var receipts = StepReport.required(sent.step()).stream()
                .map(check -> new StepReport.Receipt(check, revision, PRIVATE + check, PRIVATE + check)).toList();
        String done = switch (run.step()) {
            case 4 -> "本版全文所有数学结论均已完成形式化证明。";
            case 6 -> "本版全篇参考文献及引用均已核验完成，无遗留问题。";
            default -> "已完成" + PRIVATE;
        };
        var report = complete ? new StepReport(revision, done, StepReport.Meaning.COMPLETE,
                done, List.of(), receipts) : StepReport.unverified(revision, PRIVATE);
        return sent.finish(sent.pending().id(), report);
    }

    @Test
    void eventLimitsFollowTheirStepAndNeverUseTheGroupOfADerivedTarget() {
        var first = finish(ResearchRun.start(PRIVATE, 1, 1), "v1", false).extend(3);
        var pending = first.dispatch("v1", PRIVATE);
        var collision = new StepReport("v1", PRIVATE, StepReport.Meaning.COLLISION, PRIVATE, List.of(),
                List.of(new StepReport.Receipt(StepReport.Check.OVERLAP, "v1", PRIVATE, PRIVATE)));
        var original = pending.finish(pending.pending().id(), collision);
        assertTrue(StudioTimeline.report(original).contains("第 1 步  2 组 第 1 / 3 轮  ·  撞题"));
        var derived = original.derive().dispatch("v2", PRIVATE);
        var retry = derived.interrupted(derived.pending().id(), PRIVATE).recover().extend(2);
        String text = StudioTimeline.report(retry.dispatch("v2", PRIVATE));
        assertTrue(text.contains("第 2 组  ·  已用 0 / 2 轮  ·  另预留 1 轮"));
        assertTrue(text.contains("第 1 步  2 组 第 1 / 2 轮  ·  新一组首次派发"));
        assertTrue(text.contains("人工同意续至第 2 组，上限 3 轮"));
        assertTrue(text.contains("人工同意续至第 2 组，上限 2 轮"));
        assertTrue(text.contains("第 1 步  2 组 第 1 轮  ·  撞题"));
        assertFalse(text.contains(PRIVATE));
    }

    @Test
    void aSecondAuditRestartsTheLessonGroupsWithoutReinterpretingTheOldGrant() {
        var lessons = finish(ResearchRun.start(PRIVATE, 6, 1), "v1", true);
        var old = finish(finish(lessons, "v1", false).extend(3), "v1", false);
        var audited = finish(old.reaudit(), "v1", true);
        String text = StudioTimeline.report(finish(audited, "v1", false).extend(2).dispatch("v1", PRIVATE));
        assertTrue(text.contains("第 6 步  2 组 第 1 / 1 轮  ·  本步验收通过"));
        assertTrue(text.contains("第 7 步  2 组 第 1 / 2 轮  ·  新一组首次派发"));
        assertTrue(text.contains("第 7 步  2 组 第 1 轮  ·  回复没有明确结论"));
        assertTrue(text.contains("人工同意续至第 2 组，上限 3 轮"));
        assertFalse(text.contains(PRIVATE));
    }

    @Test
    void shelvedRecordSeparatesSameEditionProofAndReferenceChecksFromOldReceipts() {
        var proofs = finish(ResearchRun.start(PRIVATE, 4, 1), "frozen-a", true);
        var reviewSkipped = finish(proofs, "frozen-a", false).skip();
        for (String revision : List.of("frozen-a", "revised-b")) {
            var reviewed = finish(reviewSkipped, revision, true);
            var done = finish(reviewed, revision, true);
            String text = StudioTimeline.report(done);
            assertTrue(text.contains("同版已记录初核与独立盲核"));
            assertTrue(text.contains("官方核验未执行"));
            assertTrue(text.contains("人工跳过第 5 步"));
            assertTrue(text.contains("缺少核验 · 改动影响范围与补验"));
            assertTrue(text.contains(revision.equals("frozen-a")
                    ? "同版已记录 Lean 与本机 Comparator 双检" : "与最近回执的稿件版本不同"));
            assertFalse(text.contains(PRIVATE));
            assertFalse(text.contains(revision));
        }
    }

    @Test
    void skippedFinalStepWithInterruptedRequestCannotProveARevisionMatch() {
        var checked = finish(ResearchRun.start(PRIVATE, 6, 1), "frozen", true);
        var pending = checked.dispatch("frozen", PRIVATE);
        var skipped = pending.interrupted(pending.pending().id(), PRIVATE).recover().skip();
        String text = StudioTimeline.report(skipped);
        assertTrue(text.contains("本机形式化  ·  缺少完整验收记录"));
        assertTrue(text.contains("核验参考文献  ·  上架版本未能确认"));
        assertFalse(text.contains("同版已记录"));
        assertFalse(text.contains(PRIVATE));
    }

    @Test
    void timelineExplainsWhyAConfidentReplyWasRetriedWithoutPrintingTheReply() {
        var sent = ResearchRun.start(PRIVATE, 4, 2).dispatch("v1", PRIVATE);
        var report = new StepReport("v1", "已完成" + PRIVATE, StepReport.Meaning.COMPLETE,
                "已完成", List.of(), List.of());
        var retry = sent.finish(sent.pending().id(), report);
        var capped = finish(retry, "v1", false);
        String text = StudioTimeline.report(capped);
        assertTrue(text.contains("回复称已完成，验收条件不足"));
        assertTrue(text.contains("回复没有明确结论"));
        assertTrue(text.contains("本组已达上限"));
        assertFalse(text.contains(PRIVATE));
    }

    @Test
    void olderFailuresRemainLocatableAcrossStepsWithoutLeakingPrivateReasonsOrPastTargets() {
        var sent = ResearchRun.start(PRIVATE, 4, 2).dispatch("frozen", PRIVATE);
        var recovered = sent.interrupted(sent.pending().id(), PRIVATE).recover();
        var run = finish(recovered, "frozen", false).extend();
        run = finish(run, "frozen", true);
        run = finish(finish(run, "frozen", false), "frozen", false).skip();
        for (int i = 0; i < 7; i++) {
            run = finish(finish(run, "frozen", false), "frozen", false).extend();
        }
        String text = StudioTimeline.report(run);
        assertTrue(text.contains("第 4 步  本机形式化  ·  中断 1 次、需重试 1 次"));
        assertTrue(text.contains("第 5 步  审计与修稿  ·  需重试 2 次"));
        assertTrue(text.contains("人工跳过第 5 步"));
        assertTrue(text.contains("第 8 组  ·  已用 0 / 2 轮"));
        assertFalse(text.contains(PRIVATE));
        assertFalse(text.contains("frozen"));

        var pending = run.dispatch("frozen", PRIVATE);
        var collision = new StepReport("frozen", PRIVATE, StepReport.Meaning.COLLISION, PRIVATE, List.of(),
                List.of(new StepReport.Receipt(StepReport.Check.OVERLAP, "frozen", PRIVATE, PRIVATE)));
        String changed = StudioTimeline.report(pending.finish(pending.pending().id(), collision).derive());
        assertFalse(changed.contains("第 4 步  本机形式化"));
        assertFalse(changed.contains("第 5 步  审计与修稿"));
    }

    @Test
    void timelineShowsNewestEventsFirstAndBoundsLargeHistories() {
        var run = ResearchRun.start(PRIVATE, 1);
        for (int i = 0; i < 80; i++) run = run.instruct("note-" + i, PRIVATE.repeat(250));
        String text = StudioTimeline.report(run);
        assertTrue(text.indexOf("第 80 条本地指令") < text.indexOf("第 79 条本地指令"));
        assertTrue(text.contains("另有 56 条更早的记录"));
        assertFalse(text.contains("第 56 条本地指令"));
        assertFalse(text.contains(PRIVATE));
        assertTrue(text.length() < 2000);
    }
}
