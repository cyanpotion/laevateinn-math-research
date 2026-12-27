package com.xenoamess.cyan_potion.laevateinn.workflow;

import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Check;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Meaning;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Receipt;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

final class StepReportCompletionTest {
    private static final String PROOF = "本版全文所有数学结论均已完成形式化证明。";
    private static final String AUDIT = "本版全篇参考文献及引用均已核验完成，无遗留问题。";
    private static final String BLIND = "本版全篇参考文献及引用的独立盲核已完成。";

    private static List<Receipt> receipts(int step) {
        return StepReport.required(step).stream()
                .map(check -> new Receipt(check, "v2", "session-" + check, "evidence/" + check)).toList();
    }

    private static StepReport report(int step, String summary, String quote) {
        return new StepReport("v2", summary, Meaning.COMPLETE, quote, List.of(), receipts(step));
    }

    private static void accepts(int step, String summary, String quote) {
        var report = report(step, summary, quote);
        assertTrue(report.positiveConclusion(step), summary);
        assertEquals(List.of(), report.gaps(step), summary);
    }

    private static void rejects(int step, String summary, String quote) {
        var report = report(step, summary, quote);
        assertFalse(report.positiveConclusion(step), summary + " / " + quote);
        assertFalse(report.gaps(step).isEmpty(), summary);
    }

    @Test void completedProofOfTheWholePaperCanUseNaturalWordOrderAndNoteOptionalOfficialChecks() {
        for (String phrase : List.of(PROOF, "本稿每一项数学结论都已形式化。",
                "已完成本篇论文全部数学命题的 Lean 形式化证明。",
                "全文中所有数学结果的形式化验证均已通过。", "本版全文数学结论的形式化证明已经全部完成。",
                "本文所有数学结论均已在 Lean 中逐一完成形式化证明。", "本稿数学结论均已在 Lean 4 中证明。")) {
            accepts(4, phrase, phrase);
            accepts(4, phrase + "官方核验未执行。", phrase);
        }
        String detail = "Lean 和本机 Comparator 均已通过。尚未进行 Palomar 官方核验。";
        accepts(4, PROOF + detail, PROOF + detail);
        accepts(4, PROOF + "本机两项已全部通过。未执行官方核验。", PROOF);
        accepts(4, "**" + PROOF + "**", PROOF.substring(0, PROOF.length() - 1));
    }

    @Test void paperScopeCannotBeInferredFromToolSuccessTheoremSubsetsOrAQuotedGoal() {
        for (String text : List.of("已完成。", "本机两项已全部通过。未执行官方核验。", "本版全文所有数学结论均已登记。",
                "全文仅有一个结论已形式化。", "本稿主要定理均已完成形式化证明。",
                "本版正文的数学结论均已完成形式化证明。", "清单内全部数学结论已完成形式化证明。",
                "本版全文所有数学结论的形式化证明草稿已完成。", "本版全文所有数学结论形式化进展顺利。",
                "上一版全文所有数学结论均已完成形式化证明。", "本版全文所有数学结论均已完成非形式化证明。",
                "本版全文所有数学结论的形式化证明已提交，等候验证。", "本版全文所有数学结论均会完成形式化证明。")) {
            rejects(4, text, text);
        }
        rejects(4, PROOF, "完成形式化证明");
        rejects(4, PROOF + "官方核验未执行。", "官方核验未执行。");
        rejects(4, PROOF + "未执行官方核验与本机 Comparator。", PROOF);
    }

    @Test void aFinishedAuditAccountsForBothInventoriesAndExplicitlyClosesFindings() {
        for (String phrase : List.of(AUDIT, "本稿每条参考文献和每处正文引用均已核实，已无待核项。",
                "当前稿件的书目及文内引用都已经核实，没有遗留问题。",
                "全文引文和参考文献均已核查完毕，没有未解决的问题。",
                "已对本稿所有书目及文内引文逐项核实，不存在遗留事项。",
                "本篇论文的全部参考文献及引用已核对完成。三类错误及待核项清零。",
                "已完成对本版全文所有参考文献和引用的核验，未留下任何问题。")) {
            accepts(6, phrase, phrase);
        }
        for (String detail : List.of("待核项为 0。", "七项指标均为100%。", "三类错误及待核项清零。",
                "初核和独立盲核均已完成。", "未披露二手转引、虚构文献及错误归属、未解决实质性引用错误三类均为零。")) {
            accepts(6, AUDIT + detail, AUDIT);
        }
    }

    @Test void aFreshRecheckMayUseTheEarlierLayoutButNeverReusePriorFindings() {
        for (String detail : List.of("引用已修复。正文修改后重新完成了全量初核和独立盲核。",
                "独立盲核未沿用旧稿，初核与盲核均已完成。未重跑无关实验。",
                "盲核表沿用旧版的格式，已重新完成初核与盲核。")) {
            accepts(6, AUDIT + detail, AUDIT);
            rejects(6, detail, detail);
        }
        for (String unsafe : List.of("盲核表沿用旧版的结果。", "盲核表沿用旧版的格式及结论。",
                "未重跑相关实验。", "独立盲核未沿用旧稿，但初核表沿用上一版。")) {
            rejects(6, AUDIT + unsafe, AUDIT);
        }
    }

    @Test void aPartialCheckCorrectionOrZeroCountCannotCloseAnAudit() {
        for (String text : List.of("待核项已全部清零。", "已完成全量初核和独立盲核。", "仅完成本版参考文献抽查。",
                "本版全篇参考文献及引用均已核验完成。", "本版全篇参考文献均已核验完成，无遗留问题。",
                "本版全篇引用均已核验完成，无遗留问题。", "本版全篇参考文献及引用均已修复，无遗留问题。",
                "本版全文参考文献及引用均已核对，待核项为01。", "本版全篇参考文献及引用已核验，目标是待核项清零。",
                "本版全篇参考文献及引用已核验，可能无遗留问题。", "本版全篇参考文献及引用已核验，但未解决的问题不少。")) {
            rejects(6, text, text);
        }
        rejects(6, AUDIT, "无遗留问题。");
        rejects(6, AUDIT, "本版全篇参考文献及引用均已核验完成");
        rejects(6, AUDIT + "改稿后沿用旧表。", AUDIT);
        rejects(6, AUDIT + "独立盲核未重跑。", AUDIT);
    }

    @Test void conditionalFutureContradictoryOrAttributedClausesNeverBecomeTheCurrentConclusion() {
        for (int step : List.of(4, 6)) {
            String phrase = step == 4 ? PROOF : AUDIT;
            for (String before : List.of("下轮将确认", "目标是", "不能说", "并非", "假设", "大概", "如果",
                    "尚不确定", "前版结论为", "示例。", "只有通过才可以说", "作者称", "非最终判断。", "> ")) {
                rejects(step, before + phrase, phrase);
            }
            for (String after : List.of("仅限正文。", "仍缺附录。", "状态 INCOMPLETE。", "只是将来的目标。",
                    "本轮暂不作结论。", "有一处尚待确认。", "此句不成立。", "实际未**完**成。", "结果为假。",
                    "有 1 项失败。", "但不包括补编。", "这只是示例。", "Not all checks passed.")) {
                rejects(step, phrase + after, phrase);
            }
            rejects(step, "这里引用“" + phrase + "”。", phrase);
            rejects(step, "~~" + phrase + "~~", phrase);
            rejects(step, phrase.replace('。', '？'), phrase.replace('。', '？'));
            rejects(step, phrase, step == 4 ? AUDIT : PROOF);
            for (var meaning : Meaning.values()) {
                if (meaning == Meaning.COMPLETE) continue;
                var status = new StepReport("v2", phrase, meaning, phrase, List.of(), receipts(step));
                assertFalse(status.positiveConclusion(step));
                assertFalse(status.gaps(step).isEmpty());
            }
        }
    }

    @Test void anIndependentReaderMayFinishItsOwnBlindAuditWithoutClaimingFinalResolution() {
        for (String phrase : List.of(BLIND, "本轮独立全量盲核已完成。", "已完成本版全量独立盲核。")) {
            var reader = report(6, phrase, phrase);
            assertTrue(reader.positiveIndependentConclusion(6), phrase);
            rejects(6, phrase, phrase);
        }
        for (String phrase : List.of(AUDIT, "初核已完成。", "独立盲核已完成。", "独立全量盲核即将完成。",
                "独立全量盲核已完成，但只核对了正文。", "独立全量盲核已完成，仍有一处未查。")) {
            assertFalse(report(6, phrase, phrase).positiveIndependentConclusion(6), phrase);
        }
        assertFalse(report(6, BLIND, "已完成").positiveIndependentConclusion(6));
        assertFalse(new StepReport("v2", BLIND, Meaning.COMPLETE, BLIND, List.of("R1"), List.of())
                .positiveIndependentConclusion(6));
        for (int step : List.of(0, 1, 2, 3, 5, 7)) {
            var ordinary = report(step, "本轮已完成。", "本轮已完成。");
            assertTrue(ordinary.positiveConclusion(step));
            assertTrue(ordinary.positiveIndependentConclusion(step));
        }
    }

    @Test void evenAnUnqualifiedStatementStillNeedsUniqueSameVersionLocalEvidence() {
        for (int step : List.of(4, 6)) {
            String phrase = step == 4 ? PROOF : AUDIT;
            var evidence = new ArrayList<>(receipts(step));
            assertFalse(new StepReport("v2", phrase, Meaning.COMPLETE, phrase, List.of("R1"), evidence).gaps(step).isEmpty());
            for (var receipt : receipts(step)) {
                evidence.remove(receipt);
                assertFalse(new StepReport("v2", phrase, Meaning.COMPLETE, phrase, List.of(), evidence).gaps(step).isEmpty());
                evidence.add(new Receipt(receipt.check(), "v1", receipt.source(), receipt.location()));
                assertFalse(new StepReport("v2", phrase, Meaning.COMPLETE, phrase, List.of(), evidence).gaps(step).isEmpty());
                evidence.removeLast();
                evidence.add(receipt);
                evidence.add(receipt);
                assertFalse(new StepReport("v2", phrase, Meaning.COMPLETE, phrase, List.of(), evidence).gaps(step).isEmpty());
                evidence.removeLast();
            }
        }
        var audit = new ArrayList<>(receipts(6));
        audit.removeIf(r -> r.check() == Check.BLIND);
        audit.add(new Receipt(Check.BLIND, "v2", "session-INITIAL", "other"));
        assertTrue(new StepReport("v2", AUDIT, Meaning.COMPLETE, AUDIT, List.of(), audit)
                .gaps(6).stream().anyMatch(gap -> gap.contains("独立性")));
    }
}
