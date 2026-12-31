package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.List;

/** The coordinator evaluates the content. The application verifies the artifacts separately. */
record CoordinatorDecision(String key, String requirement) {
    static List<CoordinatorDecision> forStage(Stage stage) {
        if (stage instanceof OpeningStage) return List.of(
                new CoordinatorDecision("novelty", "已实际检索，逐项核对找到的前作原文，检索范围内未发现核心问题被覆盖"),
                new CoordinatorDecision("argument", "初稿确实解答本题，主要结论论证完整，没有把占位或猜想当成证明"),
                new CoordinatorDecision("citations", "书目与引用相符且足以支持本版相关主张"));
        if (stage instanceof JournalStage) return List.of(
                new CoordinatorDecision("policy", "已核查稿型和实际 AI 用途的政策，注明政策缺项及投稿前须核对的义务"),
                new CoordinatorDecision("cost", "费用结论有据或明确标为未知，未将费用未明的路线用于预留"),
                new CoordinatorDecision("fit", "至少一条写作建议有适配依据，已区分写作参考与可预留路线，无依据时不估算录用率"));
        if (stage instanceof OptimizeStage) return List.of(
                new CoordinatorDecision("argument", "正文完整，论证与结论成立，本版可以采纳"),
                new CoordinatorDecision("impact", "改动效果或同版复核有据，已按本版和同刊同路线的个案证据核实估计的采用、沿用或撤回及风险"),
                new CoordinatorDecision("stopping", "已达到同刊目标，或核对后确无可执行的实质改进，符合所选收束理由"));
        if (stage instanceof LessonsStage) return List.of(
                new CoordinatorDecision("evidence", "经验与本版原文或已核实的修订对照相符，没有编造经历"),
                new CoordinatorDecision("scope", "适用边界准确，已区分猜想、已证结论和未验证事项"),
                new CoordinatorDecision("nextAction", "已给出下一篇可执行的检查办法，本稿没有被延后的遗留问题，未泄露稿件或私人信息"));
        return List.of();
    }

    static String instruction(Stage stage) {
        var checks = forStage(stage);
        if (checks.isEmpty()) return "";
        var text = new StringBuilder("""

                提交前，结合本版实物、上轮意见和实际核查结果逐项作出判断，核对 summary 与交付物是否一致。
                报告 COMPLETE 时，在上述业务字段之外另加 data.selfCheck 对象。每项填 JSON 布尔值。
                只有当前已经核实的事项才填 true。未通过或不确定的填 false，说明具体缺口和下一步，填入 gaps，改报 INCOMPLETE。
                """);
        for (var check : checks) text.append(check.key).append(" — ").append(check.requirement).append("。\n");
        return text.toString();
    }

    static List<String> assess(List<CoordinatorDecision> checks, JsonNode answer, boolean progress) throws StageReply.Invalid {
        if (answer == null || !answer.isObject())
            throw new StageReply.Invalid("请在 data.selfCheck 中按本步要求逐项填写判断，无法确认时说明缺口并改报 INCOMPLETE。");
        var gaps = new ArrayList<String>();
        for (var check : checks) {
            var verdict = answer.path(check.key);
            if (!verdict.isBoolean()) throw new StageReply.Invalid("data.selfCheck." + check.key
                    + " 须填 JSON 布尔值，请核对以下要求。" + check.requirement + "。");
            if (progress && check.key.equals("stopping")) {
                if (verdict.booleanValue()) gaps.add("继续优化时不能同时确认收束，请核对本轮目标。");
            } else if (!verdict.booleanValue()) gaps.add("模型未确认以下事项。" + check.requirement + "。");
        }
        return List.copyOf(gaps);
    }
}
