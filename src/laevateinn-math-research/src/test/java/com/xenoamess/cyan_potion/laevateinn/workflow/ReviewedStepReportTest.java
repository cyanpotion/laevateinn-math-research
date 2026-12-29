package com.xenoamess.cyan_potion.laevateinn.workflow;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Check;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Meaning;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Receipt;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

final class ReviewedStepReportTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final UUID REQUEST = UUID.fromString("01e08888-f1d0-4ccd-b073-df0072a97ece");
    private static final String EVIDENCE = "0123456789abcdef".repeat(4);

    private static List<Receipt> local(int step) {
        return StepReport.required(step).stream().sorted()
                .map(c -> new Receipt(c, "v1", "session-" + c, "checks/" + c)).toList();
    }

    private static StepReport complete(String text, List<Receipt> receipts) {
        return new StepReport("v1", text, Meaning.COMPLETE, text, List.of(), receipts);
    }

    private static StepReport review(String text) {
        String reader = "auto-" + REQUEST;
        String coordinator = "auto-115eba88-7260-4bc4-863a-dad9eaa13499";
        String path = "research/reviews/" + reader + ".json";
        return complete(text, List.of(
                new Receipt(Check.REVIEW, "v1", reader, path),
                new Receipt(Check.EQUAL_REVIEWS, "v1", "ReviewScorer", path),
                new Receipt(Check.NO_IMPROVEMENTS, "v1", reader, path),
                new Receipt(Check.RECHECKED, "v1", coordinator, path)));
    }

    @Test void resolvedHistoricalFindingsSurviveReopenButNeverCertifyTheReferenceAudit() throws Exception {
        var old = review("审稿完成。原稿尚未完成的论证本版已补齐。");
        rejected(5, old);
        var current = old.withReviewDecision(EVIDENCE, "a".repeat(64));
        var restored = JSON.readValue(JSON.writeValueAsBytes(current), StepReport.class);
        assertEquals(current, restored);
        assertTrue(restored.gaps(5).isEmpty());
        assertTrue(restored.positiveConclusion(5));
        assertEquals(EVIDENCE, restored.reviewBinding().independentDigest());
        assertEquals("a".repeat(64), restored.reviewBinding().coordinatorDigest());
        assertEquals(restored.receipts().getLast().source(), restored.reviewBinding().coordinator());
        assertEquals("", review("本轮审稿完成。").reviewBinding().coordinatorDigest());
        assertFalse(restored.positiveIndependentConclusion(5));
        rejected(6, restored);
        assertTrue(restored.gaps(6).contains("已完成本版补审，请继续核验引用。"));
        assertThrows(IllegalArgumentException.class, () -> current.withReviewDecision(EVIDENCE, EVIDENCE));
        assertThrows(IllegalArgumentException.class, () -> old.withReviewDecision("bad", EVIDENCE));
    }

    @Test void pendingSecondReviewKeepsActualEvidenceGapsWithoutInferringNewProblemsFromProse() throws Exception {
        var first = review("已完成本轮协调复核。未发现需要修改正文的实质问题。本轮保留原稿，无待关闭的旧意见，无新增待修事项。");
        String missing = "请在同一冻结稿上独立复审。";
        var report = new StepReport("v1", first.reply(), Meaning.COMPLETE, first.quote(), List.of(missing),
                List.of(first.receipts().get(0), first.receipts().get(2)), 1);
        var restored = JSON.readValue(JSON.writeValueAsBytes(report), StepReport.class);
        var gaps = restored.gaps(5);
        assertTrue(gaps.contains(missing));
        assertTrue(gaps.contains("缺少核验 · " + Check.EQUAL_REVIEWS.description()));
        assertTrue(gaps.contains("缺少核验 · " + Check.RECHECKED.description()));
        assertEquals(3, gaps.size(), gaps.toString());
        assertFalse(restored.positiveConclusion(5));
        assertThrows(IllegalArgumentException.class, () -> restored.withReviewDecision(EVIDENCE, "a".repeat(64)));
    }

    @Test void reviewRequiresExactTwoDeliveriesBothRolesAndAllLocalChecks() {
        var old = review("本轮审稿已完成。");
        var signed = old.withReviewDecision(EVIDENCE, "a".repeat(64));
        rejected(5, complete("本轮已完成审稿。", signed.receipts()));
        rejected(5, new StepReport("v1", old.reply(), Meaning.INCOMPLETE, old.quote(), List.of(), signed.receipts()));
        rejected(5, new StepReport("v1", old.reply(), Meaning.COMPLETE, old.quote(), List.of("有待办"), signed.receipts()));
        var local = new ArrayList<>(signed.receipts());
        var seal = local.getLast();
        for (String part : List.of(EVIDENCE, "a".repeat(64), seal.location().substring(seal.location().length() - 64))) {
            local.set(local.size() - 1, new Receipt(Check.RECHECKED, "v1", seal.source(),
                    seal.location().replace(part, "b".repeat(64))));
            rejected(5, complete(old.reply(), local));
        }
        local.set(local.size() - 1, seal);
        local.remove(1);
        rejected(5, complete(old.reply(), local));
        var same = new ArrayList<>(old.receipts());
        same.set(3, new Receipt(Check.RECHECKED, "v1", same.getFirst().source(), same.getFirst().location()));
        assertThrows(IllegalArgumentException.class, () ->
                complete(old.reply(), same).withReviewDecision(EVIDENCE, EVIDENCE));
    }

    private static StepReport legacy(int step) {
        return complete(step == 4 ? "本版全文所有数学结论均已完成形式化证明。"
                : "本版全篇参考文献及引用均已核验完成，无遗留问题。", local(step));
    }

    private static void rejected(int step, StepReport report) {
        assertFalse(report.positiveConclusion(step));
        assertFalse(report.gaps(step).isEmpty());
    }

    @ParameterizedTest @ValueSource(ints = {4, 6})
    void independentApprovalOfNaturalTextSurvivesAPausedRoundTrip(int step) throws Exception {
        String quote = step == 4 ? "这版稿子里的数学论断没有一条落在 Lean 证明之外"
                : "本稿书目和文中征引逐处查过了，所有疑点均已消除";
        var report = new StepReport("v1", "本次的结论是“" + quote + "”。",
                Meaning.COMPLETE, quote, List.of(), local(step));
        rejected(step, report);
        var reviewed = report.withOpinion(step, REQUEST, EVIDENCE);
        assertEquals(local(step), reviewed.receipts().subList(0, report.receipts().size()));
        assertEquals(REQUEST.toString(), reviewed.uniqueCurrent(Check.MODEL_OPINION).source());
        assertTrue(reviewed.positiveConclusion(step));
        assertFalse(reviewed.positiveIndependentConclusion(step));
        assertTrue(reviewed.gaps(step).isEmpty());
        var pending = ResearchRun.start("paper", step, 1).dispatch("v1", "rules").pause();
        var held = pending.finish(pending.pending().id(), reviewed);
        var restored = JSON.readValue(JSON.writeValueAsBytes(held), ResearchRun.class);
        assertEquals(held, restored);
        assertEquals(step + 1, restored.resume().step());
        rejected(step, report);
    }

    @ParameterizedTest @ValueSource(ints = {4, 6})
    void recordsPredatingOpinionAndLocalGapCountKeepTheirOriginalChecks(int step) throws Exception {
        for (var old : List.of(legacy(step), complete("已完成。", local(step)))) {
            ObjectNode record = JSON.valueToTree(old);
            record.remove("localGapCount");
            var restored = JSON.treeToValue(record, StepReport.class);
            assertEquals(old, restored);
            boolean accepted = old.equals(legacy(step));
            assertEquals(accepted, restored.positiveConclusion(step));
            assertEquals(accepted, restored.gaps(step).isEmpty());
        }
    }

    @Test void aConditionalTheoremTitleDoesNotVetoAReviewedConclusion() {
        String text = "本稿所有数学断言均已逐项给出 Lean 证明，包括如果两边相等则差为零的命题。";
        var report = complete(text, local(4));
        rejected(4, report);
        assertTrue(report.withOpinion(4, REQUEST, EVIDENCE).gaps(4).isEmpty());
    }

    @Test void aLegacyArtifactLocationMayStartWithTheSamePrefix() {
        var receipts = local(7).stream().map(r -> new Receipt(r.check(), r.revision(), r.source(),
                "model-opinion-v1:" + r.location())).toList();
        assertTrue(complete("本篇经验与检查表整理完成。", receipts).gaps(7).isEmpty());
    }

    @ParameterizedTest @ValueSource(ints = {4, 6})
    void changingAnyBoundFieldCannotFallBackToLegacyAcceptance(int step) {
        var approved = legacy(step).withOpinion(step, REQUEST, EVIDENCE);
        var all = approved.receipts();
        String text = approved.reply();
        rejected(step, new StepReport("v1", text + "\n详情见附录。", Meaning.COMPLETE, text, List.of(), all));
        rejected(step, new StepReport("v1", text, Meaning.COMPLETE, text.substring(0, text.length() - 1), List.of(), all));
        rejected(step, new StepReport("v2", text, Meaning.COMPLETE, text, List.of(), all.stream()
                .map(r -> new Receipt(r.check(), "v2", r.source(), r.location())).toList()));

        for (var receipt : all) {
            for (var changed : List.of(new Receipt(receipt.check(), "v2", receipt.source(), receipt.location()),
                    new Receipt(receipt.check(), "v1", UUID.randomUUID().toString(), receipt.location()),
                    new Receipt(receipt.check(), "v1", receipt.source(), receipt.location() + "x"),
                    new Receipt(Check.LESSON, "v1", receipt.source(), receipt.location()))) {
                var edited = new ArrayList<>(all);
                edited.set(all.indexOf(receipt), changed);
                rejected(step, complete(text, edited));
            }
        }
        var opinion = all.getLast();
        var copy = new ArrayList<>(all);
        copy.set(copy.size() - 1, new Receipt(Check.MODEL_OPINION, "v1", opinion.source(),
                opinion.location().replace(EVIDENCE, "a".repeat(64))));
        rejected(step, complete(text, copy));
        copy = new ArrayList<>(all);
        Collections.swap(copy, 0, 1);
        rejected(step, complete(text, copy));
        copy = new ArrayList<>(all);
        copy.add(opinion);
        rejected(step, complete(text, copy));
        assertThrows(IllegalArgumentException.class, () -> approved.withOpinion(step, UUID.randomUUID(), EVIDENCE));
    }

    @ParameterizedTest @ValueSource(ints = {4, 6})
    void approvalRequiresCompleteStatusLiteralQuoteNoGapsAndEveryCurrentLocalReceipt(int step) {
        var text = legacy(step).reply();
        var receipts = local(step);
        var bad = new ArrayList<StepReport>();
        for (var meaning : Meaning.values()) {
            if (meaning != Meaning.COMPLETE) bad.add(new StepReport("v1", text, meaning, text, List.of(), receipts));
        }
        for (int count : List.of(0, 1)) {
            bad.add(new StepReport("v1", text, Meaning.COMPLETE, text, List.of("待复核"), receipts, count));
        }
        for (String quote : List.of("", "。", "改写后的结论")) {
            bad.add(new StepReport("v1", text, Meaning.COMPLETE, quote, List.of(), receipts));
        }
        for (var receipt : receipts) {
            var edited = new ArrayList<>(receipts);
            edited.remove(receipt);
            bad.add(complete(text, edited));
            edited.add(new Receipt(receipt.check(), "v0", receipt.source(), receipt.location()));
            bad.add(complete(text, edited));
            edited.set(edited.size() - 1, receipt);
            edited.add(receipt);
            bad.add(complete(text, edited));
        }
        for (var report : bad) {
            assertThrows(IllegalArgumentException.class, () -> report.withOpinion(step, REQUEST, EVIDENCE));
        }
    }

    @Test void opinionIsScopedToOneStepEvenWhenBothSetsOfReceiptsAreAvailable() {
        var receipts = new ArrayList<>(local(4));
        receipts.addAll(local(6));
        var report = complete("本版已全面复核。", receipts);
        var reviewed = report.withOpinion(4, REQUEST, EVIDENCE);
        rejected(6, reviewed);
        for (int step : List.of(0, 1, 2, 3, 5, 7)) {
            assertThrows(IllegalArgumentException.class, () -> report.withOpinion(step, REQUEST, EVIDENCE));
            rejected(step, reviewed);
        }
    }

    @Test void independentRequestAndEvidenceAreMandatoryAndCannotReplaceIndependentBlindVerification() {
        var report = legacy(6);
        assertThrows(IllegalArgumentException.class, () -> report.withOpinion(6, null, EVIDENCE));
        assertThrows(IllegalArgumentException.class, () -> report.withOpinion(6, REQUEST, null));
        for (String digest : List.of("", EVIDENCE.substring(1), EVIDENCE + "0", EVIDENCE.toUpperCase(), "g".repeat(64))) {
            assertThrows(IllegalArgumentException.class, () -> report.withOpinion(6, REQUEST, digest));
        }
        var initial = report.uniqueCurrent(Check.INITIAL);
        for (var blind : List.of(new Receipt(Check.BLIND, "v1", initial.source(), "other"),
                new Receipt(Check.BLIND, "v1", "other", initial.location()),
                new Receipt(Check.BLIND, "v1", " " + REQUEST.toString().toUpperCase(), "other"))) {
            var current = new ArrayList<>(report.receipts());
            current.set(current.indexOf(report.uniqueCurrent(Check.BLIND)), blind);
            var duplicate = complete(report.reply(), current);
            assertThrows(IllegalArgumentException.class, () -> duplicate.withOpinion(6, REQUEST, EVIDENCE));
        }
    }
}
