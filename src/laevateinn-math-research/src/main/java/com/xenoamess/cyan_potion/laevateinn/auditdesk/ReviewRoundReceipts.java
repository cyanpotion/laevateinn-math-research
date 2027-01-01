package com.xenoamess.cyan_potion.laevateinn.auditdesk;

import static com.xenoamess.cyan_potion.laevateinn.ReportText.reportText;

import com.xenoamess.cyan_potion.laevateinn.lesson.LessonBook;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Action;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Check;

import java.io.IOException;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.UUID;

/** Display-only counts from the paper checkpoint. Never follow receipt paths or infer a score or a pass. */
final class ReviewRoundReceipts {
    private ReviewRoundReceipts() { }

    static String summary(Notebook notebook, String id, int edition) throws IOException {
        var run = notebook.run(id).orElse(null);
        if (run == null) return "";
        var counted = new HashSet<UUID>();
        int reviews = 0, supplements = 0;
        String prefix = "v" + edition + "-";
        String revision = null;
        for (int i = 1; i < run.history().size(); i++) {
            var event = run.history().get(i);
            // Supplementary reviews settle as retries while the citation audit is outstanding.
            if (event.action() != Action.RETRY && !(event.step() == 5 && event.action() == Action.PASS)) continue;
            var attempt = event.attempt();
            if (attempt == null || attempt.calls() == null || !attempt.revision().startsWith(prefix)
                    || event.report() == null || !attempt.revision().equals(event.report().revision())
                    || !dispatched(run, i)) continue;
            UUID request = independent(run, i);
            if (request == null || !matches(event.report(), request)) continue;
            // The workflow key covers the archived source, unlike the local scorecard key.
            if (revision == null) revision = LessonBook.archivedRevision(notebook.store(), id, edition);
            if (!revision.equals(attempt.revision()) || !counted.add(request)) continue;
            if (event.step() == 5) reviews++;
            else supplements++;
        }
        if (counted.isEmpty()) return "";
        var out = new StringBuilder(reportText("论文历程中的本版审稿回执"));
        if (reviews > 0) out.append(reportText("\n第 5 步自动审稿 ")).append(reviews).append(reportText(" 轮"));
        if (supplements > 0) out.append(reportText("\n第 6 步补审 ")).append(supplements).append(reportText(" 轮"));
        return out.toString();
    }

    private static boolean dispatched(ResearchRun run, int index) {
        var event = run.history().get(index);
        var sent = run.history().get(index - 1);
        var attempt = event.attempt();
        return sent.action() == Action.DISPATCH && sent.report() == null && sent.instructionReceipt() == null
                && sent.instruction() == null && event.instruction() == null && attempt.equals(sent.attempt())
                && attempt.number() > 0 && attempt.group() > 0
                && attempt.step() == event.step() && attempt.group() == event.group()
                && attempt.step() == sent.step() && attempt.group() == sent.group()
                && attempt.id().equals(run.id() + "-attempt-" + index);
    }

    private static UUID independent(ResearchRun run, int index) {
        var event = run.history().get(index);
        var attempt = event.attempt();
        var calls = attempt.calls();
        var delivery = event.instructionReceipt();
        if (delivery == null) return calls.independent();
        if (!delivery.answered() || !delivery.coordinator().equals(calls.coordinator())) return null;
        if (delivery.resumedReview() == null) return calls.independent();
        if (!delivery.sameTurn().isEmpty()) return null;
        // Only resumed reviews need the workflow's full interruption-chain check on the prefix at dispatch.
        try {
            var pending = new ResearchRun(run.id(), run.limit(), event.step(), attempt.group(), attempt.number() - 1,
                    ResearchRun.Status.PENDING, ResearchRun.Hold.NONE, attempt,
                    run.history().get(index - 1).gaps(), run.history().subList(0, index));
            var original = event.step() == 5 ? pending.interruptedReview() : pending.interruptedBlindReview();
            return original.filter(delivery.resumedReview()::equals).orElse(null);
        } catch (IllegalArgumentException inconsistentHistory) {
            return null;
        }
    }

    private static boolean matches(StepReport report, UUID request) {
        if (report.meaning() != StepReport.Meaning.COMPLETE && report.meaning() != StepReport.Meaning.INCOMPLETE)
            return false;
        var seen = EnumSet.noneOf(Check.class);
        var reviewer = ResearchRun.automaticReviewer(request.toString());
        String location = "research/reviews/" + reviewer + ".json";
        for (var receipt : report.receipts()) {
            if (!report.revision().equals(receipt.revision()) || !seen.add(receipt.check())) return false;
            if ((receipt.check() == Check.REVIEW || receipt.check() == Check.NO_IMPROVEMENTS)
                    && (!reviewer.equals(receipt.source()) || !location.equals(receipt.location()))) return false;
        }
        return seen.contains(Check.REVIEW) && StepReport.required(5).containsAll(seen);
    }
}
