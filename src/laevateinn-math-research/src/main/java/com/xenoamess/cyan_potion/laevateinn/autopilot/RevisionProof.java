package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.xenoamess.cyan_potion.laevateinn.lesson.LessonBook;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.OutboundMaterial;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.ProofScratch;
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
        return previousReport(book, id, revision, profile, account, harness).map(StepReport::revision);
    }

    public static Optional<ProofScratch.Draft> draft(Notebook book, String id, String revision, Path profile,
                                                      String account, String harness) throws IOException {
        var previous = previousReport(book, id, revision, profile, account, harness);
        if (previous.isEmpty()) return Optional.empty();
        var pass = previous.get();
        var stored = new ProofScratch(profile, id, pass.revision(), account, harness).load();
        if (stored.isEmpty()) return stored;
        if (!stored.get().claims().isBlank()) {
            StageReply.checkForRepair(stored.get().claims());
            return stored;
        }
        var answer = StageHistory.precedingAnswer(profile, id, 4, account, harness,
                pass.receipts().getLast().source(), pass.revision());
        if (answer.isEmpty()) return stored;
        // Restore just the submitted array, never the surrounding answer, diagnostics or opinion.
        try {
            var prior = StageReply.parse(answer.get());
            if (prior.meaning() != StepReport.Meaning.COMPLETE || !prior.gaps().isEmpty()
                    || !prior.summary().equals(pass.reply()) || !prior.quote().equals(pass.quote())) return stored;
            var data = prior.data();
            ProofSubmission.validate(data, true);
            var claims = data.get("claims").toString();
            OutboundMaterial.check(claims, true);
            StageReply.checkForRepair(claims);
            var files = stored.get();
            return Optional.of(new ProofScratch.Draft(files.challenge(), files.solution(), claims));
        } catch (IOException invalid) {
            // A malformed optional inventory cannot block access to a checked scratch draft.
            return stored;
        }
    }

    private static Optional<StepReport> previousReport(Notebook book, String id, String revision, Path profile,
                                                        String account, String harness) throws IOException {
        if (revision == null || revision.isBlank()) return Optional.empty();
        // Approval previews use the same transition as dispatch, without recording it.
        var run = book.run(id).map(saved -> saved.reproveIfChanged(revision)).orElse(null);
        if (run == null || run.step() != 4
                || run.pending() != null && !run.pending().revision().equals(revision)) return Optional.empty();

        // Pauses, group decisions and further proof attempts can follow the original editing event.
        // Never look past a newer revision, a different proof pass or a change of research question.
        ResearchRun.Event edit = null;
        for (var event : run.history().reversed()) {
            if (event.action() == ResearchRun.Action.DERIVE) break;
            if (event.action() == ResearchRun.Action.REPROVE || ResearchRun.requiresRevisionProof(event)) {
                String target = event.action() == ResearchRun.Action.REPROVE
                        ? event.proofRevision() : event.report().revision();
                if (edit != null || !target.equals(revision)) break;
                edit = event;
            }
            if (event.step() != 4 || event.action() != ResearchRun.Action.PASS) continue;
            // A local save has no editing request. The preceding proof pass identifies its
            // candidate, which must still be the immediately preceding archived edition.
            if (edit == null || event.attempt() == null) break;
            String prior = event.attempt().revision();
            if (edit.attempt() != null && !edit.attempt().revision().equals(prior)) break;
            var report = event.report();
            if (report == null || !prior.equals(report.revision()) || !report.gaps(4).isEmpty()) break;
            // withOpinion records the independent request last. Legacy passes may lack this binding.
            var opinion = report.receipts().getLast();
            if (opinion.check() != StepReport.Check.MODEL_OPINION) break;
            var store = book.store();
            int edition = store.open(id).versions().size();
            if (edition < 2 || !prior.equals(LessonBook.archivedRevision(store, id, edition - 1))
                    || !LessonBook.revision(store, id).equals(revision)
                    || book.harness(id).filter(mode -> mode.name().equals(harness)).isEmpty()
                    || !StageHistory.containsRequest(profile, id, 4, account, harness, opinion.source(), prior)) break;
            return Optional.of(report);
        }
        return Optional.empty();
    }
}
