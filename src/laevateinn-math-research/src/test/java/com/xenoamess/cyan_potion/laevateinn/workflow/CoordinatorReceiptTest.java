package com.xenoamess.cyan_potion.laevateinn.workflow;

import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Check;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Meaning;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Receipt;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

final class CoordinatorReceiptTest {
    private static final String QUOTE = "本轮核对完成。";
    private static final String SUMMARY = QUOTE + "原稿尚未处理的单点情形现已解决。下次先查边界。";
    private static final String DIGEST = "1".repeat(64);
    private static Receipt receipt(Check check) {
        return new Receipt(check, "v1", "local", "research/" + check + "#signed");
    }

    private static StepReport report(int step) {
        var receipts = new ArrayList<Receipt>();
        for (var check : StepReport.required(step)) receipts.add(receipt(check));
        if (step == 3) receipts.add(receipt(Check.TARGET));
        return new StepReport("v1", SUMMARY, Meaning.COMPLETE, QUOTE, List.of(), receipts);
    }

    @ParameterizedTest @ValueSource(ints = {1, 2, 3, 7})
    void onlyTheExactAssessmentAndEvidenceCanAdvance(int step) {
        var prior = report(step);
        assertFalse(prior.gaps(step).isEmpty());
        UUID id = UUID.randomUUID();
        var sealed = prior.withCoordinatorDecision(step, id, DIGEST);
        assertTrue(sealed.gaps(step).isEmpty());
        assertTrue(sealed.positiveConclusion(step));
        assertFalse(sealed.positiveIndependentConclusion(step));
        assertTrue(sealed.receipts().getLast().location().contains(id + ":" + DIGEST));
        assertThrows(IllegalArgumentException.class, () -> sealed.withCoordinatorDecision(step, id, DIGEST));
        assertFalse(new StepReport("v1", QUOTE, Meaning.COMPLETE, QUOTE,
                List.of(), sealed.receipts()).gaps(step).isEmpty());
        assertFalse(new StepReport("v1", SUMMARY, Meaning.COMPLETE, QUOTE,
                List.of("核实原文"), sealed.receipts()).gaps(step).isEmpty());
        var invalid = new ArrayList<>(sealed.receipts());
        var last = invalid.getLast();
        invalid.set(invalid.size() - 1, new Receipt(last.check(), "v1", last.source(),
                last.location().replace(DIGEST, "2".repeat(64))));
        assertFalse(new StepReport("v1", SUMMARY, Meaning.COMPLETE, QUOTE, List.of(), invalid).gaps(step).isEmpty());
        var first = sealed.receipts().getFirst();
        invalid = new ArrayList<>(sealed.receipts());
        invalid.set(0, new Receipt(first.check(), "v1", "other", first.location()));
        assertFalse(new StepReport("v1", SUMMARY, Meaning.COMPLETE, QUOTE, List.of(), invalid).gaps(step).isEmpty());
    }

    @Test void aCoordinatorCannotSubstituteForAnIndependentReviewerOrOmitLocalChecks() {
        for (int step : List.of(0, 4, 5, 6)) {
            assertThrows(IllegalArgumentException.class, () -> report(step).withCoordinatorDecision(step,
                    UUID.randomUUID(), DIGEST));
        }
        for (var receipts : List.of(List.of(receipt(Check.POLICY)), List.of(receipt(Check.BUILD),
                receipt(Check.REVISIONS), receipt(Check.EXHAUSTED), receipt(Check.TARGET)))) {
            var incomplete = new StepReport("v1", SUMMARY, Meaning.COMPLETE, QUOTE, List.of(), receipts);
            int step = receipts.size() == 1 ? 2 : 3;
            assertThrows(IllegalArgumentException.class, () -> incomplete.withCoordinatorDecision(step,
                    UUID.randomUUID(), DIGEST));
        }
    }

    @Test void quotedOverlapNeedsBothTheReportedRelationAndItsOwnReceipt() {
        String text = "比对结论为“前作已覆盖核心问题”。";
        for (var meaning : List.of(Meaning.COMPLETE, Meaning.COLLISION)) {
            var report = new StepReport("v1", text, meaning, "前作已覆盖核心问题", List.of(), List.of(receipt(Check.OVERLAP)));
            assertEquals(meaning == Meaning.COLLISION, report.confirmedCollision());
        }
    }
}
