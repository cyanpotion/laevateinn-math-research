package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Check;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Receipt;
import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

final class StudioDeskReviewProgressTest {
    private static final String EDITION = "v3-" + "a".repeat(64);
    private static final String OTHER = "v3-" + "b".repeat(64);
    private static final String PRIVATE = "私稿里的意见，不应出现在进度栏";
    private static final String TURN = "第 5 步 · 第 1 组 · 第 2 轮 · ";
    private static final String CAPTION = "第 3 版已通过第 4 步，第 5 步同版审稿。";

    private static Receipt receipt(Check check) {
        return new Receipt(check, EDITION, PRIVATE, PRIVATE);
    }

    private static ResearchRun reviewed(Receipt... receipts) {
        var sent = ResearchRun.start("paper", 4).dispatch(EDITION, "rules");
        String done = "已完成本版全文所有数学结论的形式化证明。";
        var proof = new StepReport(EDITION, done, StepReport.Meaning.COMPLETE, done, List.of(),
                List.of(receipt(Check.INVENTORY), receipt(Check.LOCAL_PROOFS)))
                .withOpinion(4, UUID.randomUUID(), "c".repeat(64));
        var review = sent.finish(sent.pending().id(), proof).dispatch(EDITION, "rules");
        var report = new StepReport(EDITION, PRIVATE, StepReport.Meaning.INCOMPLETE, "",
                List.of("上轮无待修项，连续同分。", PRIVATE), List.of(receipts), 1);
        return review.finish(review.pending().id(), report);
    }

    private static final String SEARCH = "独立复核缺少可核对的网页来源，未采纳本轮意见。请重新检索并核对公开原文。";
    private static final String NOTICE = "上轮缺少可核对的网页检索来源，意见未采用";

    private static ResearchRun missing(int step, String reason, int localCount, boolean paired) {
        var turn = ResearchRun.start("paper", step, 1)
                .dispatch(EDITION, "rules", paired ? ResearchRun.CallIds.random() : null);
        return turn.finish(turn.pending().id(), new StepReport(EDITION, reason,
                StepReport.Meaning.INCOMPLETE, reason, List.of(reason), List.of(), localCount));
    }

    @Test void missingSearchIsDistinctFromAnAssessmentInBothReviewSteps() {
        for (int step : List.of(5, 6)) {
            var limited = missing(step, SEARCH, 1, true);
            var ready = limited.extend();
            var pending = ready.dispatch(EDITION, "rules", ResearchRun.CallIds.random());
            for (var run : List.of(limited, ready, pending, pending.pause())) {
                assertEquals(NOTICE, StudioReview.stepNotice(run));
                assertTrue(StudioStepChecklist.report(run).contains(NOTICE));
                String record = StudioReview.template(run);
                assertTrue(record.contains(NOTICE));
                assertFalse(record.contains("主任务缺少明确"));
                assertFalse(record.contains("答复明确未完成"));
            }
            assertTrue(StudioDesk.reviewProgress(pending, 3).contains(NOTICE));
            for (var changed : List.of(ready.dispatch(OTHER, "rules"), ready.dispatch(EDITION, "new"),
                    ready.instruct("id", PRIVATE), missing(step, SEARCH, 0, true), missing(step, SEARCH, 1, false))) {
                assertFalse(StudioReview.stepNotice(changed).contains(NOTICE));
                assertFalse(StudioDesk.reviewProgress(changed, 3).contains(NOTICE));
            }
            assertFalse(StudioDesk.reviewProgress(pending, 2).contains(NOTICE));
        }
        var citation = missing(6, "引用核验缺少可核对的网页来源，未采纳本轮答复。请重新检索并核对公开原文。", 1, true);
        assertEquals(NOTICE, StudioReview.stepNotice(citation));
    }

    private static StepReport supplement(ResearchRun sent, boolean scored) {
        return supplement(sent, scored ? "ReviewScorer" : null);
    }

    private static StepReport supplement(ResearchRun sent, String source) {
        var calls = sent.pending().calls();
        String revision = sent.pending().revision();
        String reviewer = ResearchRun.automaticReviewer(calls.independent().toString());
        String lead = ResearchRun.automaticReviewer(calls.coordinator().toString());
        String path = "research/reviews/" + reviewer + ".json";
        var review = new Receipt(Check.REVIEW, revision, reviewer, path);
        var clear = new Receipt(Check.NO_IMPROVEMENTS, revision, reviewer, path);
        String done = "本轮补审已完成。";
        if (source == null) return new StepReport(revision, done, StepReport.Meaning.COMPLETE, done,
                List.of(PRIVATE), List.of(review, clear), 1);
        return new StepReport(revision, done, StepReport.Meaning.COMPLETE, done, List.of(),
                List.of(review, new Receipt(Check.EQUAL_REVIEWS, revision, source, path),
                        clear, new Receipt(Check.RECHECKED, revision, lead, path)))
                .withReviewDecision("c".repeat(64), "d".repeat(64));
    }

    private static ResearchRun dispatch(ResearchRun ready) {
        return ready.dispatch(EDITION, "rules", ResearchRun.CallIds.random());
    }

    private static ResearchRun settle(ResearchRun sent, boolean scored) {
        var attempt = sent.pending();
        return sent.finish(attempt.id(), supplement(sent, scored)).withInstructionReceipt(attempt,
                new ResearchRun.InstructionReceipt(attempt.calls().coordinator(), true, List.of()));
    }

    @Test void supplementaryReviewProgressIsDistinctFromTheRemainingCitationChecks() {
        var first = dispatch(ResearchRun.start("paper", 6, 1));
        var limited = settle(first, false);
        var second = dispatch(limited.extend());
        var scored = settle(second, true);
        assertEquals(9, limited.gaps().size());
        assertEquals(8, scored.gaps().size());
        for (var result : List.of(limited, scored)) {
            var ready = result.extend();
            var pending = dispatch(ready);
            String message = result == limited ? "本版补审无待修项，需再独立复审。评分差异由主笔逐项复核"
                    : "本版补审已通过，接下来先做引用初核，再做盲核";
            for (var run : List.of(result, ready, pending)) {
                assertEquals(message, StudioReview.stepNotice(run));
                var record = StudioReview.template(run);
                assertTrue(record.contains("同版记录 · " + Check.REVIEW.description()));
                assertFalse(record.contains("缺少证据 · "));
                for (var text : List.of(StudioStepChecklist.report(run), StudioResearch.notice(run), record)) {
                    assertTrue(text.contains(message), text);
                    assertFalse(text.contains("待核 " + run.gaps().size() + " 项"), text);
                    assertFalse(text.contains("还有 " + run.gaps().size() + " 项"), text);
                    assertFalse(text.contains("答复称已完成，验收条件不足"), text);
                    assertFalse(text.contains(PRIVATE));
                }
            }
            assertTrue(StudioDesk.reviewProgress(pending, 3).contains(message));
            assertFalse(StudioDesk.reviewProgress(pending, 2).contains(message));
            for (var changed : List.of(ready.dispatch(OTHER, "rules"), ready.dispatch(EDITION, "other"),
                    ready.instruct("i", PRIVATE), pending.pause(), pending.stop(), pending.recover(),
                    pending.interrupted(pending.pending().id(), PRIVATE).recover().extend())) {
                assertNoSupplement(changed);
            }
        }
    }

    @Test void anAdjudicatedPairKeepsItsRawDifferencesAndItsSeparateRecheck() {
        for (int step : List.of(5, 6)) {
            var first = dispatch(ResearchRun.start("paper", step));
            var second = dispatch(settle(first, false));
            var sealed = supplement(second, StepReport.ADJUDICATION);
            var result = second.finish(second.pending().id(), sealed);
            assertEquals(6, result.step());
            if (step == 5) {
                assertEquals(ResearchRun.Action.PASS, result.history().getLast().action());
                assertTrue(StudioTimeline.report(result).contains("本步验收通过，原分不同，主笔已逐项复核"));
                continue;
            }
            assertEquals(ResearchRun.Action.RETRY, result.history().getLast().action());
            for (var view : List.of(StudioDesk.reviewProgress(result, 3), StudioReview.stepNotice(result),
                    StudioReview.template(result), StudioStepChecklist.report(result), StudioTimeline.report(result))) {
                assertTrue(view.contains("本版补审已通过。原分不同，主笔已逐项复核"), view);
                assertTrue(view.contains("初核引用，再盲核"), view);
                assertFalse(view.contains("原分逐项相同") || view.contains("同分") || view.contains(PRIVATE), view);
            }
            assertNoSupplement(first.finish(first.pending().id(), supplement(first, StepReport.ADJUDICATION)));
            var changed = new java.util.ArrayList<>(sealed.receipts());
            changed.set(3, supplement(second, true).receipts().getLast());
            var differentSeal = new StepReport(EDITION, sealed.reply(), sealed.meaning(), sealed.quote(), List.of(), changed);
            assertNoSupplement(second.finish(second.pending().id(), differentSeal));
            assertNoSupplement(second.finish(second.pending().id(), supplement(second, "untrusted")));
        }
    }

    @Test void archivedReviewRowsDescribeTheActualRoundsAfterLaterCitationWork() {
        var first = dispatch(ResearchRun.start("paper", 6));
        var afterFirst = settle(first, false);
        var second = dispatch(afterFirst);
        for (String source : List.of("ReviewScorer", StepReport.ADJUDICATION)) {
            var ready = second.finish(second.pending().id(), supplement(second, source));
            for (int step : List.of(6, 7)) {
                var sent = ready.dispatch(EDITION, "rules");
                var receipts = StepReport.required(step).stream()
                        .map(check -> new Receipt(check, EDITION, PRIVATE + check, PRIVATE + check)).toList();
                String done = step == 6 ? "本版全篇参考文献及引用均已核验完成，无遗留问题。" : "已完成经验归档。";
                ready = sent.finish(sent.pending().id(), new StepReport(EDITION, done,
                        StepReport.Meaning.COMPLETE, done, List.of(), receipts));
            }
            assertEquals(ResearchRun.Status.SHELVED, ready.status());
            String text = StudioTimeline.report(ready);
            assertTrue(text.contains("已记录独立补审，未提出待修项"), text);
            assertTrue(text.contains("同版两轮补审通过，" + (StepReport.ADJUDICATION.equals(source)
                    ? StudioReview.ADJUDICATED : "原分逐项相同")), text);
            assertFalse(text.contains("验收条件不足") || text.contains("接下来先做引用初核")
                    || text.contains(PRIVATE) || text.contains(EDITION), text);
        }
        var other = afterFirst.dispatch(OTHER, "rules", ResearchRun.CallIds.random());
        assertFalse(StudioTimeline.report(settle(other, true)).contains("同版两轮补审通过"));
    }

    private static void assertNoSupplement(ResearchRun run) {
        for (var text : List.of(StudioReview.stepNotice(run), StudioStepChecklist.report(run),
                StudioDesk.reviewProgress(run, 3), StudioReview.template(run))) {
            assertFalse(text.contains("本版补审已通过") || text.contains("本版补审无待修项"), text);
        }
    }

    @Test void aSealCannotReplaceThePriorDistinctReviewOnTheSameManuscriptAndRules() {
        var first = dispatch(ResearchRun.start("paper", 6, 1));
        var ready = first.finish(first.pending().id(), supplement(first, false)).extend();
        for (var sent : List.of(first, ready.dispatch(EDITION, "other", ResearchRun.CallIds.random()),
                ready.dispatch(OTHER, "rules", ResearchRun.CallIds.random()), dispatch(ready.instruct("i", PRIVATE)))) {
            assertNoSupplement(sent.finish(sent.pending().id(), supplement(sent, true)).extend());
        }
        var second = dispatch(ready);
        assertNoSupplement(second.finish(second.pending().id(), supplement(first, true)).extend());
        var sealed = supplement(second, true);
        var old = sealed.receipts().getLast();
        for (String path : List.of(sealed.receipts().getFirst().location(), old.location() + "0")) {
            var changed = new java.util.ArrayList<>(sealed.receipts());
            changed.set(3, new Receipt(old.check(), EDITION, old.source(), path));
            var unsealed = new StepReport(EDITION, sealed.reply(), sealed.meaning(), sealed.quote(), List.of(), changed);
            assertNoSupplement(second.finish(second.pending().id(), unsealed).extend());
        }
    }

    @Test void onlyUniquePairedLocalSupplementReceiptsCanEstablishClearance() {
        var first = dispatch(ResearchRun.start("paper", 6, 1));
        var report = supplement(first, false);
        var review = report.receipts().getFirst();
        var clear = report.receipts().getLast();
        String done = "本版补审已通过。";
        for (var receipts : List.of(List.of(review), List.of(review, clear, clear), List.of(review, review),
                List.of(review, clear, receipt(Check.INITIAL)), List.of(review, receipt(Check.NO_IMPROVEMENTS)),
                List.of(review, new Receipt(Check.NO_IMPROVEMENTS, OTHER, clear.source(), clear.location())))) {
            var invalid = new StepReport(EDITION, done, StepReport.Meaning.COMPLETE, done, List.of(PRIVATE), receipts, 1);
            assertNoSupplement(first.finish(first.pending().id(), invalid).extend());
        }
        var pasted = new StepReport(EDITION, done, StepReport.Meaning.COMPLETE, done, List.of(PRIVATE), report.receipts());
        assertNoSupplement(first.finish(first.pending().id(), pasted).extend());
        var other = dispatch(ResearchRun.start("paper", 6, 1));
        assertNoSupplement(other.finish(other.pending().id(), report).extend());
        assertNoSupplement(settle(first.pause(), false).resume().extend());
        var late = new StepReport(EDITION, done, StepReport.Meaning.COMPLETE, done,
                List.of(StudioReview.HELD_REPLY), report.receipts(), 1);
        assertNoSupplement(first.finish(first.pending().id(), late).extend());
        var unanswered = new ResearchRun.InstructionReceipt(first.pending().calls().coordinator(), false, List.of());
        assertNoSupplement(first.finish(first.pending().id(), report)
                .withInstructionReceipt(first.pending(), unanswered).extend());
    }

    @Test void citationActivityOnlyDescribesThisTurnAfterARevisedProof() {
        var ready = ResearchRun.start("paper", 6, 1);
        var sent = dispatch(ready);
        String turn = "第 6 步 · 第 1 组 · 第 1 轮 · ";
        assertEquals("等待本轮活动更新", StudioDesk.reviewActivity(sent, TURN + "主笔复核审稿意见"));
        assertEquals("等待本轮活动更新", StudioDesk.reviewActivity(sent, turn.replace("1 轮", "2 轮") + "引用盲核"));
        assertEquals(turn + "准备核验", StudioDesk.reviewActivity(ready, turn + "引用盲核"));
        for (String phase : List.of("新版补审 · 独立审稿与检索", "引用初核 · 主笔逐条查证",
                "引用盲核 · 独立查证原文", "引用对照 · 主笔核对两份表")) {
            assertEquals(turn + phase, StudioDesk.reviewActivity(sent, turn + phase));
        }
    }

    @Test void activitiesFollowTheCurrentReservationWithoutInventingTheReviewersRole() {
        var ready = reviewed(receipt(Check.REVIEW));
        var sent = ready.dispatch(EDITION, "rules");
        assertEquals("已委托，等待派发", StudioDesk.deskStatus(ready, true));
        assertEquals("本轮审稿中", StudioDesk.deskStatus(sent, true));
        assertEquals("原请求待核对", StudioDesk.deskStatus(sent, false));
        assertEquals("已暂停", StudioDesk.deskStatus(sent.pause(), true));
        String independent = TURN + "独立只读复核与公开检索";
        assertEquals(TURN + "独审进行中 · 只读复核与公开检索", StudioDesk.reviewActivity(sent, independent));
        assertEquals(TURN + "主笔正在复核审稿意见", StudioDesk.reviewActivity(sent, TURN + "主笔复核审稿意见"));
        assertEquals(TURN + "核对结果并保存本篇证据", StudioDesk.reviewActivity(sent, TURN + "核对结果并保存本篇证据"));
        assertEquals("等待本轮活动更新", StudioDesk.reviewActivity(sent, independent.replace("第 5 步", "第 4 步")));
        assertEquals("等待本轮活动更新", StudioDesk.reviewActivity(sent, independent.replace("第 2 轮", "第 1 轮")));
        assertFalse(StudioDesk.reviewActivity(ready, independent).contains("独审"));
        assertEquals("", StudioDesk.reviewActivity(sent.recover(), independent));
    }

    @Test void clearingEditsDoesNotEstablishTwoIndependentReviewsOrARecheck() {
        var ready = reviewed(receipt(Check.REVIEW), receipt(Check.NO_IMPROVEMENTS));
        var sent = ready.dispatch(EDITION, "rules");
        String text = StudioDesk.reviewProgress(sent, 3);
        assertEquals(CAPTION + "\n上轮无待修项。两轮评分可以不同，主笔会逐项复核差异。"
                + "\n上轮待核回执 · 两轮独审及分歧复核、改动补验", text);
        assertSame(text, StudioDesk.reviewProgress(sent, 3));
        assertEquals("当前稿件 · 第 2 版", StudioDesk.reviewProgress(sent, 2));
        assertEquals("当前稿件 · 第 3 版", StudioDesk.reviewProgress(ready.dispatch(OTHER, "rules"), 3));
        assertEquals(CAPTION, StudioDesk.reviewProgress(ready.dispatch(EDITION, "other"), 3));
        assertEquals(CAPTION, StudioDesk.reviewProgress(ready.instruct("i", PRIVATE), 3));
        assertEquals("", StudioDesk.reviewProgress(sent.pause(), 3));
        assertEquals("", StudioDesk.reviewProgress(sent.recover(), 3));
    }

    @Test void rawRepliesDuplicateAndStaleReceiptsCannotManufactureClearance() {
        var ready = reviewed(receipt(Check.REVIEW), receipt(Check.REVIEW),
                new Receipt(Check.NO_IMPROVEMENTS, OTHER, PRIVATE, PRIVATE));
        assertEquals(CAPTION + "\n上轮待核回执 · 独审原分、两轮独审及分歧复核、无待修项、改动补验",
                StudioDesk.reviewProgress(ready, 3));
        var scores = reviewed(receipt(Check.REVIEW), receipt(Check.EQUAL_REVIEWS), receipt(Check.NO_IMPROVEMENTS));
        assertEquals(CAPTION + "\n上轮待核回执 · 改动补验", StudioDesk.reviewProgress(scores, 3));
        var first = ResearchRun.start("paper", 5).dispatch(EDITION, "rules");
        assertEquals("当前稿件 · 第 3 版", StudioDesk.reviewProgress(first, 3));
    }

    @Test void extensionKeepsTheSameReviewWhileAnInterruptedRoundDoesNotRecycleIt() {
        var sent = ResearchRun.start("paper", 5, 1).dispatch(EDITION, "rules");
        var report = new StepReport(EDITION, PRIVATE, StepReport.Meaning.INCOMPLETE, "", List.of(PRIVATE),
                List.of(receipt(Check.REVIEW), receipt(Check.NO_IMPROVEMENTS)), 1);
        var extended = sent.finish(sent.pending().id(), report).extend().dispatch(EDITION, "rules");
        assertTrue(StudioDesk.reviewProgress(extended, 3).contains("上轮无待修项"));
        var interrupted = extended.interrupted(extended.pending().id(), PRIVATE).recover().extend();
        assertEquals("当前稿件 · 第 3 版", StudioDesk.reviewProgress(interrupted, 3));
    }

    @Test void allThreeLinesFitBelowTheLiveActivityWithoutCoveringControls() throws IOException {
        var sent = reviewed(receipt(Check.REVIEW), receipt(Check.NO_IMPROVEMENTS)).dispatch(EDITION, "rules");
        var desk = new StudioCanvas();
        var expected = new StudioCanvas();
        desk.g = desk.frame.createGraphics();
        expected.g = expected.frame.createGraphics();
        try {
            StudioDesk.activeControls(desk, sent, 3, TURN + "独立只读复核与公开检索");
            String text = StudioDesk.reviewProgress(sent, 3);
            assertTrue(text.lines().allMatch(line -> desk.width(line, 17) <= 588));
            expected.lines(text, 764, 660, 594, 17, 3, new Color(0x52665c));
            assertArrayEquals(expected.frame.getRGB(764, 640, 594, 80, null, 0, 594),
                    desk.frame.getRGB(764, 640, 594, 80, null, 0, 594));
            assertTrue(Arrays.stream(desk.frame.getRGB(964, 578, 394, 52, null, 0, 394)).anyMatch(px -> px != 0));
            assertTrue(Arrays.stream(desk.frame.getRGB(1360, 570, 80, 150, null, 0, 80)).allMatch(px -> px == 0));
            assertNotNull(desk.find("manuscript_back"));
            assertNull(desk.find("note"));
            assertNotNull(desk.find("pause"));
        } finally {
            desk.g.dispose();
            expected.g.dispose();
        }
    }
}
