package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.career.Career;
import com.xenoamess.cyan_potion.laevateinn.career.FailureReviews;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;

import java.awt.Color;
import java.io.IOException;
import java.util.List;

/** A single local review. The career list keeps identifiers only and every confirmation rechecks its evidence. */
record StudioCareerReview(int index, FailureReviews.Pending selected, List<String> lines) {
    private static final Color INK = new Color(0x143E37);
    private static final Color GOLD = new Color(0x925C1B);
    private static final Color MUTED = new Color(0x58685D);
    private static final List<String> FIELDS = List.of("陈述", "条件", "反例", "假设核对", "违反结论", "复验");

    static StudioCareerReview open(Career career, Notebook notebook, FailureReviews.Pending selected, int index) {
        try {
            var rows = switch (selected) {
                case FailureReviews.Overlap overlap -> comparison(overlap.comparison(notebook));
                case FailureReviews.Refutation refutation -> {
                    var details = career.inspectRefutation(notebook, refutation);
                    for (String text : details) StudioAssistantActions.checkedExcerpt(text);
                    yield details;
                }
            };
            return new StudioCareerReview(index, selected, rows);
        } catch (IOException | RuntimeException invalid) {
            // Other targets remain available. A stale or sensitive record gets no confirmation button.
            return new StudioCareerReview(index, selected, List.of());
        }
    }

    private static List<String> comparison(byte[] bytes) throws IOException {
        var lines = StudioSearchHistory.opening(bytes, true, false).lines().toList();
        for (int i = 6; i + 1 < lines.size(); i++) {
            if (!lines.get(i).equals("覆盖关系 覆盖核心问题")) continue;
            var entry = lines.subList(i - 6, i + 2);
            if (entry.stream().noneMatch(line -> line.contains("（内容已隐藏）"))) return List.copyOf(entry);
        }
        return List.of();
    }

    boolean canConfirm() { return !lines.isEmpty(); }

    void paint(StudioCanvas c, int count) {
        c.title(c.tr("ui.careerReview.letSReviewTogether"), 86, 164, 33, INK);
        boolean refuted = selected instanceof FailureReviews.Refutation;
        String label = refuted ? c.tr("ui.careerReview.contradictionsFoundInTheConjecture") : c.tr("ui.careerReview.researchThatEndsByChoosing");
        c.text(label + "    " + (index + 1) + " / " + count, 256, 162, 19, GOLD);
        c.button("career_review_back", c.tr("ui.careerReview.returnToAcademicCareer"), 679, 125, 155, 45, false, false);
        if (!canConfirm()) {
            String source = refuted ? c.tr("ui.careerReview.reviewCounterexamplesInConjectures") : c.tr("ui.careerReview.researchProcessVerificationOfThe");
            c.lines(c.tr("ui.careerReview.failedToVerifyTheLocal") + source + c.tr("ui.careerReview.pleaseRefreshTheFileAgain"),
                    87, 240, 738, 21, 4, MUTED);
        } else {
            if (selected instanceof FailureReviews.Refutation example) paintExample(c, example);
            else paintOverlap(c);
            c.lines(c.tr("ui.careerReview.theSameTargetCanOnly"), 87, 609, 737, 18, 1, MUTED);
            c.button("career_review_done", refuted ? c.tr("ui.careerReview.verifiedTheOriginalTargetCannot") : c.tr("ui.careerReview.theOriginalTextHasBeen"),
                    556, 649, 276, 48, true, false);
        }
        if (index > 0) c.button("career_review_prev", c.tr("ui.careerReview.previousItem"), 87, 649, 144, 48, false, false);
        if (index + 1 < count) c.button("career_review_next", c.tr("ui.careerReview.nextStep"), 249, 649, 144, 48, false, false);
    }

    private void paintExample(StudioCanvas c, FailureReviews.Refutation example) {
        c.lines(c.tr("ui.careerReview.laevateinnIsThisCounterexampleRefuting"), 87, 211, 737, 20, 2, INK);
        c.text(c.tr("caption.accountActions.line") + example.edition() + c.tr("ui.careerReview.editorSpeculations") + example.pageId().toString().substring(0, 8)
                + c.tr("ui.careerReview.evidence") + example.evidenceId().toString().substring(0, 8), 87, 261, 18, GOLD);
        for (int i = 0; i < FIELDS.size(); i++) {
            int y = 294 + 46 * i;
            c.text(FIELDS.get(i), 87, y, 17, GOLD);
            c.lines(lines.get(i), 183, y, 642, 17, 2, INK);
        }
        c.lines(c.tr("ui.careerReview.pleaseCheckTheEntireText"), 87, 577, 737, 18, 1, MUTED);
    }

    private void paintOverlap(StudioCanvas c) {
        c.lines(c.tr("ui.careerReview.laevateinnLetSTakeA"),
                87, 211, 737, 21, 2, INK);
        c.lines(lines.get(0), 87, 282, 737, 20, 1, GOLD);
        c.lines(lines.get(3), 87, 313, 737, 19, 1, MUTED);
        c.lines(lines.get(4), 87, 353, 737, 19, 2, INK);
        c.lines(lines.get(5), 87, 415, 737, 19, 2, INK);
        c.lines(lines.get(7), 87, 478, 737, 19, 3, INK);
        c.lines(c.tr("ui.careerReview.theAboveExcerptIsTaken"), 87, 577, 737, 18, 1, MUTED);
    }
}
