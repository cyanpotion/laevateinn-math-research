package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.xenoamess.cyan_potion.laevateinn.orchestration.OutboundMaterial;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;

import java.io.IOException;
import java.util.HashMap;

/** Anonymous observations from the frozen run and the same proof packet available to the reviewer. */
final class ReviewEffort {
    private ReviewEffort() {}

    static String describe(Stage.Context context, ProofStage.ReviewMaterial proof) throws IOException {
        var run = context.run();
        if (run.pending() != null && !run.pending().revision().equals(context.revision())
                || proof != null && (proof.edition() != context.edition()
                || !context.revision().equals(proof.revision()) || run.skipped().contains(4))) {
            throw new IOException("研究过程记录与本版审稿材料不符。");
        }

        // Use the settlement rule from ResearchRun.total(). Never expose earlier reviews or their outcomes.
        int[] rounds = new int[5];
        int interrupted = 0, quarantined = 0, changes = 0, sameEdition = 0, currentProof = 0;
        for (var event : run.history().reversed()) {
            if (event.action() == ResearchRun.Action.DERIVE) break;
            if (event.step() < 1 || event.step() > 4) continue;
            if (event.report() == null && event.action() != ResearchRun.Action.INTERRUPT) continue;
            rounds[event.step()]++;
            if (event.action() == ResearchRun.Action.INTERRUPT) interrupted++;
            if (event.action() == ResearchRun.Action.QUARANTINE) quarantined++;
            if (event.attempt() == null) continue;
            if (event.step() == 4 && context.revision().equals(event.attempt().revision())) currentProof++;
            if (event.step() == 3 && recordedComparison(event)) {
                if (event.attempt().revision().equals(event.report().revision())) sameEdition++;
                else changes++;
            }
        }

        var text = new StringBuilder("研究效率参考 · 本目标第 1–4 步的本机记录\n");
        if (rounds[1] + rounds[2] + rounds[3] + rounds[4] == 0) {
            text.append("缺少已结算轮次记录，无法据此判断投入。");
        } else {
            text.append("已结算的工作流轮次（每轮可有多次请求）")
                    .append("　开题 ").append(rounds[1]).append("，选刊 ").append(rounds[2])
                    .append("，优化 ").append(rounds[3]).append("，形式化 ").append(rounds[4])
                    .append("（本版 ").append(currentProof).append("）。其中受理后中断 ").append(interrupted)
                    .append(" 轮，提案被隔离 ").append(quarantined).append(" 轮。");
            if (changes + sameEdition > 0) {
                text.append("\n优化对照与构建回执齐全的轮次中，改版 ").append(changes)
                        .append(" 轮，同版核对 ").append(sameEdition).append(" 轮。");
            } else if (rounds[3] > 0) {
                text.append("\n缺少可配对的优化对照和构建回执，改版次数未知。");
            }
        }
        if (proof == null) {
            text.append("\n未附本版可核对的证明材料，复用情况和本机核验耗时未知。");
        } else {
            text.append('\n').append(locations(proof)).append('\n').append(timing(proof));
        }
        text.append("\n这些记录不能确定总工时、实际费用、并发收益或节省的成本。轮数、改版数、目标数和耗时不能直接换算成效率分。");
        String result = text.toString();
        OutboundMaterial.check(result, true);
        return result;
    }

    private static boolean recordedComparison(ResearchRun.Event event) {
        if (event.action() != ResearchRun.Action.PASS && event.action() != ResearchRun.Action.RETRY) return false;
        var report = event.report();
        if (report == null) return false;
        StepReport.Receipt comparison = null, build = null;
        for (var receipt : report.receipts()) {
            if (!report.revision().equals(receipt.revision())) return false;
            if (receipt.check() == StepReport.Check.REVISIONS) {
                if (comparison != null) return false;
                comparison = receipt;
            } else if (receipt.check() == StepReport.Check.BUILD) {
                if (build != null) return false;
                build = receipt;
            }
        }
        return comparison != null && build != null && comparison.source().equals(build.source());
    }

    // An annotated line can be shared even if every proof was developed independently.
    private static String locations(ProofStage.ReviewMaterial proof) {
        String unknown = "缺少完整的本版论证定位记录，无法统计复用线索。";
        if (proof.locations() == null) return unknown;
        try {
            var entries = ProofStageInventory.JSON.readTree(proof.locations());
            if (!entries.isArray() || entries.isEmpty() || entries.size() != proof.targets()) return unknown;
            var lines = new HashMap<Long, Integer>();
            int located = 0, shared = 0;
            for (var entry : entries) {
                var line = entry.path("evidenceLine");
                if (!line.isIntegralNumber() || !line.canConvertToLong() || line.longValue() < 1) continue;
                located++;
                if (lines.merge(line.longValue(), 1, Integer::sum) == 2) shared++;
            }
            if (located == 0) return unknown;
            return "claims.json 中 " + proof.targets() + " 项目标有 " + located + " 项标注论证起始行，"
                    + shared + " 处起始行对应多个目标。共用位置只是复用线索，实际复用须对读正文与 Solution.lean。";
        } catch (IOException invalid) {
            return unknown;
        }
    }

    // ProofExecution has already validated this packet. Count the journal once, not once per tool.
    private static String timing(ProofStage.ReviewMaterial proof) {
        String unknown = "缺少完整的本版原生命令计时，核验耗时未知。";
        if (proof.execution() == null) return unknown;
        try {
            var execution = ProofStageInventory.JSON.readTree(proof.execution());
            var commands = execution.at("/nativeAudit/commands");
            if (!"native".equals(execution.path("mode").textValue()) || !commands.isArray() || commands.isEmpty())
                return unknown;
            long total = 0;
            for (var command : commands) {
                var elapsed = command.path("elapsedMillis");
                if (!elapsed.isIntegralNumber() || !elapsed.canConvertToLong() || elapsed.longValue() < 0) return unknown;
                total = Math.addExact(total, elapsed.longValue());
            }
            return "execution.json 的 nativeAudit.commands 记录本版一次核验的 " + commands.size()
                    + " 条命令，耗时合计 " + total + " 毫秒。仅计该次命令，未统计全部试编和重跑。";
        } catch (IOException | ArithmeticException invalid) {
            return unknown;
        }
    }
}
