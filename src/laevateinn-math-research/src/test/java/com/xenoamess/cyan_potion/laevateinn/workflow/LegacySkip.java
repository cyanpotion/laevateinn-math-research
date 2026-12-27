package com.xenoamess.cyan_potion.laevateinn.workflow;

import java.util.ArrayList;
import java.util.List;

/** Reconstruct pre-migration checkpoints for tests that read historical manual skips. */
public final class LegacySkip {
    private LegacySkip() { }

    public static ResearchRun skip(ResearchRun run) {
        if (run.step() != 4 && run.step() != 6) return run.skip();
        if (run.status() != ResearchRun.Status.LIMIT) throw new IllegalStateException("旧版也须达到本组上限");
        var history = new ArrayList<>(run.history());
        history.add(new ResearchRun.Event(ResearchRun.Action.SKIP, run.step(), run.group(),
                null, null, null, run.gaps()));
        return new ResearchRun(run.id(), run.limit(), run.step() + 1, 1, 0, ResearchRun.Status.READY,
                ResearchRun.Hold.NONE, null, List.of(), history);
    }
}
