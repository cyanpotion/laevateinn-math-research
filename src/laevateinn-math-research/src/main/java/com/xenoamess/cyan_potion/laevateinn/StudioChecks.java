package com.xenoamess.cyan_potion.laevateinn;

import static com.xenoamess.cyan_potion.laevateinn.ReportText.reportText;

import com.xenoamess.cyan_potion.laevateinn.bibliography.BibliographyIndex;
import com.xenoamess.cyan_potion.laevateinn.bibliography.BibliographyIndex.Citation;
import com.xenoamess.cyan_potion.laevateinn.bibliography.BibliographyIndex.Entry;
import com.xenoamess.cyan_potion.laevateinn.bibliography.BibliographyIndex.Location;
import com.xenoamess.cyan_potion.laevateinn.recovery.CollectionRecovery;
import com.xenoamess.cyan_potion.laevateinn.recovery.CollectionRecovery.Issue;
import com.xenoamess.cyan_potion.laevateinn.texcheck.TexPreflight;
import com.xenoamess.cyan_potion.laevateinn.toolcheck.ResearchTools;

import java.io.IOException;
import java.nio.file.Path;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Passive desktop diagnostics. Omit paths, private manuscript text, citation keys and raw exceptions. */
final class StudioChecks {
    private static final int MAX_LOCATIONS = 12;
    // These markers describe the selected archive, regardless of any later desk edits.
    private static final String NOTES = "% Research notes. The accompanying PDF is a plain-text preview without TeX compilation.";
    private static final String PDF_ONLY = "% Read-only PDF import. No manuscript source was provided.";
    private static final String IMPORT_NOTICE = "本版只导入了 PDF，main.tex 仅含导入说明。缺少原稿源码，未解析 PDF 正文。";

    private StudioChecks() { }

    static String preflight(String latex) {
        if (latex == null || latex.isBlank()) return reportText("排版预检\n尚无可检查的主稿源码。请先保存英文草稿。");
        if (latex.strip().equals(PDF_ONLY)) return reportText("排版预检\n") + reportText(IMPORT_NOTICE);
        var report = TexPreflight.inspect(latex);
        var heading = new StringBuilder(reportText("排版预检")).append(scope(latex))
                .append(reportText("未加载分章、插图或外部书目。书目路径检查无法确认文件存在。\n"));
        if (report.issues().stream().anyMatch(i -> i.kind() == TexPreflight.Kind.MISSING_FILE))
            heading.append(reportText("附件未列入本次检查时也会提示缺失，请核对完整工程及其编译记录。\n"));
        var groups = new LinkedHashMap<String, Integer>();
        for (var issue : report.issues()) {
            String group = switch (issue.kind()) {
                case STRUCTURE -> reportText("正文结构与公式");
                case DUPLICATE_LABEL, UNKNOWN_LABEL -> reportText("标签与交叉引用");
                case INVALID_PATH, MISSING_FILE, INCLUDE_CYCLE -> reportText("分章、插图或路径");
                case EXTERNAL_ACTION -> reportText("外部操作风险");
                case UNSUPPORTED -> reportText("需人工解析");
                case LIMIT -> null;
            };
            if (group == null) heading.append(reportText("本次预检未完成。已达到检查上限，以下仅统计已检查的部分。\n"));
            else groups.merge(group, 1, Integer::sum);
        }
        groups.forEach((group, count) -> heading.append(group).append("  ·  ").append(count).append(reportText(" 处\n")));
        return heading.append(report.summary()).toString();
    }

    private static String scope(String latex) {
        String note = latex.startsWith(NOTES)
                ? reportText("本版标为笔记导出。已转义的公式和命令按纯文本保留，行号对应导出的源码。\n") : "";
        return reportText("  ·  所选存档的 main.tex\n") + note
                + reportText("检查范围限于这份源码，未读取 PDF 或「TeX 原稿」中另存的手写源码。\n");
    }

    static String citations(String latex) {
        if (latex == null || latex.isBlank()) return reportText("引文盘点\n缺少主稿源码，未能定位引文。");
        if (latex.strip().equals(PDF_ONLY)) return reportText("引文盘点\n") + reportText(IMPORT_NOTICE);
        String heading = reportText("引文盘点") + scope(latex);
        BibliographyIndex.Report report;
        try {
            report = BibliographyIndex.scanText(latex);
        } catch (IOException failed) {
            return heading + reportText("主稿索引未完成，请核对文本编码、稿件大小与条目数量。");
        }
        long requests = report.citations().stream().filter(BibliographyIndex.Citation::bibliographyOnly).count();
        if (latex.startsWith(NOTES) && report.citations().isEmpty() && report.entries().isEmpty()
                && report.issues().isEmpty()) {
            return heading + reportText("未识别到引文命令或文内书目。笔记中的文字引用仍需人工核对。")
                    + reportText("\n未读取外部 .bib、分章或原始文献，不能替代独立盲核。");
        }
        var text = new StringBuilder(heading);
        if (report.incomplete()) text.append(reportText("部分语法或文件引用未解析，以下统计可能不完整。\n"));
        text.append(reportText("只数主稿中直接写出的键，遇到正文结束标记即停止。未展开宏或判断条件分支。\n"))
                .append(reportText("动态生成的键和自定义命令可能漏计，未调用的宏或未采用的分支中的引文可能多计。\n"))
                .append(reportText("正文引文键出现 ")).append(report.citations().size() - requests)
                .append(reportText(" 次，单独列入书目的请求 ")).append(requests)
                .append(reportText(" 次，文内书目条目 ")).append(report.entries().size()).append(reportText(" 条。"))
                .append(reportText("\n本次未读取外部 .bib、分章或原始文献。键匹配不能证明文献支持对应论断，也不能替代独立盲核。"));
        if (report.citations().stream().anyMatch(c -> c.bibliographyOnly() && c.key().equals("*")))
            text.append(reportText("\n列入全部书目的请求按一次计，不计入正文引文。"));
        if (report.citations().size() == requests) text.append(reportText("\n未识别到正文引文键，请核对稿件和引用格式。"));
        if (report.entries().isEmpty()) text.append(reportText("\n主稿没有可识别的文内书目，须另行核对书目来源。"));
        citationMatches(text, report);
        locations(text, reportText("需人工检查"), report.issues(), i -> position(i.location()) + "  " + i.reason());
        locations(text, reportText("主稿内未找到定义的键"), report.unresolved(), c ->
                (c.bibliographyOnly() ? reportText("单列书目请求  ") : reportText("正文  ")) + position(c.keyAt()));
        locations(text, reportText("键重复的条目"), report.duplicates(), e -> position(e.location()));
        locations(text, reportText("主稿中未匹配正文引文键的条目"), report.uncited(), e -> position(e.location()));
        return text.toString();
    }

    // A literal key match locates a definition. It says nothing about whether the source supports the claim.
    private static void citationMatches(StringBuilder text, BibliographyIndex.Report report) {
        var body = report.citations().stream().filter(c -> !c.bibliographyOnly()).toList();
        if (body.isEmpty()) return;
        var definitions = report.entries().stream().collect(Collectors.groupingBy(Entry::key));
        var matched = body.stream().filter(c -> definitions.containsKey(c.key())).toList();
        long ambiguous = matched.stream().filter(c -> definitions.get(c.key()).size() > 1).count();
        text.append(reportText("\n正文引文键共 ")).append(body.stream().map(Citation::key).distinct().count())
                .append(reportText(" 种。按出现位置计，唯一对应 ")).append(matched.size() - ambiguous)
                .append(reportText(" 处，定义重名 ")).append(ambiguous).append(reportText(" 处，未找到定义 "))
                .append(body.size() - matched.size()).append(reportText(" 处。"));
        locations(text, reportText("正文引文与文内书目位置"), matched, c -> {
            var entries = definitions.get(c.key());
            String target = entries.size() == 1 ? position(entries.getFirst().location())
                    : reportText("同键 ") + entries.size() + reportText(" 条，首处在") + position(entries.getFirst().location());
            return position(c.keyAt()) + " → " + target;
        });
    }

    private static String position(Location pos) {
        return ReportText.format("citations.position", "第 " + pos.line() + " 行第 " + pos.column() + " 列",
                "line", pos.line(), "column", pos.column());
    }

    private static <T> void locations(StringBuilder text, String label, List<T> items, Function<T, String> display) {
        if (items.isEmpty()) return;
        text.append("\n\n").append(label).append("  ·  ").append(items.size()).append(reportText(" 处"));
        for (T item : items.subList(0, Math.min(MAX_LOCATIONS, items.size()))) {
            text.append('\n').append(display.apply(item));
        }
        if (items.size() > MAX_LOCATIONS) text.append(reportText("\n仅列前 ")).append(MAX_LOCATIONS).append(reportText(" 处。"));
    }

    static String tools(Path collection) {
        var text = new StringBuilder(reportText("科研工具  ·  本机只读盘点\n仅查看文件和版本线索，未运行程序。"));
        for (var finding : ResearchTools.discover(collection, null, Map.of(), Map.of())) {
            text.append('\n').append(finding.tool().label()).append("  ·  ");
            if (!finding.found()) {
                text.append(reportText("未发现"));
                continue;
            }
            var candidate = finding.candidates().getFirst();
            text.append(reportText("已发现 ")).append(finding.candidates().size()).append(reportText(" 项，未验证。"))
                    .append(reportText(candidate.origin().label())).append(reportText("，"));
            if (candidate.version().isBlank()) text.append(reportText("版本未知"));
            else text.append(reportText(candidate.versionSource())).append(' ').append(candidate.version());
        }
        return text.append(reportText("\n\n仅盘点工具文件，未核实依赖，未进行本机形式化检查。"))
                .append(reportText("受限证明草案可用可信工具链原生检查。重放时记录实际隔离方式。")).toString();
    }

    static String library(Path collection) {
        if (collection == null) return reportText("论文集合自检\n尚未选择本机论文集合。");
        var report = CollectionRecovery.inspectPassive(collection);
        var text = new StringBuilder(reportText("论文集合  ·  只读自检\n已识别 ")).append(report.recognized())
                .append(reportText(" 篇，已核对摘要相符的存档 ")).append(report.intactEditions())
                .append(reportText(" 版。未执行命令或修改文件。"));
        if (report.recognized() == 0) text.append(reportText("\n尚无已核实的论文清单。"));
        if (!report.findings().isEmpty()) {
            var counts = new EnumMap<Issue, Map<String, Integer>>(Issue.class);
            for (var finding : report.findings()) {
                counts.computeIfAbsent(finding.issue(), _ -> new LinkedHashMap<>())
                        .merge(recoveryPart(finding), 1, Integer::sum);
            }
            counts.forEach((issue, parts) -> parts.forEach((part, count) ->
                    text.append('\n').append(count).append(reportText(" 处  ·  ")).append(part).append(reportText(issue.advice()))));
        }
        return text.append(reportText("\n本次未核对题卡绑定和完整 Git 历史。")).toString();
    }

    // The source and PDF can have opposite recovery directions. Show only fixed labels.
    private static String recoveryPart(CollectionRecovery.Finding finding) {
        return switch (finding.issue()) {
            case MISSING_EDITION, ALTERED_EDITION, WORKING_COPY, MATCHING_ARCHIVE, MATCHING_WORKING -> {
                String location = finding.location();
                if (location.endsWith("/main.tex")) yield reportText("源码  ·  ");
                if (location.endsWith("/main.pdf")) yield "PDF  ·  ";
                if (location.endsWith("/build.json")) yield reportText("构建记录  ·  ");
                yield "";
            }
            default -> "";
        };
    }
}
