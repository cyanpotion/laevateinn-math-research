package com.xenoamess.cyan_potion.laevateinn.workflow;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class MandatoryPassTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    private static ResearchRun reload(ResearchRun run) throws Exception {
        return JSON.readValue(JSON.writeValueAsBytes(run), ResearchRun.class);
    }

    private static StepReport report(int step, String conclusion) {
        var receipts = StepReport.required(step).stream()
                .map(check -> new StepReport.Receipt(check, "v", "session-" + check, "file-" + check)).toList();
        return new StepReport("v", conclusion, StepReport.Meaning.COMPLETE, conclusion, List.of(), receipts);
    }

    @ParameterizedTest @ValueSource(ints = {4, 6})
    void neitherGroupExhaustionNorARecoveredInterruptionCanSubstituteForAPass(int step) throws Exception {
        var sent = ResearchRun.start("paper", step, 1).dispatch("v", "rules");
        var limited = sent.finish(sent.pending().id(), report(step, "已完成。"));
        for (var run : List.of(limited, reload(limited.pause()).resume(), reload(limited.stop()).resume(),
                sent.interrupted(sent.pending().id(), "中断").recover())) {
            assertEquals(ResearchRun.Status.LIMIT, run.status());
            assertEquals(run.skipBlock(), assertThrows(IllegalStateException.class, run::skip).getMessage());
            assertFalse(run.skipBlock().isEmpty());
            var next = run.extend();
            assertEquals(step, next.step());
            assertEquals(run.gaps(), next.gaps());
            assertEquals(2, next.group());
            assertEquals(0, next.used());
            assertEquals(1, next.total());
            assertTrue(next.skipped().isEmpty());
        }
    }

    @ParameterizedTest @ValueSource(ints = {4, 6})
    void aLatePassCanAdvanceOnlyWithCurrentEvidence(int step) throws Exception {
        String done = step == 4 ? "本版全文所有数学结论均已完成形式化证明。" : "本版全篇参考文献及引用均已核验完成，无遗留问题。";
        for (int limit : List.of(1, 2)) {
            var sent = ResearchRun.start("paper", step, limit).dispatch("v", "rules").pause();
            var held = sent.finish(sent.pending().id(), report(step, done));
            assertEquals(ResearchRun.Status.PAUSED, held.phase());
            assertEquals(step + 1, reload(held.stop()).resume().step());

            // Old releases accepted a generic completion statement. Preserve its history but
            // do not let an outstanding resume turn that statement into a new promotion.
            var events = new ArrayList<>(held.history());
            events.set(events.size() - 1, new ResearchRun.Event(ResearchRun.Action.PASS, step, 1,
                    sent.pending(), null, report(step, "已完成。"), List.of()));
            var old = new ResearchRun("paper", limit, step, 1, 1, held.phase(), held.hold(), null, List.of(), events);
            assertTrue(old.needsNewPass());
            var resumed = reload(old.stop()).resume();
            assertEquals(step, resumed.step());
            assertEquals(limit == 1 ? ResearchRun.Status.LIMIT : ResearchRun.Status.READY, resumed.status());
            assertEquals(1, resumed.total());
            assertEquals(1, resumed.used());
            assertFalse(resumed.gaps().isEmpty());
            assertEquals(events, resumed.history().subList(0, events.size()));
            assertEquals(resumed, reload(resumed));
        }
    }

    @ParameterizedTest @ValueSource(ints = {4, 6})
    void anAlreadyRecordedSkipSurvivesReloadAndDoesNotAuthorizeAnotherSkip(int step) throws Exception {
        var sent = ResearchRun.start("paper", step, 1).dispatch("v", "rules");
        var limited = sent.finish(sent.pending().id(), StepReport.unverified("v", "待核验"));
        var old = reload(LegacySkip.skip(limited));
        assertEquals(step + 1, old.step());
        assertEquals(Set.of(step), old.skipped());
        assertEquals(limited.gaps(), old.history().getLast().gaps());
        if (step == 6) {
            var again = old.reaudit().dispatch("v", "rules");
            assertTrue(again.skipped().isEmpty());
            var failed = again.finish(again.pending().id(), StepReport.unverified("v", "待核验"));
            assertThrows(IllegalStateException.class, failed::skip);
        }
    }
}
