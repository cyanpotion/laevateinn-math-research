package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

final class ManuscriptSubmissionTest {
    private static ObjectNode opening() {
        return ManuscriptJourneyTest.opening();
    }

    private static ObjectNode optimization() {
        return ManuscriptJourneyTest.optimization().put("binding", "a".repeat(64));
    }

    private static void valid(int step, ObjectNode data) throws IOException {
        var original = data.deepCopy();
        ManuscriptSubmission.validate(step, data);
        assertEquals(original, data);
    }

    private static void invalid(int step, ObjectNode data, String field) {
        var original = data.deepCopy();
        var failure = assertThrows(IOException.class, () -> ManuscriptSubmission.validate(step, data));
        assertEquals(original, data);
        assertTrue(failure.getMessage().contains(field), failure::getMessage);
        assertFalse(failure.getMessage().contains("private-sample"));
    }

    @Test void acceptsActualStageShapesWithoutDecidingOwnershipCoverageOrTheOutcome() throws IOException {
        var first = opening();
        first.putArray("channels").add("合成目录").add("第二目录");
        ((ObjectNode) first.at("/prior/0")).put("relation", "covered");
        valid(1, first);
        var next = optimization().put("before", "An excerpt to verify against the previous edition.")
                .put("support", "An excerpt to verify against the current edition.")
                .put("assessment", "本稿下界未达标，仍需补充证明");
        ((ObjectNode) next.path("estimate")).put("low", 20);
        valid(3, next);
        valid(3, next.putNull("journal").putNull("route").putNull("estimate").put("stop", "continue"));
        for (int step : List.of(0, 2, 4, 5, 6, 7)) valid(step, first.objectNode());
    }

    @Test void openingIdentifiesTheActualFieldAndManuscriptLineWithoutRepeatingTheInput() {
        invalid(1, opening().putNull("title"), "data.title");
        var first = opening();
        first.putArray("terms").add("text").addObject().put("private-sample", true);
        invalid(1, first, "terms");
        invalid(1, opening().put("body", "Unstructured private-sample."), "# Abstract");
        for (String field : List.of("locator", "url", "relation", "reference", "comparison")) {
            first = opening();
            ((ObjectNode) first.at("/prior/0")).putArray(field).add("private-sample");
            invalid(1, first, "data.prior[0]." + field);
        }
        first = opening();
        ((ObjectNode) first.at("/prior/0")).put("url", "https://example.org/doc?q=private-sample");
        invalid(1, first, "data.prior[0].url");
        first = opening();
        first.put("body", first.path("body").textValue().replace("# Introduction", "$\\badcommand$\n\n# Introduction"));
        invalid(1, first, "data.body 第 4 行");
    }

    @Test void openingAcceptsMultiplePublicVersionsOrAnIdentifierAndChecksEverySource() throws Exception {
        var data = opening();
        var work = (ObjectNode) data.at("/prior/0");
        String extra = "https://example.org/preprint";
        String original = work.path("reference").textValue();
        String versioned = original + " DOI 10.1234/example.v1 DOI 10.1234/example.v2 " + extra;
        work.put("reference", versioned);
        valid(1, data);
        var search = OpeningStageSearch.parse(data, LocalDate.now(), List.of(extra));
        assertTrue(search.report().contains("匹配（检索页 1）"));
        assertEquals("# References\n[1] " + versioned + " " + work.path("url").textValue(), search.references());
        assertEquals(ManuscriptSubmission.openingReferences(data), search.references());
        for (String bad : List.of("https://localhost/private-sample", "https://example.org/p?q=private-sample",
                "10.1234/example?sig=private-sample",
                "https://example.org/p#signature=private-sample", "http://example.org/private-sample")) {
            work.put("reference", original + " " + bad);
            invalid(1, data, "data.prior[0].url");
            assertThrows(IOException.class, () -> OpeningStageSearch.parse(data, LocalDate.now(), List.of(extra)));
        }
        work.remove("url");
        work.put("reference", original + " DOI 10.1234/example.v1");
        valid(1, data);
        search = OpeningStageSearch.parse(data, LocalDate.now(), List.of("https://doi.org/10.1234/example.v1"));
        assertTrue(search.report().contains("匹配（检索页 1）"));
        assertEquals(ManuscriptSubmission.openingReferences(data), search.references());
        work.put("reference", original);
        invalid(1, data, "data.prior[0].url");
    }

    @Test void optimizationReportsTypesAndEnumChoicesWithoutAcceptingEvidence() {
        invalid(3, optimization().put("targetPercent", "35%"), "data.targetPercent");
        invalid(3, optimization().put("title", "A title\nprivate-sample"), "data.title");
        invalid(3, optimization().put("body", "$\\badcommand$ private-sample"), "data.body 第 1 行");
        invalid(3, optimization().put("stop", "private-sample"), "data.stop");
        invalid(3, optimization().putNull("after"), "data.after");
        invalid(3, optimization().put("before", "  "), "data.before");
        invalid(3, optimization().put("impact", " "), "data.impact");
        invalid(3, optimization().put("estimate", "private-sample"), "data.estimate");
        var data = optimization();
        ((ObjectNode) data.path("estimate")).put("high", 10);
        invalid(3, data, "data.estimate.low");
        data = optimization();
        data.putObject("sources").putArray("estimate").add(3);
        invalid(3, data, "data.sources.estimate");
    }

    @Test void theFormDoesNotChooseMathematicalHeadingsOrSetExcerptLengths() throws IOException {
        var first = opening();
        valid(1, first.put("body", first.path("body").textValue().replace("Theorem", "Fact")
                .replace("Proof", "Justification")));
        valid(3, optimization().put("before", "a, b, c.").put("impact", "结论。"));
    }

    @Test void revisionExcerptsMustBeContiguousInTheResolvedBodyBeforeTheBibliography() {
        var draft = optimization().put("body", "The sum is $\\frac{1}{n}$.\nFirst line\nSecond line.\n# References\n[1] Source.")
                .put("claim", "The sum is $\\frac{1}{n}$.").put("support", "First line\nSecond line.")
                .put("before", "Only in the old edition.").put("after", "Second line.");
        assertEquals(List.of(), OptimizeStageProposal.missingExcerpts(draft));
        draft.put("support", "First line Second line.").put("after", "[1] Source.");
        var snapshot = draft.deepCopy();
        assertEquals(List.of("data.support", "data.after"), OptimizeStageProposal.missingExcerpts(draft));
        assertEquals(snapshot, draft);
        draft.put("claim", "The sum is $\\frac{1}{N}$.");
        assertEquals(List.of("data.claim", "data.support", "data.after"), OptimizeStageProposal.missingExcerpts(draft));
    }

    @Test void closureFlagsMustBeBooleansButTheReviewDecidesWhetherTheySuffice() throws IOException {
        var data = optimization().putNull("estimate").put("stop", "exhausted");
        var closure = data.putObject("closure");
        for (var key : List.of("correctness", "originality", "reproducibility", "fit", "reason", "risks"))
            closure.put(key, "待核查的具体内容");
        closure.put("targetUnmet", true).put("noActionableChange", "true");
        invalid(3, data, "data.closure.noActionableChange");
        closure.put("noActionableChange", false);
        valid(3, data);
        closure.remove("risks");
        invalid(3, data, "data.closure.risks");
    }

    @Test void theParserRetainsLongOptimizationNotesWithoutRelaxingTheOriginalQuoteCheck() throws IOException {
        var data = optimization().put("assessment", "同类病例样本不足。".repeat(600));
        valid(3, data);
        var choice = new JournalStage.FirstChoice("Example 1", "regular", "三区", 21, 39, "合成依据", "样本稀少", "v1");
        var parsed = OptimizeStageProposal.read(data, data.path("binding").textValue(), choice, 35);
        assertEquals(data.path("assessment").textValue(), parsed.comparison().assessment());
        data.put("support", "An absent proof sentence.");
        assertThrows(IllegalArgumentException.class,
                () -> OptimizeStageProposal.read(data, data.path("binding").textValue(), choice, 35));
    }
}
