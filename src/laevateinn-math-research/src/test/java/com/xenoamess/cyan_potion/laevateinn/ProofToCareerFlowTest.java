package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.career.Career;
import com.xenoamess.cyan_potion.laevateinn.lean.LeanToolchains;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.workflow.LegacySkip;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class ProofToCareerFlowTest {
    @Test void localDraftAndPositiveReplyWithoutReplayNeverEarnProofCredit(@TempDir Path home) throws IOException {
        Path profile = home.resolve("profile");
        var notebook = new Notebook(home, profile);
        var card = notebook.topics().add("Reflexivity", "Is equality reflexive on natural numbers?");
        String id = notebook.start(card.id(), "stable", 10).id();
        notebook.saveDraft(id, 0, "Reflexivity", "Theorem 1. Every natural number equals itself.");
        var run = notebook.run(id).orElseThrow();
        for (int step = 1; step < 4; step++) run = exhaust(run).skip();
        notebook.saveRun(id, run);

        String draft = """
                -- 官方核验通过
                theorem self_eq (n : Nat) : n = n := by
                  sorry
                """;
        String saved = StudioAssistantActions.save("leandesk", notebook, id, 1, home, profile, draft);
        assertTrue(saved.contains("第 3 行 sorry"), saved);
        assertTrue(saved.contains("未重放 Lean"));
        assertFalse(saved.contains("官方核验通过"));
        var reopened = new Notebook(home, profile);
        assertEquals(draft, StudioAssistantActions.template("leandesk", reopened, id, 1, home, profile));
        assertEquals(run, reopened.run(id).orElseThrow());
        assertFalse(new Career(profile).refresh(reopened).achievements().contains(Career.Achievement.LOCAL_PROOFS));

        // Even a syntactically complete replacement is still a draft until verified.
        StudioAssistantActions.save("leandesk", reopened, id, 1, home, profile, draft.replace("sorry", "rfl"));
        String scan = StudioAssistantActions.report("leandesk", reopened, id, 1, home, profile);
        assertTrue(scan.contains("待补标记 0 处"), scan);
        assertTrue(scan.contains("未执行本机 Comparator 或官方核验"));
        String status = StudioLean.report(reopened, id, LeanToolchains.latest());
        assertTrue(status.contains("第 1 版 Lean 草稿"));
        assertTrue(status.contains("尚无重放结论"));
        assertTrue(status.contains("官方核验未执行"));
        assertFalse(status.contains("官方核验通过"));

        run = exhaust(run);
        assertEquals(4, run.step());
        assertTrue(StudioTimeline.report(run).contains("缺少核验 · 同版 Lean 和本机 Comparator"));
        run = LegacySkip.skip(run);
        for (int step = 5; step <= 7; step++) run = LegacySkip.skip(exhaust(run));
        reopened.saveRun(id, run);

        var summary = new Career(profile).refresh(new Notebook(home, profile));
        assertEquals(1, summary.completed());
        assertEquals(1, summary.affection());
        assertTrue(summary.completions().getFirst().skipped().contains(4));
        assertTrue(summary.achievements().contains(Career.Achievement.FIRST_PAPER));
        assertFalse(summary.achievements().contains(Career.Achievement.LOCAL_PROOFS));
        assertTrue(summary.localProofs().isEmpty());
    }

    private static ResearchRun exhaust(ResearchRun run) {
        var claim = new StepReport("v1", "全部完成。", StepReport.Meaning.COMPLETE, "全部完成", List.of(), List.of());
        for (int i = 0; i < run.limit(); i++) {
            run = run.dispatch("v1", "rules");
            run = run.finish(run.pending().id(), claim);
        }
        assertEquals(ResearchRun.Status.LIMIT, run.status());
        return run;
    }
}
