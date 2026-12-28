package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.ObjectMapper;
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
        assertTrue(StudioResearch.guidance(ready, false, true).contains("重新授权"));
        var timeline = StudioTimeline.report(reopen(ready.resume()));
        assertTrue(timeline.contains("重启") && timeline.contains("自动研究") && timeline.contains("重新授权"));
        assertFalse(timeline.contains("等待派发"));
        assertFalse(StudioTimeline.report(ResearchRun.start(PRIVATE, 0)).contains("自动研究"));
    }

    @Test void pendingAfterRestartRequiresReconciliationWithoutPromisingABackgroundWorker() throws Exception {
        var sent = ResearchRun.start(PRIVATE, 1).dispatch("v", PRIVATE);
        for (var run : List.of(sent, sent.stop(), sent.pause().resume())) {
            var timeline = StudioTimeline.report(reopen(run));
            assertTrue(timeline.contains("另预留 1 轮") && timeline.contains("已用 0 / 10 轮"));
            assertTrue(timeline.contains("研究记录 → 核对请求") && timeline.contains("不自动重发"));
            assertFalse(timeline.contains("正在等待回执") || timeline.contains(PRIVATE));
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
