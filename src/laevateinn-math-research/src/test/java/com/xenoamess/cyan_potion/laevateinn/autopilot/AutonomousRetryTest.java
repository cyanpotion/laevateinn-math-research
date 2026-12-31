package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;

class AutonomousRetryTest {
    private static ResearchRun missing(ResearchRun run, String revision, String rules, int localGaps) {
        var reserved = run.dispatch(revision, rules);
        var report = new StepReport(revision, "需要换一种检索办法", StepReport.Meaning.INCOMPLETE,
                "换一种检索办法", List.of(ResearchPilot.AUTO_RETRY), List.of(), localGaps);
        return reserved.finish(reserved.pending().id(), report);
    }

    @Test void onlyRepeatedLocallyIdentifiedHoldsWithUnchangedInputsSlowDispatch() {
        var run = ResearchRun.start("paper", 1, 30);
        for (int seconds : new int[]{0, 15, 60, 300, 900, 900}) {
            run = missing(run, "v1", "scope", 1);
            assertEquals(seconds, ResearchPilot.retrySeconds(run));
        }
        assertEquals(0, ResearchPilot.retrySeconds(missing(run, "v1", "scope", 0)));
        assertEquals(0, ResearchPilot.retrySeconds(missing(run, "v2", "scope", 1)));
        assertEquals(0, ResearchPilot.retrySeconds(missing(run, "v1", "other", 1)));
        assertEquals(0, ResearchPilot.retrySeconds(missing(run.instruct("m", "增加一个例子"), "v1", "scope", 1)));
    }
}
