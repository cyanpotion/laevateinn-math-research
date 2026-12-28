package com.xenoamess.cyan_potion.laevateinn.journal;

import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Delivery;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Event;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Evidence;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Registration;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Type;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.EnumMap;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;

import static com.xenoamess.cyan_potion.laevateinn.journal.JournalPlanner.*;
import static org.junit.jupiter.api.Assertions.*;

class JournalPlannerTest {
    private static final Path PUBLIC = Path.of("math_research_public");
    private static final LocalDate TODAY = LocalDate.of(2026, 1, 15);
    private static final Clock CLOCK = Clock.fixed(TODAY.atStartOfDay().toInstant(ZoneOffset.UTC), ZoneOffset.UTC);
    private static final Source SOURCE = new Source(URI.create("https://synthetic.invalid/guide"),
            "合成的核查记录", TODAY.minusDays(2), TODAY.plusDays(10));
    private static final Target A = new Target(new Journal("Synthetic Alpha", Set.of("S. A."), Set.of("0000-0000")), "regular");
    private static final Target B = new Target(new Journal("Synthetic Beta", Set.of(), Set.of()), "regular");
    private static final Limits LIMITS = new Limits(5, SOURCE, 14, "上一决定", Applicability.DOES_NOT_APPLY, null, SOURCE);
    private static final Price FREE = new Price(false, BigDecimal.ZERO, "USD", SOURCE);

    @TempDir Path profile;

    private JournalPlanner planner() throws IOException {
        return new JournalPlanner(profile, new RuleLoader(PUBLIC), CLOCK);
    }

    private static Candidate route(Target target, Limits limits, Price price, Forecast forecast) {
        var clauses = new EnumMap<Use, Clause>(Use.class);
        for (Use use : Use.values()) clauses.put(use, new Clause(switch (use) {
            case RESEARCH, WRITING -> Rule.PERMITTED;
            case AUTHORSHIP, AUTOMATIC_SUBMISSION -> Rule.PROHIBITED;
            case DISCLOSURE -> Rule.REQUIRED;
        }, SOURCE));
        return new Candidate(target, Tier.MAIN, new Ranking("体系", "数学", "2026", "三区", SOURCE), SOURCE,
                "有同领域定理", true, clauses, limits, price, forecast);
    }

    private static Candidate normal(Target target) {
        return route(target, LIMITS, FREE, null);
    }

    private static Request request(String id, Candidate... candidates) {
        return new Request(id, "rev1", List.of(candidates), Set.of(Use.RESEARCH, Use.WRITING), Budget.standard());
    }

    private UUID submit(String paper, String journal) throws Exception {
        var id = UUID.randomUUID();
        var registration = new Registration(id, paper, journal, "regular");
        new SubmissionLedger(profile).open(registration, new Event(UUID.randomUUID(), Type.SUBMITTED, null,
                new Delivery(1, "", ""), null, new Evidence("receipt", true), null));
        return id;
    }

    private void event(UUID id, Type type) throws Exception {
        new SubmissionLedger(profile).record(id, Event.decision(UUID.randomUUID(), type, null, new Evidence("entry", true)));
    }

    @Test void aDifferentRouteAtTheSameJournalNeedsFreshReviewAndCannotReplaceTheOldSlot() throws Exception {
        var prior = planner().select(request("paper", normal(B))).registered().orElseThrow();
        var lastDay = new Source(SOURCE.link(), "检查到今天", TODAY, TODAY);
        var expires = new Price(false, BigDecimal.ZERO, "USD", lastDay);
        var alternative = new Target(A.journal(), "second");
        var request = request("paper", route(A, LIMITS, expires, null), normal(alternative));
        var reviewed = planner().compare(request);
        assertEquals(A, reviewed.recommendation().orElseThrow().candidate().target());
        var tomorrow = new JournalPlanner(profile, new RuleLoader(PUBLIC),
                Clock.fixed(CLOCK.instant().plusSeconds(86400), ZoneOffset.UTC));
        var fresh = tomorrow.compare(request);
        assertEquals(alternative, fresh.recommendation().orElseThrow().candidate().target());
        assertThrows(SelectionChanged.class, () -> tomorrow.selectReviewed(request, reviewed));
        assertEquals(prior, planner().compare(request).registered().orElseThrow());
        assertEquals(alternative, tomorrow.selectReviewed(request, fresh).registered().orElseThrow().target());
    }

    @Test void previewConsumesNothingAndSamePaperDoesNotCompeteWithItself() throws Exception {
        var planner = planner();
        var req = request("first", normal(A), normal(B));
        assertTrue(planner.compare(req).registered().isEmpty());
        assertEquals(A, planner.select(req).registered().orElseThrow().target());
        assertTrue(planner.select(req).comparison().getFirst().occupied().isEmpty());
        var other = planner().compare(request("second", normal(A), normal(B)));
        assertEquals(List.of("first"), other.comparison().getFirst().occupied().stream().map(Slot::paperId).toList());
        assertEquals(B, other.recommendation().orElseThrow().candidate().target());
    }

    @Test void laterRejectionAndUndatedTransferCannotReleaseTheOnlySlotEarly() throws Exception {
        var ledger = new SubmissionLedger(profile);
        var first = new Registration(UUID.randomUUID(), "one", A.journal().name(), "regular");
        var now = TODAY.atStartOfDay(ZoneOffset.UTC);
        var checked = new Evidence("local", true);
        ledger.open(first, new Event(UUID.randomUUID(), Type.SUBMITTED, now.minusDays(3),
                new Delivery(1, "", ""), null, checked, null));
        ledger.record(first.id(), Event.decision(UUID.randomUUID(), Type.REJECTED, now.plusDays(1), checked));
        var second = new Registration(UUID.randomUUID(), "one", B.journal().name(), "regular");
        ledger.open(second, new Event(UUID.randomUUID(), Type.SUBMITTED, null,
                new Delivery(2, "", ""), null, checked, null));
        var one = new Limits(1, SOURCE, 1, "投稿日", Applicability.APPLIES, TODAY.minusDays(3), SOURCE);
        var request = request("two", route(A, one, FREE, null));
        var blocked = planner().select(request);
        assertTrue(blocked.registered().isEmpty());
        assertTrue(blocked.recommendation().isEmpty());
        assertEquals(List.of("期刊等待名额已满"), blocked.comparison().getFirst().conflicts());
        assertEquals("one", blocked.comparison().getFirst().occupied().getFirst().paperId());
        var tomorrow = new JournalPlanner(profile, new RuleLoader(PUBLIC),
                Clock.fixed(now.plusDays(1).toInstant(), ZoneOffset.UTC));
        assertTrue(tomorrow.compare(request).recommendation().isPresent());
        assertEquals("2", tomorrow.compare(request("two", normal(B))).comparison().getFirst()
                .occupied().getFirst().revision());
    }

    @Test void aFutureCancellationStillReservesThePlanButAnAcceptedPaperNeedsNoPublicationWait() throws Exception {
        var ledger = new SubmissionLedger(profile);
        var now = TODAY.atStartOfDay(ZoneOffset.UTC);
        var checked = new Evidence("local", true);
        var plan = new Registration(UUID.randomUUID(), "one", A.journal().name(), "regular");
        ledger.open(plan, new Event(UUID.randomUUID(), Type.PLANNED, now.plusDays(1),
                new Delivery(2, "", ""), null, checked, null));
        ledger.record(plan.id(), Event.decision(UUID.randomUUID(), Type.CANCELLED, now.plusDays(3), checked));
        var accepted = new Registration(UUID.randomUUID(), "another", A.journal().name(), "regular");
        ledger.open(accepted, new Event(UUID.randomUUID(), Type.SUBMITTED, now.minusDays(4),
                new Delivery(1, "", ""), null, checked, null));
        ledger.record(accepted.id(), Event.decision(UUID.randomUUID(), Type.ACCEPTED, now, checked));
        ledger.record(accepted.id(), Event.decision(UUID.randomUUID(), Type.PUBLISHED, now.plusDays(5), checked));
        var busy = planner().compare(request("two", normal(A))).comparison().getFirst().occupied();
        assertEquals(1, busy.size());
        assertFalse(busy.getFirst().submitted());
        assertEquals("one", busy.getFirst().paperId());
        assertTrue(planner().compare(request("another", normal(B))).recommendation().isEmpty());
    }

    @Test void aTransferFollowsTheWithdrawalInstantForBothCapacityAndCooldown() throws Exception {
        var ledger = new SubmissionLedger(profile);
        var checked = new Evidence("checked", true);
        var now = TODAY.atStartOfDay(ZoneOffset.UTC);
        var older = new Registration(UUID.randomUUID(), "older", B.journal().name(), "regular");
        ledger.open(older, new Event(UUID.randomUUID(), Type.SUBMITTED, now.minusDays(8),
                new Delivery(1, "", ""), null, checked, null));
        event(older.id(), Type.REJECTED);
        var first = submit("moving", "Ｓｙｎｔｈｅｔｉｃ－Alpha");
        event(first, Type.WITHDRAWAL_REQUESTED);
        var withdrawn = now.plusSeconds(1).withZoneSameInstant(ZoneOffset.ofHours(-10));
        ledger.record(first, Event.decision(UUID.randomUUID(), Type.WITHDRAWN, withdrawn, checked));
        submit("moving", B.journal().name());
        var next = request("next",
                route(A, new Limits(2, SOURCE, 4, "撤稿日", Applicability.APPLIES, null, SOURCE), FREE, null),
                route(B, new Limits(2, SOURCE, 4, "投稿日", Applicability.APPLIES, null, SOURCE), FREE, null));
        var pending = planner().compare(next).comparison();
        assertEquals("moving", pending.getFirst().occupied().getFirst().paperId());
        assertTrue(pending.getFirst().conflicts().stream().anyMatch(reason -> reason.contains("将来")));
        assertTrue(pending.getLast().occupied().isEmpty());
        assertEquals(TODAY.minusDays(4), pending.getLast().eligibleFrom().orElseThrow());
        assertTrue(pending.getLast().feasible());

        var after = new JournalPlanner(profile, new RuleLoader(PUBLIC),
                Clock.fixed(withdrawn.toInstant(), ZoneOffset.UTC)).compare(next).comparison();
        assertTrue(after.getFirst().occupied().isEmpty());
        assertEquals(withdrawn.toLocalDate().plusDays(4), after.getFirst().eligibleFrom().orElseThrow());
        assertFalse(after.getFirst().feasible());
        assertEquals("moving", after.getLast().occupied().getFirst().paperId());
        assertTrue(after.getLast().occupied().getFirst().submitted());
        assertTrue(after.getLast().eligibleFrom().isEmpty());
        assertTrue(after.getLast().conflicts().stream().anyMatch(reason -> reason.contains("缺失")));
    }

    @Test void manualConflictPreservesPriorPlanAndNeverFallsBackSilently() throws Exception {
        var planner = planner();
        var old = planner.select(request("first", normal(B))).registered().orElseThrow();
        UUID second = submit("second", A.journal().name());
        var one = new Limits(1, SOURCE, null, "未查明", Applicability.UNKNOWN, null, SOURCE);
        var req = request("first", normal(B), route(A, one, FREE, null));
        assertTrue(planner.override(req, A).recommendation().isEmpty());
        var reopened = planner().select(req);
        assertEquals(A, reopened.playerChoice().orElseThrow());
        assertEquals(old, reopened.registered().orElseThrow());
        assertTrue(reopened.recommendation().isEmpty());
        event(second, Type.WITHDRAWAL_REQUESTED);
        assertTrue(planner.select(req).recommendation().isEmpty());
        event(second, Type.WITHDRAWN);
        assertEquals(A, planner.select(req).registered().orElseThrow().target());
        assertEquals(B, planner.resumeAutomatic(req).registered().orElseThrow().target());
    }

    @Test void aliasesAndIssnShareSlotsAndInReviewCannotBeRerouted() throws Exception {
        var planner = planner();
        planner.select(request("one", normal(A)));
        UUID attempt = submit("one", A.journal().name());
        event(attempt, Type.MAJOR_REVISION);
        var alias = new Target(new Journal("ＳＡ", Set.of(), Set.of()), "regular");
        var issn = new Target(new Journal("Other title", Set.of(), Set.of("00000000")), "regular");
        var req = request("two", normal(alias), normal(issn));
        assertEquals(1, planner.compare(req).comparison().getFirst().occupied().size());
        assertEquals(1, planner.compare(req).comparison().getLast().occupied().size());
        assertTrue(planner.override(request("one", normal(B)), B).recommendation().isEmpty());
        event(attempt, Type.ACCEPTED);
        assertTrue(planner().compare(req).comparison().getFirst().occupied().isEmpty());
        assertTrue(planner().select(request("one", normal(B))).recommendation().isEmpty());
    }

    @Test void registrationAndRejectionBetweenTwoReadsDoesNotResurrectOldPlan() throws Exception {
        var planner = planner();
        Slot old = planner.select(request("one", normal(A))).registered().orElseThrow();
        UUID id = submit("one", A.journal().name());
        event(id, Type.REJECTED);
        assertTrue(planner.compare(request("two", normal(A))).comparison().getFirst().occupied().isEmpty());
        assertThrows(IllegalStateException.class, () -> planner.release(old));
        Slot updated = planner.select(request("one", normal(B))).registered().orElseThrow();
        assertEquals(B, planner().compare(request("one", normal(A))).registered().orElseThrow().target());
        planner.release(updated);
        assertTrue(planner().compare(request("one", normal(A))).registered().isEmpty());
    }

    @Test void concurrentReservationsDoNotRedirectTheLosingPaperToAnUnreviewedFallback() throws Exception {
        var single = new Limits(1, SOURCE, 0, "投稿日", Applicability.DOES_NOT_APPLY, null, SOURCE);
        var first = route(A, single, FREE, null);
        var left = request("one", first, normal(B));
        var right = request("two", first, normal(B));
        var one = planner();
        var two = planner();
        var reviewedLeft = one.compare(left);
        var reviewedRight = two.compare(right);
        var start = new CountDownLatch(1);
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var a = workers.submit(() -> { start.await(); return one.selectReviewed(left, reviewedLeft); });
            var b = workers.submit(() -> { start.await(); return two.selectReviewed(right, reviewedRight); });
            start.countDown();
            int changed = 0;
            for (var future : List.of(a, b)) {
                try {
                    assertEquals(A, future.get().registered().orElseThrow().target());
                } catch (java.util.concurrent.ExecutionException failed) {
                    assertInstanceOf(SelectionChanged.class, failed.getCause());
                    changed++;
                }
            }
            assertEquals(1, changed);
        }
        var occupancy = planner().compare(request("third", normal(A), normal(B))).comparison();
        assertEquals(1, occupancy.getFirst().occupied().size());
        assertTrue(occupancy.getLast().occupied().isEmpty());
    }

    @Test void concurrentLastSlotHasOnlyOneWinner() throws Exception {
        var one = planner();
        var two = planner();
        one.select(request("already", normal(A)));
        var start = new CountDownLatch(1);
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var a = workers.submit(() -> { start.await(); return one.select(request("one", normal(A))); });
            var b = workers.submit(() -> { start.await(); return two.select(request("two", normal(A))); });
            start.countDown();
            assertNotEquals(a.get().registered().isPresent(), b.get().registered().isPresent());
            var assessment = planner().compare(request("third", normal(A))).comparison().getFirst();
            assertEquals(2, assessment.occupied().size());
            assertFalse(assessment.feasible());
        }
    }

    @Test void checkedUnknownsStayUnknownAndUnexaminedUsesBlock() throws Exception {
        var unknown = new Limits(null, SOURCE, null, "起算点未查明", Applicability.UNKNOWN, null, SOURCE);
        var result = planner().compare(request("one", route(A, unknown, FREE, null))).comparison().getFirst();
        assertTrue(result.estimate().isEmpty());
        assertTrue(result.eligibleFrom().isEmpty());
        assertTrue(result.risks().stream().anyMatch(r -> r.contains("冷却")));
        assertTrue(result.risks().stream().anyMatch(r -> r.contains("上限")));
        assertTrue(result.risks().stream().anyMatch(r -> r.contains("无法估计")));
        assertTrue(result.feasible());
        var normal = normal(A);
        var policies = new EnumMap<>(normal.policies());
        policies.remove(Use.DISCLOSURE);
        policies.put(Use.WRITING, new Clause(Rule.PROHIBITED, SOURCE));
        var restricted = new Candidate(A, Tier.STRETCH, normal.ranking(), SOURCE, "需审查", true,
                policies, LIMITS, FREE, null);
        var blocked = planner().compare(request("one", restricted)).comparison().getFirst();
        assertEquals(2, blocked.conflicts().size());
        assertFalse(blocked.feasible());
    }

    @Test void repeatedAliasOfSameRouteIsNotAnotherCandidate() {
        var alias = new Target(new Journal("sA", Set.of(), Set.of()), A.routeId());
        assertThrows(IllegalArgumentException.class, () -> request("one", normal(A), normal(alias)));
    }

    @Test void cooldownChecksEventAndExactBoundary() throws Exception {
        for (int elapsed : List.of(13, 14)) {
            var policy = new Limits(1, SOURCE, 14, "拒稿日", Applicability.APPLIES, TODAY.minusDays(elapsed), SOURCE);
            var option = route(A, policy, FREE, null);
            var result = planner().compare(request("one", option)).comparison().getFirst();
            assertEquals(elapsed == 14, result.feasible());
            assertEquals(TODAY.plusDays(14 - elapsed), result.eligibleFrom().orElseThrow());
        }
        var missing = new Limits(1, SOURCE, 14, "拒稿日", Applicability.APPLIES, null, SOURCE);
        assertTrue(planner().select(request("one", route(A, missing, FREE, null))).recommendation().isEmpty());
    }

    @Test void estimateAppliesOnlyToTheAssessedPaperVersionAndTarget() throws Exception {
        var forecast = new Forecast("one", "rev1", A, 60, 80, SOURCE, "样本小");
        var first = route(A, LIMITS, FREE, forecast);
        var second = route(B, LIMITS, FREE, forecast);
        var planner = planner();
        var assessments = planner.compare(request("one", first, second)).comparison();
        assertEquals(forecast, assessments.getFirst().estimate().orElseThrow());
        assertTrue(assessments.getLast().estimate().isEmpty());
        var changed = new Request("one", "rev2", List.of(first), Set.of(), Budget.standard());
        assertTrue(planner.compare(changed).comparison().getFirst().estimate().isEmpty());
        assertTrue(planner.compare(request("two", first)).comparison().getFirst().estimate().isEmpty());
        var lateClock = Clock.offset(CLOCK, java.time.Duration.ofDays(11));
        var stale = new JournalPlanner(profile, new RuleLoader(PUBLIC), lateClock).compare(request("one", first));
        assertTrue(stale.recommendation().isEmpty());
        assertTrue(stale.comparison().getFirst().estimate().isEmpty());
    }

    @Test void routePreferencesCheckOpenAccessPriorExpensesAndCurrency() throws Exception {
        var open = new Target(A.journal(), "open");
        var paid = route(open, LIMITS, new Price(true, BigDecimal.valueOf(980), "CNY", SOURCE), null);
        var traditional = normal(A);
        var planner = planner();
        var standard = request("one", paid, traditional);
        assertEquals(A, planner.compare(standard).recommendation().orElseThrow().candidate().target());
        var caps = new Budget(Preference.CAP, true, BigDecimal.valueOf(50), BigDecimal.valueOf(1000), "CNY");
        var over = new Request("one", "rev1", standard.options(), Set.of(), caps);
        assertTrue(planner.select(over).registered().isEmpty());
        var foreign = new Budget(Preference.CAP, true, BigDecimal.ZERO, BigDecimal.valueOf(1000), "USD");
        var mismatch = new Request("one", "rev1", standard.options(), Set.of(), foreign);
        assertTrue(planner.compare(mismatch).recommendation().isEmpty());
        var unknown = route(B, LIMITS, new Price(false, null, null, SOURCE), null);
        assertTrue(planner.compare(request("one", unknown)).recommendation().isEmpty());
    }

    @Test void projectLimitIsReloadedAndUnsupportedRewordingStopsPlanning() throws Exception {
        var rules = profile.resolve("public");
        var original = new RuleLoader(PUBLIC).snapshot(2, RuleLoader.Role.COORDINATOR);
        for (String path : original.paths()) {
            Files.createDirectories(rules.resolve(path).getParent());
            Files.copy(PUBLIC.resolve(path), rules.resolve(path));
        }
        var planner = new JournalPlanner(profile, new RuleLoader(rules), CLOCK);
        var path = rules.resolve("docs/research/TOPIC_SELECTION.md");
        var initial = Files.readString(path);
        var plan = planner.select(request("one", normal(A)));
        assertEquals(2, plan.projectLimit());
        Files.writeString(path, initial.replace("最多两篇", "最多1篇"));
        var next = planner.select(request("two", normal(A)));
        assertEquals(1, next.projectLimit());
        assertNotEquals(plan.rulesDigest(), next.rulesDigest());
        assertTrue(next.recommendation().isEmpty());
        Files.writeString(path, initial.replace("最多两篇", "等待判断"));
        assertThrows(IOException.class, () -> planner.select(request("two", normal(A))));
    }

    @Test void corruptLedgerDoesNotCreateAnEmptyShelfOrOverwriteHistory() throws Exception {
        var planner = planner();
        planner.select(request("one", normal(A)));
        var path = profile.resolve("journal/plans.json");
        Files.writeString(path, "{}");
        assertThrows(IOException.class, () -> planner.select(request("two", normal(B))));
        assertEquals("{}", Files.readString(path));
    }

    @Test void privateOrInconsistentRecoveryInputDoesNotLeakOrReplaceAnyPlan() throws Exception {
        var req = request("one", normal(A));
        var enrolled = planner().select(req).registered().orElseThrow();
        Path file = profile.resolve("journal/plans.json");
        String saved = Files.readString(file);
        for (String broken : List.of(saved.replace("\"submitted\":false", "\"submitted\":true"),
                saved.replace("\"paperId\":\"one\"", "\"paperId\":\"private-paper\""),
                saved.replace("\"choices\":{}", "\"choices\":{\"private-paper\":null}"),
                saved.substring(0, saved.length() - 1) + ",\"private-editor-field\":true}")) {
            assertNotEquals(saved, broken);
            Files.writeString(file, broken);
            var error = assertThrows(IOException.class, () -> planner().select(request("two", normal(B))));
            assertFalse(error.getMessage().contains("private"));
            assertNull(error.getCause());
            assertEquals(broken, Files.readString(file));
        }
        Files.writeString(file, saved);
        assertEquals(enrolled, planner().compare(req).registered().orElseThrow());
    }

    @Test void restoringASecondLinkToAnotherPlayersPlansCannotImportOrEditThem() throws Exception {
        var req = request("one", normal(A));
        var enrolled = planner().select(req).registered().orElseThrow();
        var other = profile.resolve("another-profile");
        var second = new JournalPlanner(other, new RuleLoader(PUBLIC), CLOCK);
        Path original = profile.resolve("journal/plans.json");
        var linked = Files.createDirectories(other.resolve("journal")).resolve("plans.json");
        Files.createLink(linked, original);
        assertThrows(IOException.class, () -> second.compare(req));
        assertThrows(IOException.class, () -> second.release(enrolled));
        assertTrue(Files.isSameFile(linked, original));
        Files.delete(linked);
        assertEquals(enrolled, planner().compare(req).registered().orElseThrow());
    }
}
