package com.xenoamess.cyan_potion.laevateinn.references;

import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Check;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Receipt;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.xenoamess.cyan_potion.laevateinn.references.ReferenceAudit.*;
import static org.junit.jupiter.api.Assertions.*;

class ReferenceAuditTest {
    private static final Freeze CURRENT = new Freeze("paper", "commit", "round-2", "a".repeat(64));
    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");
    private static final Finding GOOD = new Finding(Verdict.PASS, "b".repeat(64), "publisher: p. 8, lemma 2");
    private static final Finding BAD = new Finding(Verdict.FAIL, "c".repeat(64), "publisher: p. 12, erratum");
    private static final List<Receipt> LOCAL = List.of(Check.FINAL_FILES, Check.COMMIT, Check.RECHECKED).stream()
            .map(check -> new Receipt(check, CURRENT.revision(), "local", check.name())).toList();
    private static final Map<Fault, Set<String>> ZERO = Map.of(Fault.UNDISCLOSED_SECONDARY, Set.of(),
            Fault.FABRICATION_OR_ATTRIBUTION, Set.of(), Fault.SUBSTANTIVE_ERROR, Set.of());
    private static final Cell MATH = new Cell(Metric.MATHEMATICS, "C003");

    // The prompt's two R and three C example, with an additional DOI on R002.
    private final Inventory inventory = new Inventory(CURRENT, true,
            List.of(new Reference("R001", true, List.of("a"), ""),
                    new Reference("R002", true, List.of("b", "c"), "")),
            List.of(new Citation("C001", "p.1", "construction", "R001", Use.SUBSTANTIVE),
                    new Citation("C002", "p.1", "optimality", "R002", Use.MATHEMATICAL),
                    new Citation("C003", "p.2", "optimality", "R002", Use.MATHEMATICAL)),
            Map.of(), Set.of());

    private static Map<Cell, Finding> findings() {
        var result = new HashMap<Cell, Finding>();
        for (String id : List.of("R001", "R002")) {
            for (Metric metric : List.of(Metric.AUTHENTICITY, Metric.METADATA, Metric.CORRESPONDENCE,
                    Metric.CORRECTIONS)) result.put(new Cell(metric, id), GOOD);
        }
        for (String id : List.of("R001#1", "R002#1", "R002#2")) result.put(new Cell(Metric.DOI, id), GOOD);
        for (String id : List.of("C001", "C002", "C003")) {
            result.put(new Cell(Metric.CORRESPONDENCE, id), GOOD);
            result.put(new Cell(Metric.ORIGINAL_TEXT, id), GOOD);
        }
        result.put(new Cell(Metric.MATHEMATICS, "C002"), GOOD);
        result.put(MATH, GOOD);
        return result;
    }

    private static Table sheet(boolean blind, Map<Cell, Finding> findings) {
        Instant start = NOW.plusSeconds(blind ? 30 : 0);
        return new Table(CURRENT, blind ? "independent" : "coordinator", (blind ? "2" : "1").repeat(64),
                start, start.plusSeconds(15), blind, findings, ZERO, List.of());
    }

    private static Comparison compare(Map<Cell, Finding> rulings, Map<String, Finding> rechecks) {
        return new Comparison(CURRENT, "checker", "3".repeat(64), NOW.plusSeconds(60),
                "1".repeat(64), "2".repeat(64), rulings, rechecks, List.of());
    }

    private final Table initial = sheet(false, findings());
    private final Table blind = sheet(true, findings());
    private final Comparison comparison = compare(Map.of(), Map.of());

    @Test void aSplitRecheckNeedsEvidenceAndAPassAtEveryNewPosition() {
        String issue = "I1-C1-EDIT";
        var revised = new Inventory(CURRENT, true, inventory.references(), inventory.citations(), Map.of(), Set.of(issue));
        var second = new Recheck(issue, "C003");
        var pending = new Finding(Verdict.PENDING, GOOD.evidenceSha256(), GOOD.locator());
        var recycled = new Finding(Verdict.PASS, initial.tableSha256(), GOOD.locator());
        var cases = Map.of(GOOD, Verdict.PASS, BAD, Verdict.FAIL, pending, Verdict.PENDING, recycled, Verdict.PENDING);
        for (var entry : cases.entrySet()) {
            var split = new Comparison(CURRENT, "checker", comparison.recordSha256(), comparison.completed(),
                    initial.tableSha256(), blind.tableSha256(), Map.of(), Map.of(issue, GOOD), List.of(),
                    Map.of(second, entry.getKey()));
            var result = verify(revised, initial, blind, split, LOCAL);
            assertEquals(entry.getValue(), result.verdict());
            if (!result.passed()) assertTrue(result.gaps().stream().anyMatch(g -> g.contains(issue) && g.contains("C003")));
        }
        for (var wrong : List.of(new Recheck(issue, "C099"), new Recheck("I1-C1-PENDING", "C003"))) {
            var split = new Comparison(CURRENT, "checker", comparison.recordSha256(), comparison.completed(),
                    initial.tableSha256(), blind.tableSha256(), Map.of(), Map.of(issue, GOOD), List.of(), Map.of(wrong, GOOD));
            assertFalse(verify(revised, initial, blind, split, LOCAL).passed());
        }
    }

    @Test void exactSevenDenominatorsAndStepSixReceipts() {
        var result = verify(inventory, initial, blind, comparison, LOCAL);
        assertTrue(result.passed(), result.gaps().toString());
        assertEquals(List.of(2, 2, 3, 5, 3, 2, 2), java.util.Arrays.stream(Metric.values())
                .map(m -> result.rates().get(m).counted()).toList());
        assertEquals(ZERO, result.openFaults());
        String conclusion = "本版全篇参考文献及引用均已核验完成，无遗留问题。";
        var report = new StepReport("commit", conclusion, StepReport.Meaning.COMPLETE,
                conclusion, result.gaps(), result.receipts());
        assertTrue(report.gaps(6).isEmpty());
    }

    @Test void noBlindReviewOrNoAlignmentCannotConclude() {
        assertFalse(verify(null, null, null, null, List.of()).passed());
        var result = verify(inventory, initial, null, null, LOCAL);
        assertEquals(Verdict.PENDING, result.verdict());
        assertTrue(result.openFaults().isEmpty());
        assertEquals(5, result.rates().get(Metric.CORRESPONDENCE).pending().size());
        assertFalse(verify(inventory, initial, blind, null, LOCAL).passed());
        assertFalse(verify(inventory, initial, blind, comparison, List.of()).passed());
    }

    @Test void refusesSharedOrContaminatedSessionsAndPrematureBlindReview() {
        for (Table invalid : List.of(initial,
                new Table(CURRENT, initial.session(), blind.tableSha256(), blind.started(), blind.submitted(),
                        true, findings(), ZERO, List.of()),
                new Table(CURRENT, blind.session(), blind.tableSha256(), NOW, blind.submitted(),
                        true, findings(), ZERO, List.of()),
                new Table(CURRENT, blind.session(), blind.tableSha256(), blind.started(), blind.submitted(),
                        false, findings(), ZERO, List.of()))) {
            assertFalse(verify(inventory, initial, invalid, comparison, LOCAL).passed());
        }
    }

    @Test void duplicateSessionSpellingCannotMoveTheWorkflowBeyondStepSix() {
        for (var alias : List.of("Coordinator", "ｃｏｏｒｄｉｎａｔｏｒ", "coor dinator", "coor\u2028dinator")) {
            var disguised = new Table(CURRENT, alias, blind.tableSha256(), blind.started(), blind.submitted(),
                    true, findings(), ZERO, List.of());
            var result = verify(inventory, initial, disguised, comparison, LOCAL);
            assertEquals(Verdict.PENDING, result.verdict());
            assertTrue(result.receipts().stream().noneMatch(r -> r.check() == Check.BLIND));
            assertEquals(0, result.rates().get(Metric.MATHEMATICS).passed());
            var report = new StepReport(CURRENT.revision(), "已完成全部核验", StepReport.Meaning.COMPLETE,
                    "已完成全部核验", result.gaps(), result.receipts());
            var run = ResearchRun.start(CURRENT.paperId(), 6).dispatch(CURRENT.revision(), "rules");
            assertEquals(6, run.finish(run.pending().id(), report).step());
        }
    }

    @Test void reopeningADifferentSessionForTheSameReviewerDoesNotEstablishIndependence() {
        var first = new Table(CURRENT, initial.session(), initial.tableSha256(), initial.started(), initial.submitted(),
                false, findings(), ZERO, List.of(), "reviewer-5");
        for (String reviewer : List.of("reviewer-5", "REVIEWER-５", "\u200B")) {
            var second = new Table(CURRENT, blind.session(), blind.tableSha256(), blind.started(), blind.submitted(),
                    true, findings(), ZERO, List.of(), reviewer);
            var result = verify(inventory, first, second, comparison, LOCAL);
            assertFalse(result.passed());
            assertTrue(result.receipts().stream().noneMatch(r -> r.check() == Check.BLIND || r.check() == Check.ALIGNED));
            assertFalse(result.gaps().toString().contains(reviewer));
        }
        var independent = new Table(CURRENT, blind.session(), blind.tableSha256(), blind.started(), blind.submitted(),
                true, findings(), ZERO, List.of(), "reviewer-6");
        assertTrue(verify(inventory, first, independent, comparison, LOCAL).passed());
    }

    @Test void sealedReviewTablesCannotDoubleAsLocalRepairAndCommitEvidence() {
        for (var check : List.of(Check.COMMIT, Check.FINAL_FILES, Check.RECHECKED)) {
            for (String hash : List.of(initial.tableSha256(), blind.tableSha256(), comparison.recordSha256())) {
                var receipts = LOCAL.stream().map(r -> r.check() == check
                        ? new Receipt(check, CURRENT.revision(), "local", "sha256:" + hash) : r).toList();
                var result = verify(inventory, initial, blind, comparison, receipts);
                assertEquals(Verdict.PENDING, result.verdict());
                assertTrue(result.receipts().stream().noneMatch(r -> r.check() == check));
            }
        }
    }

    @Test void refusesStaleRevisionsRoundsArtifactsAndPartialRechecksAfterRepair() {
        for (Freeze stale : List.of(new Freeze("paper", "prior", "round-2", CURRENT.manifestSha256()),
                new Freeze("paper", "commit", "round-1", CURRENT.manifestSha256()),
                new Freeze("paper", "commit", "round-2", "f".repeat(64)))) {
            var old = new Table(stale, blind.session(), blind.tableSha256(), blind.started(), blind.submitted(),
                    true, findings(), ZERO, List.of());
            assertFalse(verify(inventory, initial, old, comparison, LOCAL).passed());
        }
        var partial = findings();
        partial.remove(MATH);
        var result = verify(inventory, initial, sheet(true, partial), comparison, LOCAL);
        var rate = result.rates().get(Metric.MATHEMATICS);
        assertEquals("1/2（50%）", rate.summary());
        assertEquals(Set.of("C003"), rate.pending());
        assertFalse(result.passed());
        assertTrue(result.receipts().stream().noneMatch(r -> r.check() == Check.BLIND));
    }

    @Test void resolvedOnlyWithExplicitSourceRulingAndCannotOverruleTwoFailures() {
        var mismatch = findings();
        mismatch.put(MATH, BAD);
        Table rejection = sheet(true, mismatch);
        assertFalse(verify(inventory, initial, rejection, comparison, LOCAL).passed());
        var resolution = compare(Map.of(MATH, GOOD), Map.of());
        assertTrue(verify(inventory, initial, rejection, resolution, LOCAL).passed());
        var failed = verify(inventory, sheet(false, mismatch), rejection, resolution, LOCAL);
        assertEquals(Verdict.FAIL, failed.verdict());
        assertEquals(Set.of("C003"), failed.rates().get(Metric.MATHEMATICS).failed());
    }

    @Test void missingSourceOrUnsubstantiatedEvidenceCannotEarnCoverage() {
        var partial = findings();
        partial.put(MATH, new Finding(Verdict.PASS, "完成了", ""));
        partial.put(new Cell(Metric.ORIGINAL_TEXT, "C001"), new Finding(Verdict.PENDING, GOOD.evidenceSha256(), "无原文"));
        var result = verify(inventory, sheet(false, partial), sheet(true, partial), comparison, LOCAL);
        assertFalse(result.passed());
        assertEquals(2, result.rates().get(Metric.ORIGINAL_TEXT).passed());
        assertEquals(1, result.rates().get(Metric.MATHEMATICS).passed());
    }

    @Test void missingDoiCheckOrMissingBacklinkCannotBeHiddenByEqualTotals() {
        var partial = findings();
        partial.remove(new Cell(Metric.DOI, "R002#2"));
        partial.put(new Cell(Metric.DOI, "R003#1"), GOOD);
        partial.remove(new Cell(Metric.CORRESPONDENCE, "R001"));
        var result = verify(inventory, initial, sheet(true, partial), comparison, LOCAL);
        assertEquals(2, result.rates().get(Metric.DOI).passed());
        assertEquals(4, result.rates().get(Metric.CORRESPONDENCE).passed());
        assertFalse(result.passed());
    }

    @Test void unknownOrEmptyDenominatorsDoNotGetFreeCredit() {
        var empty = new Inventory(CURRENT, true, List.of(), List.of(), Map.of(), Set.of());
        var a = sheet(false, Map.of());
        var b = sheet(true, Map.of());
        assertFalse(verify(empty, a, b, comparison, LOCAL).passed());
        var reasons = new HashMap<Metric, String>();
        for (Metric metric : Metric.values()) reasons.put(metric, "全篇核定无引用");
        var documented = new Inventory(CURRENT, true, List.of(), List.of(), reasons, Set.of());
        assertTrue(verify(documented, a, b, comparison, LOCAL).passed());
        var partial = new Inventory(CURRENT, false, List.of(), List.of(), reasons, Set.of());
        var unknown = verify(partial, a, b, comparison, LOCAL);
        assertFalse(unknown.passed());
        assertEquals("待核定", unknown.rates().get(Metric.DOI).summary());
    }

    @Test void priorIssuesAndNewDisagreementsRequireCurrentRechecks() {
        var newer = new Inventory(CURRENT, true, inventory.references(), inventory.citations(), Map.of(), Set.of("P1"));
        assertFalse(verify(newer, initial, blind, comparison, LOCAL).passed());
        var faults = new HashMap<>(ZERO);
        faults.put(Fault.FABRICATION_OR_ATTRIBUTION, Set.of("P2"));
        var b = new Table(CURRENT, blind.session(), blind.tableSha256(), blind.started(), blind.submitted(),
                true, findings(), faults, List.of());
        assertFalse(verify(newer, initial, b, compare(Map.of(), Map.of("P1", GOOD)), LOCAL).passed());
        assertTrue(verify(newer, initial, b, compare(Map.of(), Map.of("P1", GOOD, "P2", GOOD)), LOCAL).passed());
        var a = new Table(CURRENT, initial.session(), initial.tableSha256(), initial.started(), initial.submitted(),
                false, findings(), faults, List.of());
        assertEquals(Verdict.FAIL, verify(inventory, a, b, comparison, LOCAL).verdict());
    }

    @Test void noRulingCanReplaceMissingIndependentSourceAccess() {
        var incomplete = findings();
        incomplete.put(MATH, new Finding(Verdict.PENDING, GOOD.evidenceSha256(), "原文不可得"));
        var override = compare(Map.of(MATH, GOOD), Map.of());
        var result = verify(inventory, initial, sheet(true, incomplete), override, LOCAL);
        assertFalse(result.passed());
        assertEquals(Set.of("C003"), result.rates().get(Metric.MATHEMATICS).pending());
    }

    @Test void blindPendingOrSelfReferentialEvidenceCannotSignOffOnCoverage() {
        for (var finding : List.of(new Finding(Verdict.PENDING, GOOD.evidenceSha256(), "原文暂时不可见"),
                new Finding(Verdict.PASS, initial.tableSha256(), "见初核表"),
                new Finding(Verdict.PASS, GOOD.evidenceSha256(), "\u00a0\u200b"),
                new Finding(Verdict.PASS, blind.tableSha256(), "见本表"),
                new Finding(Verdict.PASS, CURRENT.manifestSha256(), "见清单"))) {
            var partial = findings();
            partial.put(MATH, finding);
            var result = verify(inventory, initial, sheet(true, partial), comparison, LOCAL);
            assertFalse(result.passed());
            assertTrue(result.receipts().stream().noneMatch(r -> r.check() == Check.BLIND));
            assertEquals(Set.of("C003"), result.rates().get(Metric.MATHEMATICS).pending());
        }
    }

    @Test void neitherSealedTableNorTheComparisonItselfCanSupplySourceArbitration() {
        var mismatch = findings();
        mismatch.put(MATH, BAD);
        var rejection = sheet(true, mismatch);
        for (String hash : List.of(initial.tableSha256(), blind.tableSha256(), comparison.recordSha256())) {
            var circular = new Finding(Verdict.PASS, hash, "核验结论");
            var result = verify(inventory, initial, rejection, compare(Map.of(MATH, circular), Map.of()), LOCAL);
            assertFalse(result.passed());
            assertTrue(result.receipts().stream().noneMatch(r -> r.check() == Check.ALIGNED));
            var prior = new Inventory(CURRENT, true, inventory.references(), inventory.citations(), Map.of(), Set.of("P1"));
            assertFalse(verify(prior, initial, blind, compare(Map.of(), Map.of("P1", circular)), LOCAL).passed());
        }
    }

    @Test void whitespaceAliasesAndReusedComparisonHashesDoNotProveIndependence() {
        for (String suffix : List.of(" ", "\u00a0", "\u200b")) {
            var alias = new Table(CURRENT, initial.session() + suffix, blind.tableSha256(), blind.started(),
                    blind.submitted(), true, findings(), ZERO, List.of());
            assertFalse(verify(inventory, initial, alias, comparison, LOCAL).passed());
        }
        var reused = new Comparison(CURRENT, "checker", blind.tableSha256(), NOW.plusSeconds(60),
                initial.tableSha256(), blind.tableSha256(), Map.of(), Map.of(), List.of());
        assertFalse(verify(inventory, initial, blind, reused, LOCAL).passed());
    }

    @Test void confirmedFaultsRemainFailuresWhenComparisonIsMissing() {
        var faults = new HashMap<>(ZERO);
        faults.put(Fault.SUBSTANTIVE_ERROR, Set.of("P2"));
        var a = new Table(CURRENT, initial.session(), initial.tableSha256(), initial.started(), initial.submitted(),
                false, findings(), faults, List.of());
        var b = new Table(CURRENT, blind.session(), blind.tableSha256(), blind.started(), blind.submitted(),
                true, findings(), faults, List.of());
        var result = verify(inventory, a, b, null, LOCAL);
        assertEquals(Verdict.FAIL, result.verdict());
        assertEquals(Set.of("P2"), result.openFaults().get(Fault.SUBSTANTIVE_ERROR));
        assertFalse(result.openFaults().containsKey(Fault.UNDISCLOSED_SECONDARY));
    }

    @Test void partialArbitrationCannotHideConfirmedOrRecheckedErrorsFromTheNextRound() {
        var first = new HashMap<>(ZERO);
        first.put(Fault.SUBSTANTIVE_ERROR, Set.of("P1"));
        var second = new HashMap<>(ZERO);
        second.put(Fault.SUBSTANTIVE_ERROR, Set.of("P1", "P2", "P3"));
        var a = new Table(CURRENT, initial.session(), initial.tableSha256(), initial.started(), initial.submitted(),
                false, findings(), first, List.of());
        var b = new Table(CURRENT, blind.session(), blind.tableSha256(), blind.started(), blind.submitted(),
                true, findings(), second, List.of());
        var pending = new Finding(Verdict.PENDING, GOOD.evidenceSha256(), "waiting for erratum");
        var partial = compare(Map.of(), Map.of("P2", BAD, "P3", pending));
        var result = verify(inventory, a, b, partial, LOCAL);
        assertEquals(Verdict.FAIL, result.verdict());
        assertEquals(Set.of("P1", "P2"), result.openFaults().get(Fault.SUBSTANTIVE_ERROR));
        assertTrue(result.gaps().stream().anyMatch(gap -> gap.contains("P3")));
        assertTrue(result.receipts().stream().noneMatch(receipt -> receipt.check() == Check.ZERO_ERRORS));

        var report = new StepReport(CURRENT.revision(), "全部完成", StepReport.Meaning.COMPLETE,
                "全部完成", result.gaps(), result.receipts());
        var run = ResearchRun.start(CURRENT.paperId(), 6).dispatch(CURRENT.revision(), "rules");
        var next = run.finish(run.pending().id(), report);
        assertEquals(6, next.step());
        assertEquals(1, next.used());
    }

    @Test void auxiliaryReceiptsRequireSameRevisionExactlyOnce() {
        var invalid = new java.util.ArrayList<>(LOCAL);
        invalid.add(LOCAL.getFirst());
        invalid.set(1, new Receipt(Check.COMMIT, "prior", "local", "old"));
        var result = verify(inventory, initial, blind, comparison, invalid);
        assertFalse(result.passed());
        assertEquals(2, result.gaps().size());
        assertFalse(verify(inventory, initial, blind, comparison, null).passed());
    }

    @Test void unreportedFaultCountIsUnknownEvenWhenAllSevenMetricsPass() {
        var partial = new HashMap<>(ZERO);
        partial.remove(Fault.SUBSTANTIVE_ERROR);
        var b = new Table(CURRENT, blind.session(), blind.tableSha256(), blind.started(), blind.submitted(),
                true, findings(), partial, List.of());
        var result = verify(inventory, initial, b, comparison, LOCAL);
        assertFalse(result.openFaults().containsKey(Fault.SUBSTANTIVE_ERROR));
        assertEquals(Verdict.PENDING, result.verdict());
        assertTrue(result.rates().values().stream().allMatch(Rate::complete));
    }

    @Test void missingEntryIsStillCountedEvenWhenBothSheetsReportSuccess() {
        var entries = List.of(new Reference("R001", false, List.of("a"), ""), inventory.references().getLast());
        var missing = new Inventory(CURRENT, true, entries, inventory.citations(), Map.of(), Set.of());
        var result = verify(missing, initial, blind, comparison, LOCAL);
        assertEquals(Verdict.FAIL, result.verdict());
        assertEquals(5, result.rates().get(Metric.CORRESPONDENCE).counted());
        assertEquals(Set.of("R001"), result.rates().get(Metric.CORRESPONDENCE).failed());
        assertEquals(Set.of("C001"), result.rates().get(Metric.CORRESPONDENCE).pending());
        assertEquals(3, result.rates().get(Metric.CORRESPONDENCE).passed());
    }

    @Test void draftPreviewShowsOnlyBoundedIssueIdsBeforeDenominatorsAreKnown() {
        var draft = new Inventory(CURRENT, false,
                java.util.stream.IntStream.rangeClosed(1, 12).mapToObj(n ->
                        new Reference("R" + n, false, List.of(), "")).toList(),
                List.of(), Map.of(), Set.of());
        var rate = verify(draft, null, null, null, List.of()).rates().get(Metric.CORRESPONDENCE);
        assertEquals(12, rate.failed().size());
        assertTrue(rate.summary().startsWith("待核定"));
        assertTrue(rate.summary().contains("R1、R2、R3"));
        assertTrue(rate.summary().contains("12 项"));
        assertFalse(rate.summary().contains("R12") || rate.summary().contains("%"));
        assertEquals("待核定", new Rate(0, 1, false, "", Set.of("private"), Set.of()).summary());
    }
}
