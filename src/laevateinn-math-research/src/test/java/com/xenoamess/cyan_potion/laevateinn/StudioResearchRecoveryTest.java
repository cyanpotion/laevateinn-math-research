package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class StudioResearchRecoveryTest {
    private static final String PRIVATE = "private-answer";
    private static final String HELD = "本轮曾暂停或停止，回复仅供核对，未采纳提案。";

    private static ResearchRun reopen(ResearchRun run) throws Exception {
        var mapper = new ObjectMapper();
        return mapper.readValue(mapper.writeValueAsBytes(run), ResearchRun.class);
    }

    @Test void aReadyCheckpointDoesNotPromiseDispatchAfterRestart() throws Exception {
        var ready = ResearchRun.start(PRIVATE, 3).pause();
        var hint = StudioResearch.guidance(ready, false, true);
        assertTrue(hint.contains("只恢复本机进度") && hint.contains("不会发送请求"));
        assertTrue(hint.contains("继续研究") && !hint.contains("授权"));
        var timeline = StudioTimeline.report(reopen(ready.resume()));
        assertTrue(timeline.contains("本步已就绪") && timeline.contains("继续研究"));
        assertFalse(timeline.contains("授权"));
        assertFalse(timeline.contains("等待派发"));
        assertFalse(StudioTimeline.report(ResearchRun.start(PRIVATE, 0)).contains("自动研究"));
    }

    @Test void pendingAfterRestartRequiresReconciliationWithoutPromisingABackgroundWorker() throws Exception {
        var sent = ResearchRun.start(PRIVATE, 1).dispatch("v", PRIVATE);
        for (var run : List.of(sent, sent.stop(), sent.pause().resume())) {
            var timeline = StudioTimeline.report(reopen(run));
            assertTrue(timeline.contains("原请求待核对"));
            assertTrue(timeline.contains("另预留 1 轮") && timeline.contains("已用 0 轮，轮次不限"));
            assertTrue(timeline.contains("研究记录 → 核对请求") && timeline.contains("不自动重发"));
            assertFalse(timeline.contains("正在等待回执") || timeline.contains(PRIVATE));
        }
    }

    @Test void unlimitedResearchKeepsHandoffAndAccountingAfterRestartPastTenRounds() throws Exception {
        var run = ResearchRun.start(PRIVATE, 6);
        for (int i = 0; i < 10; i++) {
            var sent = run.dispatch("v", PRIVATE);
            run = sent.finish(sent.pending().id(), StepReport.unverified("v", PRIVATE));
        }
        var sent = run.dispatch("v", PRIVATE);
        assertNull(StudioHandoff.researchStop(sent));
        var refused = reopen(sent.reject(sent.pending().id(), "服务未受理"));
        assertEquals(ResearchRun.Action.REJECT, StudioHandoff.researchStop(refused));
        assertEquals(10, refused.used());
        var retry = refused.recover().dispatch("v", PRIVATE);
        var blocked = reopen(retry.interrupted(retry.pending().id(), ResearchPilot.RATE_LIMIT_GAP));
        assertNull(StudioHandoff.researchStop(blocked.pause()));
        assertEquals(ResearchRun.Action.INTERRUPT, StudioHandoff.researchStop(blocked.pause().resume()));
        assertEquals("第1组　已计 11 轮，轮次不限", StudioResearch.attempts(blocked));
        assertTrue(StudioStepChecklist.report(blocked).contains("已计 11 轮，轮次不限"));
        assertTrue(StudioResources.attempts(blocked).contains("已计 11 轮，轮次不限    ·    累计 11 轮"));
        String history = StudioTimeline.report(blocked);
        assertTrue(history.contains("第 6 步  1 组 第 11 轮"));
        assertTrue(history.contains("未受理 1 次，不计轮次。受理后中断 1 轮，已计入轮次。"));
        assertTrue(StudioReviewBudget.rateLimit(blocked).contains("服务限流"));
        assertTrue(StudioDecisions.decisionMessage(blocked).contains("本组已用 11 轮，轮次不限"));
        var recovered = blocked.recover();
        assertEquals(ResearchRun.Status.READY, recovered.status());
        assertNull(StudioHandoff.researchStop(recovered));
        String feedback = StudioDecisions.decisionMessage(recovered);
        assertTrue(feedback.contains("轮次不限") && feedback.contains("未自动发送请求"));
        for (var view : List.of(history, feedback, StudioReviewBudget.rateLimit(blocked),
                StudioResearch.guidance(blocked, false, true), StudioStepChecklist.report(blocked))) {
            assertFalse(view.contains("-1") || view.contains("续组") || view.contains("已达上限"), view);
        }
    }

    private static ResearchRun held(int limit, int local) {
        var sent = ResearchRun.start(PRIVATE, 1, limit).dispatch("v", PRIVATE);
        var result = new StepReport("v", PRIVATE, StepReport.Meaning.BLOCKED, PRIVATE,
                List.of(PRIVATE, HELD), List.of(), local);
        return sent.pause().finish(sent.pending().id(), result);
    }

    @Test void heldRepliesAreChargedOnceAndTheLastAttemptRequiresAGroupDecision() throws Exception {
        for (int limit : List.of(1, 2)) {
            var paused = reopen(held(limit, 1));
            var resumed = paused.resume();
            for (var run : List.of(paused, resumed, paused.stop())) {
                var timeline = StudioTimeline.report(run);
                assertTrue(timeline.contains("已发且确认受理 1 轮  ·  有结果 1 轮"));
                assertTrue(StudioResearch.notice(run).contains("未采纳"));
                assertFalse(timeline.contains(PRIVATE) || timeline.contains("另预留"));
                assertTrue(timeline.contains("未采纳"));
                if (limit == 1) {
                    assertTrue(timeline.contains("继续一组、停止或跳过"));
                    assertFalse(timeline.contains("需处理阻碍"));
                }
            }
            var next = limit == 1 ? resumed.extend() : resumed.recover();
            assertFalse(StudioResearch.notice(next).contains("未采纳"));
        }
    }

    @Test void anUntrustedGapCannotMasqueradeAsTheLocalHoldDiagnosis() {
        var run = held(2, 0);
        assertFalse(StudioTimeline.report(run).contains("未采纳"));
        assertFalse(StudioResearch.notice(run).contains("未采纳"));
    }
}
