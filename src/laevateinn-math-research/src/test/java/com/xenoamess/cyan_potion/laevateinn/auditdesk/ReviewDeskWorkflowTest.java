package com.xenoamess.cyan_potion.laevateinn.auditdesk;

import com.xenoamess.cyan_potion.laevateinn.lesson.LessonBook;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Check;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Receipt;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ReviewDeskWorkflowTest {
    private static final Path HOME = Path.of("");
    private static final String PRIVATE = "未验证的原始意见";
    @TempDir Path root;

    private String start(Notebook book) throws IOException {
        var card = book.topics().add("Tree paths", "Which trees have exactly two leaves?");
        String id = book.start(card.id(), "stable", 3).id();
        book.saveDraft(id, "Tree paths", "Consider a finite tree.");
        return id;
    }

    private static ResearchRun round(ResearchRun run, String revision, boolean paired) {
        var sent = run.dispatch(revision, "rules", ResearchRun.CallIds.random());
        var attempt = sent.pending();
        var calls = attempt.calls();
        String reviewer = ResearchRun.automaticReviewer(calls.independent().toString());
        String writer = ResearchRun.automaticReviewer(calls.coordinator().toString());
        String path = "research/reviews/" + reviewer + ".json";
        var review = new Receipt(Check.REVIEW, revision, reviewer, path);
        var clear = new Receipt(Check.NO_IMPROVEMENTS, revision, reviewer, path);
        String done = "本轮审稿已完成。";
        var report = paired
                ? new StepReport(revision, done, StepReport.Meaning.COMPLETE, done, List.of(),
                        List.of(review, new Receipt(Check.EQUAL_REVIEWS, revision, "ReviewScorer", path),
                                clear, new Receipt(Check.RECHECKED, revision, writer, path)))
                        .withReviewDecision("c".repeat(64), "d".repeat(64))
                : new StepReport(revision, done, StepReport.Meaning.COMPLETE, done,
                        List.of(PRIVATE), List.of(review, clear), 1);
        return sent.finish(attempt.id(), report).withInstructionReceipt(attempt,
                new ResearchRun.InstructionReceipt(calls.coordinator(), true, List.of()));
    }

    @Test void shelvedSupplementaryReceiptsSurviveAColdReopenWithoutTheLocalProfile() throws IOException {
        var book = new Notebook(root, root);
        String id = start(book);
        String revision = LessonBook.archivedRevision(book.store(), id, 1);
        var run = round(round(ResearchRun.start(id, 6, 3), revision, false), revision, true);
        assertEquals(ResearchRun.Action.RETRY, run.history().getLast().action());
        var sent = run.dispatch(revision, "rules");
        String done = "本版全篇参考文献及引用均已核验完成，无遗留问题。";
        var audit = StepReport.required(6).stream()
                .map(check -> new Receipt(check, revision, PRIVATE + check, PRIVATE + check)).toList();
        run = sent.finish(sent.pending().id(), new StepReport(revision, done, StepReport.Meaning.COMPLETE,
                done, List.of(), audit));
        assertEquals(7, run.step());
        for (int i = 0; i < run.limit(); i++) {
            run = run.dispatch(revision, "rules");
            run = run.finish(run.pending().id(), StepReport.unverified(revision, PRIVATE));
        }
        var shelved = book.saveRun(id, run.skip());
        assertEquals(ResearchRun.Status.SHELVED, shelved.status());

        Path fresh = root.resolve("fresh");
        var reopened = new Notebook(root, fresh);
        String text = ReviewDesk.report(reopened, id, 1, HOME, fresh);
        assertEquals("""
                同行评审 · 第 1 版
                论文历程中的本版审稿回执
                第 6 步补审 2 轮
                本机没有本版的评分和意见明细。
                可在「研究记录 → 研究历程」回看审稿进度。""", text);
        assertEquals("", ReviewDesk.excerpt(reopened, id, 1, HOME, fresh));
        assertFalse(Files.exists(fresh.resolve("reviews")));
        assertEquals(shelved, reopened.run(id).orElseThrow());
    }

    @Test void earlierLocalScoresDoNotHideCurrentWorkflowOrLeakIntoItsReport() throws IOException {
        var book = new Notebook(root, root);
        String id = start(book);
        String form = ReviewDesk.template(book, id, 1, HOME, root)
                .replace("审稿编号=", "审稿编号=review-1")
                .replace("\n意见=\n", "\n意见=这是旧版意见。\n");
        ReviewDesk.save(book, id, 1, HOME, root, form);
        String local = ReviewDesk.report(book, id, 1, HOME, root);
        String first = LessonBook.archivedRevision(book.store(), id, 1);
        var prior = book.saveRun(id, round(ResearchRun.start(id, 5, 3), first, false));
        assertEquals(local, ReviewDesk.report(book, id, 1, HOME, root));
        book.saveDraft(id, "Tree paths", "Let T be a tree with two leaves.");
        String previous = ReviewDesk.report(book, id, 1, HOME, root);
        String revision = LessonBook.archivedRevision(book.store(), id, 2);
        var run = round(round(prior, revision, false), revision, true);
        assertEquals(6, run.step());
        book.saveRun(id, round(run, revision, false));
        String text = ReviewDesk.report(book, id, 2, HOME, root);
        assertTrue(text.contains("第 5 步自动审稿 2 轮") && text.contains("第 6 步补审 1 轮"), text);
        assertTrue(text.contains("第 1 版") && text.contains("本机没有本版"), text);
        assertFalse(text.contains("本版缺审稿") || text.contains("尚无匹配") || text.contains("旧版意见"), text);
        assertEquals("", ReviewDesk.excerpt(book, id, 2, HOME, root));
        assertEquals(previous, ReviewDesk.report(book, id, 1, HOME, root));
    }

    @ParameterizedTest @ValueSource(ints = {5, 6})
    void resumedReviewCountsOnlyTheOriginalRequestAndCannotBeReplayed(int step) throws IOException {
        var book = new Notebook(root, root);
        String id = start(book);
        String revision = LessonBook.archivedRevision(book.store(), id, 1);
        var first = ResearchRun.start(id, step, 3).dispatch(revision, "rules", ResearchRun.CallIds.random());
        var original = first.pending().calls().independent();
        var run = first.interrupted(first.pending().id(), PRIVATE).recover();
        String reviewer = ResearchRun.automaticReviewer(original.toString());
        var sheet = new Receipt(Check.REVIEW, revision, reviewer, "research/reviews/" + reviewer + ".json");
        var report = new StepReport(revision, PRIVATE, StepReport.Meaning.INCOMPLETE, PRIVATE,
                List.of(PRIVATE), List.of(sheet));
        for (int i = 0; i < 2; i++) {
            var sent = run.dispatch(revision, "rules", ResearchRun.CallIds.random());
            var attempt = sent.pending();
            assertEquals(i == 0, (step == 5 ? sent.interruptedReview() : sent.interruptedBlindReview()).isPresent());
            run = sent.finish(attempt.id(), report).withInstructionReceipt(attempt,
                    new ResearchRun.InstructionReceipt(attempt.calls().coordinator(), true, List.of(), original));
        }
        book.saveRun(id, run);
        String text = ReviewDesk.report(book, id, 1, HOME, root);
        assertTrue(text.contains(step == 5 ? "第 5 步自动审稿 1 轮" : "第 6 步补审 1 轮"), text);
        assertFalse(text.contains(PRIVATE) || text.contains(reviewer));
    }

    @Test void onlyTheSelectedArchivedRevisionSuppliesReceipts() throws IOException {
        var book = new Notebook(root, root);
        String id = start(book);
        String revision = LessonBook.archivedRevision(book.store(), id, 1);
        book.saveRun(id, round(ResearchRun.start(id, 5, 3), revision, false));
        book.saveDraft(id, "Tree paths", "New draft");
        String old = ReviewDesk.report(book, id, 1, HOME, root);
        assertTrue(old.contains("历史版本只读") && old.contains("第 5 步自动审稿 1 轮"), old);
        assertTrue(ReviewDesk.report(book, id, 2, HOME, root).contains("截至此版还没有审稿记录"));
    }

    @Test void foreignSourceUnsafeLocationDuplicateAndWrongDigestAreNotEvidence() throws IOException {
        var book = new Notebook(root, root);
        String id = start(book);
        String none = ReviewDesk.report(book, id, 1, HOME, root);
        String revision = LessonBook.archivedRevision(book.store(), id, 1);
        var run = round(ResearchRun.start(id, 5, 3), "v1-" + "0".repeat(64), false);
        for (int i = 0; i < 3; i++) {
            if (run.status() == ResearchRun.Status.LIMIT) run = run.extend();
            var sent = run.dispatch(revision, "rules", ResearchRun.CallIds.random());
            String reviewer = ResearchRun.automaticReviewer(sent.pending().calls().independent().toString());
            String foreign = ResearchRun.automaticReviewer(sent.pending().calls().coordinator().toString());
            var good = new Receipt(Check.REVIEW, revision, reviewer, "research/reviews/" + reviewer + ".json");
            var invalid = switch (i) {
                case 0 -> List.of(good, good);
                case 1 -> List.of(new Receipt(Check.REVIEW, revision, reviewer, "../" + PRIVATE));
                default -> List.of(new Receipt(Check.REVIEW, revision, foreign, "research/reviews/" + foreign + ".json"));
            };
            var report = new StepReport(revision, PRIVATE, StepReport.Meaning.COMPLETE, PRIVATE, List.of(), invalid);
            run = sent.finish(sent.pending().id(), report);
        }
        book.saveRun(id, run);
        assertEquals(none, ReviewDesk.report(book, id, 1, HOME, root));
    }
}
