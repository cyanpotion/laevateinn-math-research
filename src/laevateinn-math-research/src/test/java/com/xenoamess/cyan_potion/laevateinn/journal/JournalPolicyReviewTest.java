package com.xenoamess.cyan_potion.laevateinn.journal;

import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Delivery;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Event;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Evidence;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Registration;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Type;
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
import java.util.UUID;

import static com.xenoamess.cyan_potion.laevateinn.journal.JournalPlanner.*;
import static org.junit.jupiter.api.Assertions.*;

class JournalPolicyReviewTest {
    private static final LocalDate TODAY = LocalDate.of(2026, 4, 20);
    private static final Source CHECKED = new Source(URI.create("https://example.invalid/policy"),
            "合成政策", TODAY, TODAY);
    private static final Target TARGET = new Target(new Journal("Test Journal", Set.of(), Set.of()), "regular");
    private static final Evidence RECEIPT = new Evidence("private-receipt", true);
    @TempDir Path profile;

    private JournalPlanner planner() throws IOException {
        return new JournalPlanner(profile, new RuleLoader(Path.of("math_research_public")),
                Clock.fixed(TODAY.atStartOfDay(ZoneOffset.UTC).toInstant(), ZoneOffset.UTC));
    }

    private static Request request(String id, int capacity, Integer days, LocalDate start) {
        var clauses = new EnumMap<Use, Clause>(Use.class);
        for (Use use : Use.values()) clauses.put(use, new Clause(Rule.PERMITTED, CHECKED));
        var limits = new Limits(capacity, CHECKED, days, "拒稿日", Applicability.APPLIES, start, CHECKED);
        return request(id, clauses, limits);
    }

    private static Request request(String id, EnumMap<Use, Clause> clauses, Limits limits) {
        var route = new Candidate(TARGET, Tier.MAIN, new Ranking("体系", "数学", "版本", "三区", CHECKED),
                CHECKED, "合成路线", true, clauses, limits, new Price(false, BigDecimal.ZERO, "USD", CHECKED), null);
        return new Request(id, "draft", List.of(route), Set.of(Use.WRITING), Budget.standard());
    }

    @Test void requiredResearchNotDeclaredInThisDraftIsFlaggedSeparatelyFromDisclosure() throws Exception {
        var request = request("paper", 1, 0, null);
        var example = request.options().getFirst();
        var clauses = new EnumMap<>(example.policies());
        for (Use use : List.of(Use.RESEARCH, Use.WRITING, Use.DISCLOSURE)) {
            clauses.put(use, new Clause(Rule.REQUIRED, CHECKED));
        }
        var policy = request("paper", clauses, example.limits());
        var review = planner().compare(policy).comparison().getFirst();
        assertTrue(review.feasible());
        assertTrue(review.risks().contains("期刊要求但本稿未登记使用 · AI 辅助研究"));
        assertTrue(review.risks().contains("需满足期刊要求 · AI 辅助写作"));
        assertTrue(review.risks().contains("需满足期刊要求 · AI 披露"));
        assertEquals(Set.of(Use.WRITING), policy.actualAssistance());

        var expired = new Source(CHECKED.link(), "过期条款", TODAY.minusDays(2), TODAY.minusDays(1));
        clauses.put(Use.RESEARCH, new Clause(Rule.REQUIRED, expired));
        clauses.put(Use.WRITING, new Clause(Rule.PROHIBITED, CHECKED));
        var stale = planner().compare(request("paper", clauses, example.limits())).comparison().getFirst();
        assertFalse(stale.feasible());
        assertTrue(stale.conflicts().contains("政策缺失或需复核 · AI 辅助研究"));
        assertTrue(stale.conflicts().contains("实际 AI 辅助方式受限 · AI 辅助写作"));
        assertFalse(stale.risks().stream().anyMatch(risk -> risk.contains("未登记使用")));
    }

    private UUID legacyAttempt(Type status) throws IOException {
        var registration = new Registration(UUID.randomUUID(), "prior", "LegacyJournal", "regular");
        new SubmissionLedger(profile).open(registration, new Event(UUID.randomUUID(), status,
                TODAY.minusDays(10).atStartOfDay(ZoneOffset.UTC), new Delivery(1, "", ""), null, RECEIPT, null));
        // This registration predates the check for an empty normalized name.
        Path path = profile.resolve("submissions/ledger.json");
        Files.writeString(path, Files.readString(path).replace("LegacyJournal", "—"));
        return registration.id();
    }

    @Test void unidentifiedPlanCannotSilentlyFreeTheLastPlaceAndCancellationRestoresIt() throws Exception {
        var planner = planner();
        var request = request("new", 1, 7, TODAY.minusDays(8));
        var id = legacyAttempt(Type.PLANNED);
        var blocked = planner.select(request);
        assertTrue(blocked.registered().isEmpty());
        var assessment = blocked.comparison().getFirst();
        assertFalse(assessment.feasible());
        assertTrue(assessment.occupied().isEmpty());
        assertTrue(assessment.conflicts().stream().anyMatch(gap -> gap.contains("刊名")));
        assertFalse(assessment.conflicts().toString().contains("prior"));

        var two = planner.compare(request("other", 2, 0, null)).comparison().getFirst();
        assertTrue(two.feasible());
        assertTrue(two.risks().stream().anyMatch(risk -> risk.contains("刊名")));
        new SubmissionLedger(profile).record(id, Event.decision(UUID.randomUUID(), Type.CANCELLED, null, null));
        var restored = planner().select(request);
        assertEquals(TARGET, restored.registered().orElseThrow().target());
        assertTrue(restored.comparison().getFirst().risks().stream().noneMatch(risk -> risk.contains("刊名")));
    }

    @Test void unidentifiedRejectionIsFlaggedWithoutAttachingItToAnUnrelatedJournal() throws Exception {
        var prior = request("prior", 2, 0, null);
        var slot = planner().select(prior).registered().orElseThrow();
        var id = legacyAttempt(Type.SUBMITTED);
        assertThrows(IllegalStateException.class, () -> planner().release(slot));
        var error = assertThrows(IOException.class, () -> planner().select(prior));
        assertTrue(error.getMessage().contains("刊名"));
        assertFalse(error.getMessage().contains("prior"));
        assertEquals(1, new SubmissionLedger(profile).statistics().pending());
        var record = Event.decision(UUID.randomUUID(), Type.REJECTED,
                TODAY.minusDays(1).atStartOfDay(ZoneOffset.UTC), RECEIPT);
        new SubmissionLedger(profile).record(id, record);
        assertTrue(planner().compare(prior).registered().isEmpty());
        var missing = planner().compare(request("new", 1, 7, null)).comparison().getFirst();
        assertFalse(missing.feasible());
        assertTrue(missing.eligibleFrom().isEmpty());
        var manual = planner().compare(request("new", 1, 7, TODAY.minusDays(10))).comparison().getFirst();
        assertTrue(manual.feasible());
        assertEquals(TODAY.minusDays(3), manual.eligibleFrom().orElseThrow());
        assertTrue(manual.risks().stream().anyMatch(risk -> risk.contains("刊名")));
        assertFalse(manual.risks().toString().contains("private-receipt"));
    }

    @Test void futureTriggerCannotBeHiddenByAnUnknownOrZeroDuration() throws Exception {
        for (Integer days : new Integer[]{null, 0, 7}) {
            var review = planner().compare(request("new", 1, days, TODAY.plusDays(1))).comparison().getFirst();
            assertFalse(review.feasible());
            assertTrue(review.conflicts().stream().anyMatch(gap -> gap.contains("将来")));
            assertTrue(review.eligibleFrom().isEmpty());
        }
        var zero = planner().compare(request("new", 1, 0, null)).comparison().getFirst();
        var unknown = planner().compare(request("new", 1, null, null)).comparison().getFirst();
        assertTrue(zero.feasible() && unknown.feasible());
        assertFalse(zero.risks().stream().anyMatch(risk -> risk.contains("冷却期")));
        assertTrue(unknown.risks().stream().anyMatch(risk -> risk.contains("冷却期")));
    }

    @Test void sourceZoneCanAlreadyBeTomorrowForAnActualDecision() throws Exception {
        var prior = new Registration(UUID.randomUUID(), "prior", TARGET.journal().name(), "regular");
        var ledger = new SubmissionLedger(profile);
        var decision = TODAY.plusDays(1).atStartOfDay(ZoneOffset.ofHours(14));
        ledger.open(prior, new Event(UUID.randomUUID(), Type.SUBMITTED, decision.minusDays(2),
                new Delivery(1, "", ""), null, RECEIPT, null));
        ledger.record(prior.id(), Event.decision(UUID.randomUUID(), Type.REJECTED, decision, RECEIPT));
        var planner = new JournalPlanner(profile, new RuleLoader(Path.of("math_research_public")),
                Clock.fixed(decision.toInstant(), ZoneOffset.UTC));
        for (Integer days : new Integer[]{null, 0}) {
            var review = planner.compare(request("new", 1, days, decision.toLocalDate())).comparison().getFirst();
            assertTrue(review.feasible());
            assertTrue(review.eligibleFrom().isEmpty());
        }
    }
}
