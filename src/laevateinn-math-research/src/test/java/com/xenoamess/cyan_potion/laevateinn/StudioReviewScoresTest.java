package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.auditdesk.ReviewDesk;
import com.xenoamess.cyan_potion.laevateinn.auditdesk.ReviewStageArchive;
import com.xenoamess.cyan_potion.laevateinn.auditdesk.StudioReviewScores;
import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

final class StudioReviewScoresTest {
    private static final Path HOME = Path.of("");
    private static final String PRIVATE = "私稿里的审阅意见 Bearer synthetic";
    @TempDir Path profile;
    private Notebook book;
    private ResearchRun run;
    private String revision;
    private String rules;

    @BeforeEach void paper() throws IOException {
        book = new Notebook(HOME, profile, profile.resolve("collection"));
        String id = book.start(book.topics().add("Trees", "How many leaves?").id(), "stable").id();
        book.saveDraft(id, "Trees", "Consider a finite tree.");
        revision = Stage.revisionOf(book, id);
        rules = book.rules().scoringSnapshot(5, RuleLoader.Role.COORDINATOR).digest();
        run = ResearchRun.start(id, 5, 2);
    }

    private String review(String basis, String proof, String contribution, String efficiency) throws IOException {
        var calls = ResearchRun.CallIds.random();
        String reviewer = ResearchRun.automaticReviewer(calls.independent().toString());
        String form = ReviewDesk.template(book, run.id(), 1, HOME, profile)
                .replace("审稿编号=", "审稿编号=" + reviewer)
                .replace("证据基准=", "证据基准=" + basis)
                .replaceAll("(?m)^((?:基础|已验证贡献)·[^=\\n]+)=$", "$1=4")
                .replaceAll("(?m)^(依据·[^=\\n]+)=$", "$1=" + PRIVATE)
                .replace("基础·证明完整度=4", "基础·证明完整度=" + proof)
                .replace("已验证贡献·研究新颖性=4", "已验证贡献·研究新颖性=" + contribution)
                .replace("基础·研究效率=4", "基础·研究效率=" + efficiency)
                .replace("无建设性意见=", "无建设性意见=是")
                .replace("无实质改进空间=", "无实质改进空间=是");
        var saved = ReviewStageArchive.save(book, run.id(), 1, HOME, profile, reviewer,
                ReviewStageArchive.withDecision(form, reviewer, "auto-" + UUID.randomUUID(), true,
                        "a".repeat(64), "b".repeat(64)));
        assertTrue(saved.complete());
        var sent = run.dispatch(revision, rules, calls);
        var receipts = List.of(new StepReport.Receipt(StepReport.Check.REVIEW, revision, reviewer, saved.location()),
                new StepReport.Receipt(StepReport.Check.NO_IMPROVEMENTS, revision, reviewer, saved.location()));
        var report = new StepReport(revision, PRIVATE, StepReport.Meaning.COMPLETE, PRIVATE,
                List.of("原分 11 项全部为 0", PRIVATE), receipts, 1);
        run = sent.finish(sent.pending().id(), report);
        return saved.location();
    }

    @Test void twoOfElevenRawScoresChangeAcrossTheLatestCompletedPair() throws Exception {
        String first = review("same", "3.5", "4.5", "不适用");
        assertEquals("", StudioReviewScores.comparison(book, profile, run, 1));
        var before = run;
        review("same", "4.5", "3.5", "不适用");
        var active = run.extend(1).dispatch(revision, rules);
        var read = StudioDesk.reviewScores(book, profile, active, 1);
        assertSame(read, StudioDesk.reviewScores(book, profile, active, 1));
        String notice = read.get(20, TimeUnit.SECONDS);
        assertEquals("近两轮原分 11 项中 2 项不同 · 证明完整度 3.5→4.5、贡献新颖性 4.5→3.5", notice);
        assertTrue(StudioDesk.reviewProgress(active, 1).contains("仍须确认连续两轮原分逐项相同"));
        var canvas = new StudioCanvas();
        canvas.g = canvas.frame.createGraphics();
        try {
            assertTrue(canvas.width(notice, 17) <= 588);
        } finally {
            canvas.g.dispose();
        }
        for (var other : List.of(run, run.extend(1).dispatch(revision, "other"), run.extend(1).instruct("new", PRIVATE),
                active.pause(), active.interrupted(active.pending().id(), PRIVATE).recover().extend(1))) {
            assertEquals("", StudioDesk.reviewScores(book, profile, other, 1).get(20, TimeUnit.SECONDS));
        }
        assertEquals("", StudioDesk.reviewScores(book, profile, active, 2).get(20, TimeUnit.SECONDS));
        assertEquals("", StudioDesk.reviewScores(book, profile.resolve("other"), active, 1).get(20, TimeUnit.SECONDS));
        var unrelated = before.dispatch(revision, rules, ResearchRun.CallIds.random());
        var mismatched = unrelated.finish(unrelated.pending().id(), run.history().getLast().report()).extend();
        assertEquals("", StudioReviewScores.comparison(book, profile, mismatched, 1));
        book.store().saveEvidence(run.id(), first, new byte[]{0});
        assertEquals("", StudioDesk.reviewScores(book, profile, active, 1).get(20, TimeUnit.SECONDS));
    }

    @Test void aDifferentBasisOrApplicableSetCannotBeReportedAsScoreMovement() throws Exception {
        review("first", "3", "4", "不适用");
        review("second", "4", "4", "不适用");
        run = run.extend();
        assertEquals("", StudioReviewScores.comparison(book, profile, run, 1));
        review("second", "4.5", "4", "3");
        assertEquals("", StudioReviewScores.comparison(book, profile, run, 1));
        review("second", "4.5", "4", "3.5");
        run = run.extend();
        assertEquals("近两轮原分 12 项中 1 项不同 · 研究效率 3→3.5",
                StudioReviewScores.comparison(book, profile, run, 1));
        var last = run;
        review("second", "4.5", "4", "3.5");
        assertEquals("", StudioReviewScores.comparison(book, profile, run, 1));
        assertEquals("", StudioReviewScores.comparison(book, profile, last, 1));
        review("second", "4", "4", "3.5");
        run = run.extend();
        assertTrue(StudioReviewScores.comparison(book, profile, run, 1).contains("证明完整度 4.5→4"));
        book.saveDraft(run.id(), "Trees", "An updated finite tree.");
        assertEquals("", StudioReviewScores.comparison(book, profile, run, 1));
    }
}
