package com.xenoamess.cyan_potion.laevateinn.texdesk;

import static com.xenoamess.cyan_potion.laevateinn.ReportText.reportText;

import com.xenoamess.cyan_potion.laevateinn.bibliography.BibliographyIndex;
import com.xenoamess.cyan_potion.laevateinn.texcheck.TexPreflight;
import com.xenoamess.cyan_potion.laevateinn.texcheck.TexPreflight.Kind;

import java.io.IOException;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Diagnostics for a handwritten attachment, separate from the shelf's generated main.tex. */
final class TexReview {
    private TexReview() { }

    // Report the extent, not a count of modified lines. Internal lines can be unchanged.
    static String changes(String previous, String current) {
        long first = 0, left = previous.lines().count(), right = current.lines().count();
        var old = previous.lines().iterator();
        var next = current.lines().iterator();
        while (old.hasNext() && next.hasNext() && old.next().equals(next.next())) first++;
        // Align the ends after an insertion or deletion. Keep only the last run of equal lines.
        long remaining = Math.min(left, right) - first;
        if (remaining > 0) {
            old = previous.lines().skip(left - remaining).iterator();
            next = current.lines().skip(right - remaining).iterator();
            long suffix = 0;
            while (old.hasNext() && next.hasNext()) suffix = old.next().equals(next.next()) ? suffix + 1 : 0;
            left -= suffix;
            right -= suffix;
        }
        if (first == left && first == right) return reportText("与上一份逐行相同，仅换行方式或末尾换行不同。");
        String difference;
        if (first == left) difference = reportText("本份新增") + range(first, right);
        else if (first == right) difference = reportText("本份删除了上一份的") + range(first, left);
        else difference = reportText("首尾差异范围为上一份") + range(first, left) + reportText("、本份") + range(first, right)
                + reportText("，范围内可能有未改行");
        return difference + reportText("。如改动结论、证明或引文，请复查相应证据。");
    }

    private static String range(long first, long end) {
        return reportText("第 ") + (first + 1) + (first + 1 == end ? "" : reportText(" 至 ") + end) + reportText(" 行");
    }

    // Never include unsaved keys, labels, issue messages or source text in a report.
    static String compare(String saved, String working) {
        var previous = TexPreflight.inspect(saved);
        var current = TexPreflight.inspect(working);
        String labels = reportText("图表、公式等交叉引用预检（归档 → 工作稿）\n引用未定义标签 ")
                + count(previous, Kind.UNKNOWN_LABEL) + " → " + count(current, Kind.UNKNOWN_LABEL)
                + reportText("  ·  重复标签 ") + count(previous, Kind.DUPLICATE_LABEL) + " → " + count(current, Kind.DUPLICATE_LABEL)
                + reportText("。数量相同也要核对标签及其指向。");
        try {
            var oldIndex = BibliographyIndex.scanText(saved);
            var newIndex = BibliographyIndex.scanText(working);
            var oldKeys = bodyKeys(oldIndex);
            var newKeys = bodyKeys(newIndex);
            long shared = oldKeys.stream().filter(newKeys::contains).count();
            boolean incomplete = oldIndex.incomplete() || newIndex.incomplete()
                    || previous.issues().stream().anyMatch(i -> partial(i.kind()))
                    || current.issues().stream().anyMatch(i -> partial(i.kind()));
            return reportText("正文引文键去重后，仅工作稿有 ") + (newKeys.size() - shared) + reportText(" 个，仅归档有 ")
                    + (oldKeys.size() - shared) + reportText(" 个。\n") + labels
                    + (incomplete ? reportText("\n部分语法或依赖未核对，统计可能不完整。") : "");
        } catch (IOException unavailable) {
            return reportText("正文引文键未能对比，请手工核对。\n") + labels;
        }
    }

    private static Set<String> bodyKeys(BibliographyIndex.Report report) {
        return report.citations().stream().filter(c -> !c.bibliographyOnly())
                .map(BibliographyIndex.Citation::key).collect(Collectors.toSet());
    }

    private static long count(TexPreflight.Report report, Kind kind) {
        return report.issues().stream().filter(issue -> issue.kind() == kind).count();
    }

    private static boolean partial(Kind kind) {
        return kind != Kind.DUPLICATE_LABEL && kind != Kind.UNKNOWN_LABEL;
    }

    // Only counts and physical positions are eligible for the optional discussion preview.
    static String citations(String source) {
        BibliographyIndex.Report index;
        try {
            index = BibliographyIndex.scanText(source);
        } catch (IOException unavailable) {
            return reportText("手写稿引文盘点未完成，请检查编码或分段核对条目。");
        }
        long requests = index.citations().stream().filter(BibliographyIndex.Citation::bibliographyOnly).count();
        var text = new StringBuilder(reportText("手写稿引文盘点 · 正文引文键出现 ")).append(index.citations().size() - requests)
                .append(reportText(" 次，仅列入书目的请求 ")).append(requests).append(reportText(" 次，文内书目 ")).append(index.entries().size())
                .append(reportText(" 条。仅比对本文件，未读取外部书目或原始文献。"));
        if (index.incomplete()) text.append(reportText("\n部分语法或依赖未解析，统计可能不完整。"));
        locations(text, reportText("待人工检查"), index.issues(), BibliographyIndex.Issue::location);
        locations(text, reportText("本文件内未找到定义的引文键"), index.unresolved(), BibliographyIndex.Citation::keyAt);
        locations(text, reportText("键重复的书目条目"), index.duplicates(), BibliographyIndex.Entry::location);
        locations(text, reportText("正文未引用的书目条目"), index.uncited(), BibliographyIndex.Entry::location);
        return text.toString();
    }

    private static <T> void locations(StringBuilder text, String label, List<T> items,
                                      Function<T, BibliographyIndex.Location> position) {
        if (items.isEmpty()) return;
        text.append('\n').append(label).append("共 ").append(items.size()).append(" 处，首处在第 ")
                .append(position.apply(items.getFirst()).line()).append(" 行。");
    }
}
