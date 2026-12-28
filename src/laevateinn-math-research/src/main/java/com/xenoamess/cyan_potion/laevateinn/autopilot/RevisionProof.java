package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.xenoamess.cyan_potion.laevateinn.lesson.LessonBook;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.StageHistory;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Optional;

/** Locate a prior workspace for a revision. Its files remain unverified drafts under the current delegation. */
public final class RevisionProof {
    private RevisionProof() {}

    public static Optional<String> previous(Notebook book, String id, String revision, Path profile,
                                            String account, String harness) throws IOException {
        var run = book.run(id).orElse(null);
        if (run == null || run.step() != 4
                || run.pending() != null && !run.pending().revision().equals(revision)) return Optional.empty();

        // Pauses, group decisions and further proof attempts can follow the original editing event.
        // Never look past a newer revision, a different proof pass or a change of research question.
        String prior = null;
        for (var event : run.history().reversed()) {
            if (event.action() == ResearchRun.Action.DERIVE) break;
            if (ResearchRun.requiresRevisionProof(event)) {
                if (prior != null || !event.report().revision().equals(revision)) break;
                prior = event.attempt().revision();
            }
            if (event.step() != 4 || event.action() != ResearchRun.Action.PASS) continue;
            var report = event.report();
            if (prior == null || event.attempt() == null || !prior.equals(event.attempt().revision())
                    || report == null || !prior.equals(report.revision()) || !report.gaps(4).isEmpty()) break;
            // withOpinion records the independent request last. Legacy passes may lack this binding.
            var opinion = report.receipts().getLast();
            if (opinion.check() != StepReport.Check.MODEL_OPINION) break;
            var store = book.store();
            int edition = store.open(id).versions().size();
            if (edition < 2 || !prior.equals(LessonBook.archivedRevision(store, id, edition - 1))
                    || !LessonBook.revision(store, id).equals(revision)
                    || book.harness(id).filter(mode -> mode.name().equals(harness)).isEmpty()
                    || !StageHistory.containsRequest(profile, id, 4, account, harness, opinion.source(), prior)) break;
            return Optional.of(prior);
        }
        return Optional.empty();
    }
}
