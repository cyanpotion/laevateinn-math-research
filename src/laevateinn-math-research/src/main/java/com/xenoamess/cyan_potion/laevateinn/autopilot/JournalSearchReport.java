package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

/** A read-only comparison of terminal search metadata with the survey. Never fetch a model-proposed URL. */
final class JournalSearchReport {
    static final String FILE = "research/journal/search-sources.md";
    private static final List<String> POLICIES = List.of("AI研究", "AI写作", "AI披露", "AI署名", "AI代投",
            "名额", "冷却天数", "冷却适用", "触发条件", "费用");

    private JournalSearchReport() {}

    /** Labels have already passed the venue desk's public-label check. Findings are deliberately omitted. */
    static String render(int edition, LocalDate date, String archiveHash, List<Map<String, String>> routes,
                         int selected, List<String> searchSources) {
        return render(edition, date, archiveHash, routes, selected, searchSources, List.of(), false);
    }

    static String render(int edition, LocalDate date, String archiveHash, List<Map<String, String>> routes,
                         int selected, List<String> searchSources, List<List<Integer>> journals, boolean writingOnly) {
        var pages = new HashSet<String>();
        for (String address : searchSources) ResponsesClient.publicPage(address).ifPresent(pages::add);
        int matched = 0;
        var details = new StringBuilder();
        var followUp = new StringBuilder();
        for (var journal : journals) {
            for (int a : journal) for (int b : journal) {
                if (a >= b) continue;
                var first = routes.get(a);
                var second = routes.get(b);
                if (first.get("分区体系").equals(second.get("分区体系")) && first.get("学科").equals(second.get("学科"))
                        && first.get("分区版本").equals(second.get("分区版本")) && !first.get("分区").equals(second.get("分区")))
                    followUp.append("- 第 ").append(a + 1).append(" 条与第 ").append(b + 1)
                            .append(" 条的同刊分区记录不一致。请按同一体系、学科和版本核对两条分区来源。\n");
            }
        }
        for (int i = 0; i < routes.size(); i++) {
            var fields = routes.get(i);
            String label = "第 " + (i + 1) + " 条 · " + fields.get("期刊") + " · " + fields.get("路线");
            String purpose = writingOnly ? "（写作参考，未预留）" : "（本轮首投）";
            details.append("\n## ").append(label).append(i == selected ? purpose : "")
                    .append("\n\n| 核查项 | 选刊表登记页 | 本轮检索元数据 |\n| --- | --- | --- |\n");
            var missing = new ArrayList<String>();
            var invalid = new ArrayList<String>();
            var deferred = JournalStage.DEFERRED.stream().filter(key -> !fields.containsKey(key)).toList();
            if (!deferred.isEmpty()) followUp.append("- ").append(label).append("，待补项目有")
                    .append(String.join("、", deferred)).append("。投稿前请核对适用条件和来源。\n");
            for (String field : JournalStage.SOURCES) {
                String source = fields.getOrDefault(field, "");
                String address = source.split("\\|", 2)[0].strip();
                var page = ResponsesClient.publicPage(address);
                String state;
                if (source.isBlank()) {
                    state = "待补来源";
                } else if (page.isEmpty()) {
                    invalid.add(field);
                    state = "登记网址不可比对";
                } else if (pages.contains(page.get())) {
                    matched++;
                    state = "列出此页";
                } else {
                    missing.add(field);
                    state = pages.isEmpty() ? "无可用页面清单" : "未列出此页";
                }
                details.append("| ").append(field).append(" | ")
                        .append(page.map(value -> "`" + value + "`").orElse("未显示"))
                        .append(" | ").append(state).append(" |\n");
            }
            if (!invalid.isEmpty()) followUp.append("- ").append(label).append("，请核对并补充可公开访问的网址。涉及")
                    .append(String.join("、", invalid)).append("。\n");
            if (!missing.isEmpty()) followUp.append("- ").append(label).append("，请打开登记页核对原文和适用范围。涉及")
                    .append(String.join("、", missing)).append("。\n");
            var unknown = POLICIES.stream().filter(key ->
                    "未知".equals(fields.get(key)) || "未查明".equals(fields.get(key))).toList();
            if (!unknown.isEmpty()) followUp.append("- ").append(label).append("，仍未查明的项目有")
                    .append(String.join("、", unknown)).append("。请核对适用条款和检索范围。\n");
            if ("无法估计".equals(fields.get("本稿录用区间")))
                followUp.append("- ").append(label).append("，本稿录用概率无法估计。请核对同类论文和估计依据。\n");
        }
        int total = routes.size() * JournalStage.SOURCES.size();
        String metadata = searchSources.isEmpty() ? "本轮未回传检索来源网址。"
                : pages.isEmpty() ? "本轮回传的网址均不可用于公开页面比对。"
                : "本轮检索元数据共列出 " + pages.size() + " 个可比对页面。";
        return "# 选刊来源对照\n\n第 " + edition + " 版 · " + date
                + "\n\n对应选刊记录 `first-choice.json` 的 SHA-256 为 `" + archiveHash + "`。\n\n"
                + metadata + "共 " + total + " 栏，其中 " + matched + " 栏的网址在清单中，另有 " + (total - matched)
                + " 栏需补核。这里只统计网址匹配情况，多个栏目使用同一网址时逐栏计数。\n\n"
                + "网址比对保留公开文献参数和定位，隐藏私人查询。匹配仅表示本轮元数据列出了该页，不能证明条款、分区或估计属实。"
                + "未匹配也不能断定未检索。本表不改变首投计划。\n\n"
                + "## 后续核对清单\n\n"
                + (followUp.isEmpty() ? "各栏均能对上页面。仍须核对原文、日期和适用范围。\n" : followUp.toString())
                + details;
    }
}
