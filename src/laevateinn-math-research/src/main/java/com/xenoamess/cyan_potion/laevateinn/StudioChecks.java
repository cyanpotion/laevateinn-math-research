package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.bibliography.BibliographyIndex;
import com.xenoamess.cyan_potion.laevateinn.bibliography.BibliographyIndex.Location;
import com.xenoamess.cyan_potion.laevateinn.recovery.CollectionRecovery;
import com.xenoamess.cyan_potion.laevateinn.texcheck.TexPreflight;
import com.xenoamess.cyan_potion.laevateinn.toolcheck.ResearchTools;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/** Passive desktop diagnostics. Omit paths, private manuscript text, citation keys and raw exceptions. */
final class StudioChecks {
    private static final int MAX_LOCATIONS = 12;

    private StudioChecks() { }

    static String preflight(String latex) {
        if (latex == null || latex.isBlank()) return "排版预检\n尚无可检查的主稿源码。请先保存英文草稿。";
        return "排版预检  ·  当前版本的 main.tex\n" + TexPreflight.inspect(latex).summary();
    }

    static String citations(String latex) {
        if (latex == null || latex.isBlank()) return "引文盘点\n缺少主稿源码，未能定位引文。";
        BibliographyIndex.Report report;
        try {
            report = BibliographyIndex.scanText(latex);
        } catch (IOException failed) {
            return "引文盘点\n主稿索引未完成，请核对文本编码、稿件大小与条目数量。";
        }
        long requests = report.citations().stream().filter(BibliographyIndex.Citation::bibliographyOnly).count();
        var text = new StringBuilder("引文盘点  ·  当前版本的 main.tex\n")
                .append("正文引文键出现 ").append(report.citations().size() - requests)
                .append(" 次，单独列入书目的请求 ").append(requests)
                .append(" 次，文内书目条目 ").append(report.entries().size()).append(" 条。")
                .append("\n本次未读取外部 .bib、分章或原始文献，不能替代独立盲核。");
        if (report.citations().size() == requests) text.append("\n未识别到正文引文键，请核对稿件和引用格式。");
        if (report.entries().isEmpty()) text.append("\n主稿没有可识别的文内书目，须另行核对书目来源。");
        if (report.incomplete()) text.append("\n部分语法或文件引用未解析，以下统计可能不完整。");
        locations(text, "需人工检查", report.issues(), i -> position(i.location()) + "  " + i.reason());
        locations(text, "主稿内未找到定义的键", report.unresolved(), c -> position(c.keyAt()));
        locations(text, "键重复的条目", report.duplicates(), e -> position(e.location()));
        locations(text, "正文未引用的条目", report.uncited(), e -> position(e.location()));
        return text.toString();
    }

    private static String position(Location pos) {
        return "第 " + pos.line() + " 行第 " + pos.column() + " 列";
    }

    private static <T> void locations(StringBuilder text, String label, List<T> items, Function<T, String> display) {
        if (items.isEmpty()) return;
        text.append("\n\n").append(label).append("  ·  ").append(items.size()).append(" 处");
        for (T item : items.subList(0, Math.min(MAX_LOCATIONS, items.size()))) {
            text.append('\n').append(display.apply(item));
        }
        if (items.size() > MAX_LOCATIONS) text.append("\n仅列前 ").append(MAX_LOCATIONS).append(" 处。");
    }

    static String tools(Path collection) {
        var text = new StringBuilder("科研工具  ·  本机只读盘点\n仅查看文件和版本线索，未运行程序。");
        for (var finding : ResearchTools.discover(collection, null, Map.of(), Map.of())) {
            text.append('\n').append(finding.tool().label()).append("  ·  ");
            if (!finding.found()) {
                text.append("未发现");
                continue;
            }
            var candidate = finding.candidates().getFirst();
            text.append("已发现 ").append(finding.candidates().size()).append(" 项，未验证。")
                    .append(candidate.origin().label()).append("，");
            if (candidate.version().isBlank()) text.append("版本未知");
            else text.append(candidate.versionSource()).append(' ').append(candidate.version());
        }
        return text.append("\n\n尚未核对依赖与隔离条件，未进行本机形式化检查。").toString();
    }

    static String library(Path collection) {
        if (collection == null) return "论文集合自检\n尚未选择本机论文集合。";
        var report = CollectionRecovery.inspectPassive(collection);
        var text = new StringBuilder("论文集合  ·  只读自检\n已识别 ").append(report.recognized())
                .append(" 篇，已核对摘要相符的存档 ").append(report.intactEditions())
                .append(" 版。未执行命令或修改文件。");
        if (report.recognized() == 0) text.append("\n尚无已核实的论文清单。");
        if (!report.findings().isEmpty()) {
            var counts = new java.util.EnumMap<CollectionRecovery.Issue, Integer>(CollectionRecovery.Issue.class);
            for (var finding : report.findings()) counts.merge(finding.issue(), 1, Integer::sum);
            counts.forEach((issue, count) -> text.append('\n').append(count).append(" 处  ·  ").append(issue.advice()));
        }
        return text.append("\n本次未核对题卡绑定和完整 Git 历史。").toString();
    }
}
