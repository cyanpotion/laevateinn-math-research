package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.auditdesk.ReviewAdjudication;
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
import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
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
        return review(basis, proof, contribution, efficiency, null);
    }

    private String review(String basis, String proof, String contribution, String efficiency,
                          ReviewAdjudication ruling) throws IOException {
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
        if (ruling != null) form = form.replace(PRIVATE, PRIVATE + "，另核实空边集情形。") + "\n" + ruling.marker();
        var saved = ReviewStageArchive.save(book, run.id(), 1, HOME, profile, reviewer,
                ReviewStageArchive.withDecision(form, reviewer, ResearchRun.automaticReviewer(calls.coordinator().toString()), true,
                        "a".repeat(64), "b".repeat(64)));
        assertTrue(saved.complete());
        if (ruling != null) assertTrue(saved.paired());
        var sent = run.dispatch(revision, rules, calls);
        var receipts = new ArrayList<StepReport.Receipt>();
        receipts.add(new StepReport.Receipt(StepReport.Check.REVIEW, revision, reviewer, saved.location()));
        receipts.add(new StepReport.Receipt(StepReport.Check.NO_IMPROVEMENTS, revision, reviewer, saved.location()));
        if (ruling != null) receipts.add(new StepReport.Receipt(StepReport.Check.EQUAL_REVIEWS, revision,
                StepReport.ADJUDICATION, saved.location()));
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
        assertTrue(StudioDesk.reviewProgress(active, 1).contains("两轮评分可以不同，主笔会逐项复核差异"));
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

    private static ResearchRun retry(ResearchRun ready, String policy, StepReport report) {
        var sent = ready.dispatch(report.revision(), policy, ResearchRun.CallIds.random());
        return sent.finish(sent.pending().id(), report);
    }

    @Test void onlyANewScorecardCanReopenComparisonAcrossRejectedSearches() throws Exception {
        review("same", "3", "4", "不适用");
        review("same", "3.5", "4", "不适用");
        var prior = run.extend();
        assertTrue(StudioReviewScores.comparison(book, profile, prior, 1).contains("证明完整度 3→3.5"));

        String issue = "独立复核缺少可核对的网页来源，未采纳本轮意见。请重新检索并核对公开原文。";
        var gap = StepReport.localRetry(revision, issue);
        var once = retry(prior, rules, gap);
        run = retry(once, rules, gap).extend();
        for (var waiting : List.of(once, run, run.dispatch(revision, rules, ResearchRun.CallIds.random()))) {
            assertEquals("", StudioDesk.reviewScores(book, profile, waiting, 1).get(20, TimeUnit.SECONDS));
        }

        review("same", "4.5", "4", "不适用");
        var latest = run.history().getLast();
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        var restored = mapper.readValue(mapper.writeValueAsBytes(run), ResearchRun.class);
        for (var active : List.of(restored, restored.dispatch(revision, rules, ResearchRun.CallIds.random()))) {
            assertEquals("近两轮原分 11 项中 1 项不同 · 证明完整度 3.5→4.5",
                    StudioDesk.reviewScores(book, profile, active, 1).get(20, TimeUnit.SECONDS));
        }

        var claimed = new StepReport(revision, issue, StepReport.Meaning.INCOMPLETE, issue, List.of(issue), List.of());
        for (var interrupted : List.of(retry(prior, rules, claimed),
                retry(prior, rules, StepReport.localRetry("other", issue)), retry(prior, "other", gap),
                retry(prior.instruct("new", PRIVATE), rules, gap), once.instruct("new", PRIVATE))) {
            var next = interrupted.dispatch(revision, rules, latest.attempt().calls());
            var resumed = next.finish(next.pending().id(), latest.report()).extend();
            assertEquals("", StudioReviewScores.comparison(book, profile, resumed, 1));
        }
    }

    @Test void adjudicationLeavesOriginalScoresVisibleWhileTheRecheckIsPending() throws Exception {
        review("same", "3.5", "4", "不适用");
        var prior = run;
        var four = BigDecimal.valueOf(4);
        var ruling = new ReviewAdjudication(prior.history().getLast().report().receipts().getFirst().source(),
                Map.of("基础·证明完整度", new ReviewAdjudication.Finding(BigDecimal.valueOf(3.5), four, "finite tree", PRIVATE)));
        String location = review("same", "4", "4", "不适用", ruling);
        var latest = run.history().getLast();
        var ready = run.extend();
        String status = StudioDesk.reviewProgress(ready, 1);
        assertTrue(status.contains("原分不同，主笔已逐项复核"), status);
        assertFalse(status.contains("同分"), status);
        assertTrue(status.contains("上轮待核回执 · 改动补验"), status);
        assertTrue(StudioReview.template(ready).contains("同版记录 · 原分不同，主笔已逐项复核"));
        assertEquals("近两轮原分 11 项中 1 项不同 · 证明完整度 3.5→4",
                StudioReviewScores.comparison(book, profile, ready, 1));
        var sent = prior.dispatch(revision, rules, latest.attempt().calls());
        var receipts = latest.report().receipts();
        var match = receipts.getLast();
        for (var invalid : List.of(match, new StepReport.Receipt(match.check(), "old", match.source(), location),
                new StepReport.Receipt(match.check(), revision, match.source(), "research/reviews/other.json"))) {
            var altered = new ArrayList<>(receipts);
            if (invalid == match) altered.add(match);
            else altered.set(2, invalid);
            var changed = new StepReport(revision, PRIVATE, StepReport.Meaning.INCOMPLETE, "", List.of(PRIVATE), altered, 1);
            assertEquals(StudioReviewScores.Match.NONE, StudioReviewScores.match(changed));
            assertFalse(StudioDesk.reviewProgress(sent.finish(sent.pending().id(), changed).extend(), 1)
                    .contains("上轮原分不同，主笔已逐项复核"));
        }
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
