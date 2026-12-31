package com.xenoamess.cyan_potion.laevateinn.career;

import com.xenoamess.cyan_potion.laevateinn.career.Career.Achievement;
import com.xenoamess.cyan_potion.laevateinn.lesson.LessonBook;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.workflow.LegacySkip;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.IntStream;

import static com.xenoamess.cyan_potion.laevateinn.career.Career.Achievement.*;
import static org.junit.jupiter.api.Assertions.*;

class ResearchAchievementTest {
    @TempDir Path home;

    private Map<Achievement, Instant> refresh(Notebook book, Achievement... expected) throws IOException {
        var summary = new Career(home.resolve("profile")).refresh(book);
        assertEquals(Set.of(expected), summary.achievements());
        assertEquals(summary.achievements(), summary.unlockedAt().keySet());
        return Map.copyOf(summary.unlockedAt());
    }

    @Test void importedReadingAndASecondProfileCannotClaimAnotherAuthorsEditions() throws Exception {
        Path profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        book.importPdf(Files.write(home.resolve("reading.pdf"), PaperPdf.draft("Reading", "Imported example.")));
        refresh(book);

        var card = book.topics().add("Paths", "How many ends does a path have?");
        var manual = refresh(book, MANUAL_TOPIC);
        String id = book.start(card.id(), "stable").id();
        refresh(book, MANUAL_TOPIC, FIRST_PROJECT);
        book.saveDraft(id, 0, "Paths", "First draft.");
        var first = refresh(book, MANUAL_TOPIC, FIRST_PROJECT, FIRST_DRAFT);
        book.saveDraft(id, 1, "Paths", "Second draft.");
        assertEquals(first, refresh(book, MANUAL_TOPIC, FIRST_PROJECT, FIRST_DRAFT));
        book.saveDraft(id, 2, "Paths", "Third draft.");
        var third = refresh(book, MANUAL_TOPIC, FIRST_PROJECT, FIRST_DRAFT, THIRD_EDITION);
        assertEquals(manual.get(MANUAL_TOPIC), third.get(MANUAL_TOPIC));
        first.forEach((award, time) -> assertEquals(time, third.get(award)));

        var elsewhere = new Notebook(home, profile, home.resolve("empty-shelf"));
        assertEquals(third, new Career(profile).refresh(elsewhere).unlockedAt());
        assertEquals(third, new Career(profile).refresh(new Notebook(home, profile)).unlockedAt());
        Path other = home.resolve("other");
        var shared = new Notebook(home, other, book.collection());
        assertEquals(3, shared.store().open(id).versions().size());
        assertTrue(new Career(other).refresh(shared).achievements().isEmpty());
    }

    @Test void onlyAnAdmittedDrawEarnsTheDrawAward() throws Exception {
        var book = new Notebook(Path.of("."), home.resolve("profile"), home.resolve("collection"));
        String batch = """
                {"cutoff":"2025-01-01","candidates":[{"title":"%1$s","question":"%1$s?",
                 "field":"Graph theory","source":"https://example.invalid/fixture","overlap":"clear",
                 "confidence":"中","decision":"未入选","reason":"需复核","condition":"核对推广",
                 "evidence":"Section 2","points":[%2$s]}]}""";
        var rejected = book.topics().accept(10, "", List.of(), batch.formatted("Rejected", "5,5,5,5,5,5,5,null"));
        assertTrue(rejected.cards().isEmpty());
        refresh(book);
        var accepted = book.topics().accept(10, "", List.of(), batch.formatted("Paths", "4,4,4,4,4,5,5,5"));
        assertEquals("B", accepted.cards().getFirst().badge());
        refresh(book, FIRST_DRAW);
    }

    @Test void onlyTheRequestThatIncludesTheInstructionCanEarnSteeringAndOpening() throws Exception {
        var book = new Notebook(home, home.resolve("profile"));
        String id = book.start(book.topics().add("Cycles", "Count cycles.").id(), "stable").id();
        book.saveDraft(id, "Cycles", "Consider finite simple graphs.");
        String revision = LessonBook.revision(book.store(), id);
        var first = book.run(id).orElseThrow().dispatch(revision, "rules");
        var changed = first.instruct("scope", "只考虑连通图。");
        var stale = book.saveRun(id, settle(changed));
        assertEquals(ResearchRun.Action.QUARANTINE, stale.history().getLast().action());
        refresh(book, MANUAL_TOPIC, FIRST_PROJECT, FIRST_DRAFT);

        var next = stale.dispatch(revision, "rules");
        assertEquals(1, next.pending().instructionCount());
        // Opening has a coordinator receipt but no reserved independent call pair.
        var receipt = new ResearchRun.InstructionReceipt(UUID.randomUUID(), true, List.of());
        var passed = book.saveRun(id, settle(next).withInstructionReceipt(next.pending(), receipt));
        assertEquals(receipt, passed.history().getLast().instructionReceipt());
        assertEquals(ResearchRun.Action.PASS, passed.history().getLast().action());
        refresh(book, MANUAL_TOPIC, FIRST_PROJECT, FIRST_DRAFT, STEERING, OPENING);
    }

    @Test void reviewNeedsTwoRoundsAndAnOldCitationSkipCannotEarnAFullRun() throws Exception {
        Path profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        String id = book.start(book.topics().add("Identity", "What is a + 0?").id(), "stable", 2).id();
        book.saveDraft(id, "Identity", "For every natural a, a + 0 = a.");
        String revision = LessonBook.revision(book.store(), id);
        var run = book.run(id).orElseThrow();
        for (int step = 1; step <= 5; step++) {
            assertEquals(step, run.step());
            run = settle(run.dispatch(revision, "rules"));
        }
        assertEquals(ResearchRun.Action.RETRY, run.history().getLast().action());
        book.saveRun(id, run);
        refresh(book, MANUAL_TOPIC, FIRST_PROJECT, FIRST_DRAFT, OPENING, JOURNAL_PLAN, REVISION, LOCAL_PROOFS);
        run = settle(run.dispatch(revision, "rules"));
        assertEquals(6, run.step());
        for (int i = 0; i < run.limit(); i++) {
            var pending = run.dispatch(revision, "rules");
            run = pending.finish(pending.pending().id(), StepReport.unverified(revision, "未核验"));
        }
        run = LegacySkip.skip(run);
        var done = book.saveRun(id, settle(run.dispatch(revision, "rules")));
        assertEquals(ResearchRun.Status.SHELVED, done.status());
        assertEquals(Set.of(6), done.skipped());
        var awards = refresh(new Notebook(home, profile), MANUAL_TOPIC, FIRST_PROJECT, FIRST_DRAFT, OPENING,
                JOURNAL_PLAN, REVISION, LOCAL_PROOFS, PEER_REVIEW, LESSON, FIRST_PAPER);
        assertFalse(awards.containsKey(CITATIONS));
        assertFalse(awards.containsKey(NO_SKIPS));
    }

    @Test void rejectedLessonCannotUnlockOnRefreshOrAfterOnlyRecheckingCitations() throws Exception {
        var profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        var id = book.start(book.topics().add("Trees", "Count leaves.").id(), "stable").id();
        book.saveDraft(id, "Trees", "Consider a tree with two vertices.");
        String revision = LessonBook.revision(book.store(), id);
        var run = book.run(id).orElseThrow();
        for (int step : List.of(1, 2, 3, 4, 5, 5, 6, 7)) {
            assertEquals(step, run.step());
            run = settle(run.dispatch(revision, "outdated"));
        }
        run = book.saveRun(id, run);
        assertEquals(ResearchRun.Action.RECHECK, run.history().getLast().action());
        var career = new Career(profile);
        assertFalse(career.refresh(book).achievements().contains(LESSON));

        book = new Notebook(Path.of("."), profile, book.collection());
        career.observe(book);
        var ledger = new AchievementLedger(profile);
        run = book.saveRun(id, book.run(id).orElseThrow().reaudit());
        var rules = book.rules().snapshot(6, RuleLoader.Role.COORDINATOR).digest();
        run = book.saveRun(id, settle(run.dispatch(revision, rules)));
        assertEquals(7, run.step());
        assertEquals(ResearchRun.Status.READY, run.status());
        assertFalse(ledger.read().containsKey(LESSON.name()));
        assertEquals(0, career.refresh(book).completed());

        var done = book.saveRun(id, settle(run.dispatch(revision, rules)));
        assertEquals(ResearchRun.Status.SHELVED, done.status());
        assertFalse(ledger.read().get(LESSON.name()).backfilled());
        assertEquals(1, career.refresh(book).completed());
    }

    @Test void anOfflineShelfCountsDistinctPapersRatherThanEditionsAtTheTenthFinish() throws Exception {
        Path profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        var shelf = new ShelfLedger(profile);
        var prior = IntStream.range(0, 10).mapToObj(i -> new Career.Completion(
                "paper-" + i, "topic-" + i, 1, "2025-01-01", Set.of(6))).toList();
        shelf.merge(prior.subList(0, 9));
        shelf.merge(List.of(new Career.Completion("paper-0", "topic-0", 2, "2025-02-01", Set.of(6))));
        var nine = new Career(profile).refresh(book);
        assertEquals(9, nine.completed());
        assertFalse(nine.achievements().contains(TEN_PAPERS));
        shelf.merge(List.of(prior.getLast()));
        var ten = new Career(profile).refresh(book);
        assertEquals(10, ten.completed());
        assertTrue(ten.achievements().contains(TEN_PAPERS));
        assertFalse(ten.achievements().contains(HUNDRED_PAPERS));
        assertFalse(ten.achievements().contains(NO_SKIPS));
    }

    // Synthetic workflow receipts exercise the career projection without running providers or Lean.
    private static ResearchRun settle(ResearchRun pending) {
        var attempt = pending.pending();
        var checks = EnumSet.copyOf(StepReport.required(pending.step()));
        if (pending.step() == 3) checks.add(StepReport.Check.TARGET);
        var receipts = checks.stream().map(check -> new StepReport.Receipt(check, attempt.revision(),
                check == StepReport.Check.BLIND ? attempt.id() + "-blind" : attempt.id(),
                "sha256:" + "%032x%032x".formatted(attempt.number(), check.ordinal()))).toList();
        String conclusion = switch (pending.step()) {
            case 4 -> "本版全文所有数学结论均已完成形式化证明。";
            case 6 -> "本版全篇参考文献及引用均已核验完成，无遗留问题。";
            default -> "已完成。";
        };
        return pending.finish(attempt.id(), new StepReport(attempt.revision(), conclusion, StepReport.Meaning.COMPLETE,
                conclusion, List.of(), receipts));
    }
}
