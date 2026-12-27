package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Status;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StudioReviewPendingStepsTest {
    private static List<ResearchRun> unresolved(int step) {
        var pending = ResearchRun.start("private-paper", step, 1).dispatch("private-draft", "private-rules");
        return List.of(pending, pending.uncertain(pending.pending().id()));
    }

    @Test
    void bothViewsAskForEveryPossibleRequestEvenAfterAnUncertainDelivery() {
        for (int step : List.of(5, 6)) {
            for (var run : unresolved(step)) {
                String sheet = StudioReview.receiptTemplate(run);
                for (String text : List.of(StudioReview.template(run), sheet)) {
                    assertTrue(text.contains(step == 5 ? "可能先发独立审稿" : "可能先发独立盲核"));
                    assertTrue(text.contains("再发协调请求") && text.contains("共用一个名额"));
                    assertFalse(text.contains("private"));
                }
                assertTrue(sheet.contains("不能证明未受理"));
                assertTrue(sheet.contains("已核实本轮全部请求均未受理"));
                assertTrue(sheet.contains("任一请求已受理且本轮结果无法恢复"));
                assertTrue(sheet.contains("后一次被拒"));
                assertTrue(sheet.contains("无法判断是否有请求已受理"));
                var altered = sheet.replace("选择=", "选择=确认未受理").replace("全部请求", "协调请求");
                assertThrows(IllegalArgumentException.class, () -> StudioReview.reconcile(run, altered));
            }
        }
    }

    @Test
    void oneReservationIsKeptReleasedOrChargedOnceForTheWholeRound() {
        for (int step : List.of(5, 6)) {
            for (var run : unresolved(step)) {
                String sheet = StudioReview.receiptTemplate(run);
                var kept = StudioReview.reconcile(run, sheet.replace("选择=", "选择=保持未知"));
                assertEquals(Status.UNKNOWN, kept.status());
                assertEquals(run.pending(), kept.pending());
                assertEquals(0, kept.used());
                assertTrue(StudioDecisions.decisionMessage(kept).contains("保留本轮编号和名额"));

                var released = StudioReview.reconcile(run, sheet.replace("选择=", "选择=确认未受理"));
                assertEquals(Status.BLOCKED, released.status());
                assertEquals(0, released.used());
                assertEquals(Status.READY, released.recover().status());
                assertTrue(StudioDecisions.decisionMessage(released).contains("本轮全部请求均未受理"));

                var lost = StudioReview.reconcile(run, sheet.replace("选择=", "选择=确认结果丢失"));
                assertEquals(Status.BLOCKED, lost.status());
                assertEquals(1, lost.used());
                assertEquals(1, lost.total());
                assertEquals(Status.LIMIT, lost.recover().status());
                assertTrue(StudioDecisions.decisionMessage(lost).contains("本轮中断计 1 次"));
                for (var next : List.of(kept, released, lost)) {
                    assertTrue(StudioDecisions.decisionMessage(next).contains("未重发"));
                }
            }
        }
    }

    @Test
    void ordinaryStepsKeepSingleRequestGuidance() {
        for (int step : List.of(1, 2, 3, 4, 7)) {
            for (var run : unresolved(step)) {
                String sheet = StudioReview.receiptTemplate(run);
                assertTrue(sheet.contains("请求未送出或在受理前被拒绝"));
                assertFalse(sheet.contains("协调请求") || StudioReview.template(run).contains("共用一个名额"));
                var lost = StudioReview.reconcile(run, sheet.replace("选择=", "选择=确认结果丢失"));
                assertTrue(StudioDecisions.decisionMessage(lost).contains("已记录受理后中断"));
            }
        }
    }
}
