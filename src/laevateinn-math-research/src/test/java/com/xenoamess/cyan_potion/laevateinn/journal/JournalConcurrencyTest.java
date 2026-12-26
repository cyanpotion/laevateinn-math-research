package com.xenoamess.cyan_potion.laevateinn.journal;

import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Delivery;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Event;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Evidence;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Registration;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Type;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.nio.file.Path;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.IntFunction;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static com.xenoamess.cyan_potion.laevateinn.journal.JournalPlanner.*;
import static org.junit.jupiter.api.Assertions.*;

/** Independent workspaces opened on one profile, with real local submission and plan files. */
class JournalConcurrencyTest {
    private static final LocalDate TODAY = LocalDate.of(2026, 5, 1);
    private static final Clock CLOCK = Clock.fixed(TODAY.atStartOfDay().toInstant(ZoneOffset.UTC), ZoneOffset.UTC);
    private static final Source SOURCE = new Source(URI.create("https://example.invalid/synthetic"), "模拟核对",
            TODAY.minusDays(30), TODAY.plusDays(30));
    private static final Target FULL = new Target(
            new Journal("Synthetic Journal", Set.of("S. J."), Set.of("0000-0000")), "main");
    private static final Target ISSN = new Target(new Journal("Translated", Set.of(), Set.of("00000000")), "open");
    private static final Target ABBREVIATED = new Target(new Journal("SJ", Set.of(), Set.of()), "regular");
    private static final Limits TWO = new Limits(2, SOURCE, 0, "拒稿日", Applicability.DOES_NOT_APPLY, null, SOURCE);
    @TempDir Path profile;

    private JournalPlanner planner() throws IOException {
        return new JournalPlanner(profile, new RuleLoader(Path.of("math_research_public")), CLOCK);
    }

    private static Request request(String id, Target target, Limits limits) {
        var policies = new EnumMap<Use, Clause>(Use.class);
        for (Use use : Use.values()) policies.put(use, new Clause(Rule.PERMITTED, SOURCE));
        var route = new Candidate(target, Tier.MAIN, new Ranking("系统", "数学", "2026", "三区", SOURCE),
                SOURCE, "同类工作", true, policies, limits, new Price(false, BigDecimal.ZERO, "USD", SOURCE), null);
        return new Request(id, "r1", List.of(route), Set.of(Use.WRITING), Budget.standard());
    }

    private UUID manual(String id, Type type, LocalDate day) throws IOException {
        var registration = new Registration(UUID.randomUUID(), id, FULL.journal().name(), "article");
        new SubmissionLedger(profile).open(registration, new Event(UUID.randomUUID(), type,
                day.atStartOfDay(ZoneOffset.UTC), new Delivery(1, "", ""), null, new Evidence("synthetic", true), null));
        return registration.id();
    }

    // All read the old state first, then attempt to claim the last place at the same instant.
    private List<Decision> race(int count, IntFunction<Request> requests) throws Exception {
        var barrier = new CyclicBarrier(count);
        var results = new ArrayList<Decision>();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var attempts = new ArrayList<Future<Decision>>();
            for (int i = 0; i < count; i++) {
                var req = requests.apply(i);
                var ledger = planner();
                boolean manual = i % 2 == 0;
                attempts.add(pool.submit(() -> {
                    var preview = ledger.compare(req);
                    assertTrue(preview.registered().isEmpty());
                    barrier.await(20, TimeUnit.SECONDS);
                    return manual ? ledger.override(req, req.options().getFirst().target()) : ledger.select(req);
                }));
            }
            for (var result : attempts) results.add(result.get(30, TimeUnit.SECONDS));
        }
        return results;
    }

    @Test void realSubmissionAndPlanForOnePaperConsumeOneSlotAcrossContenders() throws Exception {
        planner().select(request("existing", FULL, TWO));
        manual("existing", Type.SUBMITTED, TODAY);
        var contenders = race(16, i -> request("candidate-" + i, i % 2 == 0 ? ISSN : ABBREVIATED, TWO));
        assertEquals(1, contenders.stream().filter(d -> d.registered().isPresent()).count());
        for (Target route : List.of(ISSN, ABBREVIATED, FULL)) {
            var review = planner().compare(request("next", route, TWO)).comparison().getFirst();
            assertEquals(2, review.occupied().size());
            assertEquals(1, review.occupied().stream().filter(Slot::submitted).count());
            assertFalse(review.feasible());
        }
    }

    @Test void stricterJournalCapProtectsEmptyJournalAcrossCompetingOverrides() throws Exception {
        var one = new Limits(1, SOURCE, 0, "投稿日", Applicability.DOES_NOT_APPLY, null, SOURCE);
        var results = race(8, i -> request("paper-" + i, FULL, one));
        assertEquals(1, results.stream().filter(d -> d.registered().isPresent()).count());
        assertEquals(1, planner().compare(request("other", FULL, one)).comparison().getFirst().occupied().size());
    }

    @Test void pendingWithdrawalHoldsCapacityAndUndatedConfirmationCannotReuseAnOlderExpiry() throws Exception {
        var ledger = new SubmissionLedger(profile);
        var evidence = new Evidence("receipt", true);
        var prior = manual("older", Type.SUBMITTED, TODAY.minusDays(25));
        ledger.record(prior, Event.decision(UUID.randomUUID(), Type.WITHDRAWN,
                TODAY.minusDays(20).atStartOfDay(ZoneOffset.UTC), evidence));
        var active = manual("current", Type.SUBMITTED, TODAY.minusDays(5));
        ledger.record(active, Event.decision(UUID.randomUUID(), Type.WITHDRAWAL_REQUESTED,
                TODAY.minusDays(2).atStartOfDay(ZoneOffset.UTC), evidence));
        var limits = new Limits(1, SOURCE, 14, "撤回日", Applicability.APPLIES, null, SOURCE);
        var alternative = new Target(new Journal("Alternative", Set.of(), Set.of()), "regular");
        var next = new Request("next", "r1", List.of(request("next", FULL, limits).options().getFirst(),
                request("next", alternative, TWO).options().getFirst()), Set.of(Use.WRITING), Budget.standard());
        var pending = planner().compare(next).comparison().getFirst();
        assertEquals(1, pending.occupied().size());
        assertFalse(pending.feasible());
        var withdrawn = Event.decision(UUID.randomUUID(), Type.WITHDRAWN, null, evidence);
        ledger.record(active, withdrawn);
        var result = planner().compare(next);
        var unknown = result.comparison().getFirst();
        assertTrue(unknown.occupied().isEmpty());
        assertTrue(unknown.eligibleFrom().isEmpty());
        assertFalse(unknown.feasible());
        assertEquals(alternative, result.recommendation().orElseThrow().candidate().target());
        ledger.correct(active, withdrawn.id(), Event.decision(UUID.randomUUID(), Type.WITHDRAWN,
                TODAY.minusDays(1).atStartOfDay(ZoneOffset.UTC), evidence), "补录确认日期");
        var corrected = planner().compare(next).comparison().getFirst();
        assertEquals(TODAY.plusDays(13), corrected.eligibleFrom().orElseThrow());
        assertFalse(corrected.feasible());
    }

    @Test void lateRecordedRejectionInvalidatesEarlierCooldownForEveryCompetingPaper() throws Exception {
        var previous = manual("rejected", Type.SUBMITTED, TODAY.minusDays(20));
        var ledger = new SubmissionLedger(profile);
        var limits = new Limits(2, SOURCE, 14, "拒稿日", Applicability.APPLIES, TODAY.minusDays(16), SOURCE);
        assertTrue(planner().compare(request("next", FULL, limits)).recommendation().isPresent());
        ledger.record(previous, Event.decision(UUID.randomUUID(), Type.REJECTED,
                TODAY.minusDays(4).atStartOfDay(ZoneOffset.UTC), new Evidence("decision", true)));
        for (var result : race(8, i -> request("candidate-" + i, FULL, limits))) {
            assertTrue(result.registered().isEmpty());
            assertTrue(result.recommendation().isEmpty());
            var review = result.comparison().getFirst();
            assertEquals(TODAY.plusDays(10), review.eligibleFrom().orElseThrow());
            assertTrue(review.occupied().isEmpty());
        }
        assertTrue(planner().compare(request("unaffected", FULL, TWO)).recommendation().isPresent());
    }

    @Test void cooldownFollowsEffectiveConfirmedEventOnlyForMatchingJournalAndTrigger() throws Exception {
        var previous = manual("previous", Type.SUBMITTED, TODAY.minusDays(20));
        var ledger = new SubmissionLedger(profile);
        var event = Event.decision(UUID.randomUUID(), Type.REJECTED,
                TODAY.minusDays(1).atStartOfDay(ZoneOffset.ofHours(8)), new Evidence("decision", true));
        ledger.record(previous, event);
        var limits = new Limits(2, SOURCE, 14, "拒稿日", Applicability.APPLIES, TODAY.minusDays(18), SOURCE);
        var next = request("next", FULL, limits);
        var result = planner().compare(next).comparison().getFirst();
        assertFalse(result.feasible());
        assertEquals(TODAY.plusDays(13), result.eligibleFrom().orElseThrow());

        var unrelated = new Target(new Journal("Unrelated", Set.of(), Set.of()), "main");
        assertTrue(planner().compare(request("other", unrelated, limits)).recommendation().isPresent());
        var different = new Limits(2, SOURCE, 14, "撤回日", Applicability.APPLIES, TODAY.minusDays(16), SOURCE);
        assertTrue(planner().compare(request("other", FULL, different)).recommendation().isPresent());

        ledger.correct(previous, event.id(), Event.decision(UUID.randomUUID(), Type.REJECTED,
                TODAY.minusDays(14).atStartOfDay(ZoneOffset.UTC), new Evidence("corrected", true)), "核对日期");
        var corrected = planner().compare(next).comparison().getFirst();
        assertEquals(TODAY, corrected.eligibleFrom().orElseThrow());
        assertTrue(corrected.feasible());

        var unconfirmed = manual("pending", Type.SUBMITTED, TODAY.minusDays(5));
        ledger.record(unconfirmed, Event.decision(UUID.randomUUID(), Type.REJECTED,
                TODAY.atStartOfDay(ZoneOffset.UTC), new Evidence("unconfirmed", false)));
        assertEquals(TODAY, planner().compare(next).comparison().getFirst().eligibleFrom().orElseThrow());
    }

    @Test void cancelledAndRecreatedReservationCannotBeReleasedByAnOldRequest() throws Exception {
        var req = request("a", FULL, TWO);
        var old = planner().select(req).registered().orElseThrow();
        planner().release(old);
        var active = planner().select(req).registered().orElseThrow();
        assertThrows(IllegalStateException.class, () -> planner().release(old));
        assertEquals(active, planner().select(req).registered().orElseThrow());
    }

    @Test void manualPlanCanOnlyBeCancelledInSubmissionHistory() throws Exception {
        var req = request("a", FULL, TWO);
        var old = planner().select(req).registered().orElseThrow();
        manual("a", Type.PLANNED, TODAY);
        var active = planner().compare(req).registered().orElseThrow();
        assertFalse(active.submitted());
        assertThrows(IllegalStateException.class, () -> planner().release(old));
        assertThrows(IllegalStateException.class, () -> planner().release(active));
        assertEquals(1, new SubmissionLedger(profile).slots(FULL.journal().name()));
    }

    @Test void sourceUrlMustBeAbsolute() {
        assertThrows(IllegalArgumentException.class,
                () -> new Source(URI.create("//example.invalid"), "模拟", TODAY, TODAY));
    }
}
