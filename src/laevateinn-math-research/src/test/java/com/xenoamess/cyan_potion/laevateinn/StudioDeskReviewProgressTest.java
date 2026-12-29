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

    @Test void activitiesFollowTheCurrentReservationWithoutInventingTheReviewersRole() {
        var ready = reviewed(receipt(Check.REVIEW));
        var sent = ready.dispatch(EDITION, "rules");
        assertEquals("已委托，等待派发", StudioDesk.deskStatus(ready, true));
        assertEquals("本轮审稿中", StudioDesk.deskStatus(sent, true));
        assertEquals("等待回复", StudioDesk.deskStatus(sent, false));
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

    @Test void clearingEditsDoesNotEstablishTwoMatchingScorecardsOrARecheck() {
        var ready = reviewed(receipt(Check.REVIEW), receipt(Check.NO_IMPROVEMENTS));
        var sent = ready.dispatch(EDITION, "rules");
        String text = StudioDesk.reviewProgress(sent, 3);
        assertEquals(CAPTION + "\n上轮无待修项，仍须确认连续两轮原分逐项相同。\n上轮待核回执 · 连续同分、改动补验", text);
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
        assertEquals(CAPTION + "\n上轮待核回执 · 独审原分、连续同分、无待修项、改动补验",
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
            assertNotNull(desk.find("note"));
            assertNotNull(desk.find("pause"));
        } finally {
            desk.g.dispose();
            expected.g.dispose();
        }
    }
}
