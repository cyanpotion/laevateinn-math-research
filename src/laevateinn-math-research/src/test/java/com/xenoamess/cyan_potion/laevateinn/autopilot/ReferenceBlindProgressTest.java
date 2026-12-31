package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ReferenceBlindProgress.Coverage;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ReferenceBlindProgress.Series;
import com.xenoamess.cyan_potion.laevateinn.references.ReferenceAudit.Cell;
import com.xenoamess.cyan_potion.laevateinn.references.ReferenceAudit.Metric;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class ReferenceBlindProgressTest {
    private static final Coverage NEARLY = new Coverage(63, 64, new Cell(Metric.DOI, "R4#1"));
    private static final Coverage PARTIAL = new Coverage(17, 64, new Cell(Metric.METADATA, "R2"));

    @Test void aWorseTableCannotReplaceTheBestOrCombineWithIt() {
        var series = new Series();
        series.add(NEARLY);
        series.add(PARTIAL);
        assertTrue(series.choice().isEmpty());
        series.add(PARTIAL);
        String reason = series.choice();
        assertTrue(reason.startsWith(ResearchRun.REFERENCE_CHOICE));
        assertTrue(reason.contains("3 次") && reason.contains("63/64") && reason.contains("R4")
                && reason.contains("DOI") && !reason.contains("R2"), reason);
        series.add(new Coverage(63, 64, new Cell(Metric.MATHEMATICS, "C4")));
        assertTrue(series.choice().contains("4 次"));
    }

    @Test void onlyANewBestRestartsTheWait() {
        var series = new Series();
        series.add(PARTIAL);
        series.add(PARTIAL);
        series.add(NEARLY);
        assertTrue(series.choice().isEmpty());
        series.add(PARTIAL);
        assertTrue(series.choice().isEmpty());
        series.add(PARTIAL);
        assertTrue(series.choice().contains("5 次"));
        series.add(new Coverage(64, 64, null));
        assertTrue(series.choice().isEmpty());
    }

    @Test void confirmedErrorsAreNotMissingEvidence() {
        var audit = AuditJourneyTest.audit("核验依据", AuditJourneyTest.ORIGIN);
        var correction = (ObjectNode) audit.at("/rows/0/checks/CORRECTIONS");
        correction.put("result", "FAIL");
        assertTrue(ReferenceBlindProgress.fault(audit));
        correction.put("result", "PENDING");
        assertFalse(ReferenceBlindProgress.fault(audit));
        audit.withArray("/faults/SUBSTANTIVE_ERROR").add("C1");
        assertTrue(ReferenceBlindProgress.fault(audit));
        var comparison = AuditJourneyTest.compare();
        comparison.withArray("rechecks").addObject().put("result", "FAIL");
        assertTrue(ReferenceBlindProgress.fault(comparison));
    }
}
