package com.xenoamess.cyan_potion.laevateinn.refdesk;

import static com.xenoamess.cyan_potion.laevateinn.ReportText.reportText;

import com.xenoamess.cyan_potion.laevateinn.bibliography.BibliographyIndex.Location;
import com.xenoamess.cyan_potion.laevateinn.bibliography.BibliographyIndex.Report;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Compare literal keys and occurrences only. Never echo keys, file names or scan diagnostics. */
final class ReferenceChanges {
    private static final int MAX_CHANGES = 12;

    private ReferenceChanges() {}

    private record Group(String key, String category) {}
    private record Site(Location at, String kind, int groupSize, int commandContext, int keyContext) {}
    private static final Comparator<Site> POSITION = Comparator.comparing((Site s) -> s.at.file())
            .thenComparingInt(s -> s.at.line()).thenComparingInt(s -> s.at.column()).thenComparing(Site::kind);

    private static Map<Group, List<Site>> index(Report report, String source, Map<String, Integer> contexts) {
        Map<Location, Integer> groupSizes = new HashMap<>();
        Map<Integer, Integer> lines = new HashMap<>();
        for (var citation : report.citations()) {
            if (citation.bibliographyOnly()) continue;
            groupSizes.merge(citation.commandAt(), 1, Integer::sum);
            lines.put(citation.commandAt().line(), 0);
            lines.put(citation.keyAt().line(), 0);
        }
        for (var entry : report.entries()) lines.put(entry.location().line(), 0);
        // Compare each relevant line once, even when many citations share it.
        // The identifiers are local to this pair of archives and convey no semantic equivalence.
        if (source != null && !lines.isEmpty()) {
            var text = source.lines().iterator();
            for (int n = 1; text.hasNext(); n++) {
                String line = text.next();
                if (n == 1 && line.startsWith("\ufeff")) line = line.substring(1);
                if (lines.containsKey(n)) lines.put(n, contexts.computeIfAbsent(line, k -> contexts.size() + 1));
            }
        }
        Map<Group, List<Site>> groups = new LinkedHashMap<>();
        for (var citation : report.citations()) {
            var group = new Group(citation.key(), citation.bibliographyOnly() ? "仅列入书目" : "正文引用");
            var at = citation.commandAt();
            groups.computeIfAbsent(group, k -> new ArrayList<>()).add(new Site(citation.keyAt(), citation.command(),
                    groupSizes.getOrDefault(at, 0), citation.bibliographyOnly() ? 0 : lines.get(at.line()),
                    citation.bibliographyOnly() ? 0 : lines.get(citation.keyAt().line())));
        }
        for (var entry : report.entries()) {
            var group = new Group(entry.key(), "书目定义");
            groups.computeIfAbsent(group, k -> new ArrayList<>()).add(new Site(entry.location(), entry.type(),
                    0, 0, lines.get(entry.location().line())));
        }
        // File selection order may differ across editions.
        for (var sites : groups.values()) sites.sort(POSITION);
        return groups;
    }

    static String report(Report previous, Report current) {
        return report(previous, current, null, null);
    }

    static String report(Report previous, Report current, String oldSource, String newSource) {
        if (current == null) return reportText("版本对照  ·  缺少本版索引，无法比较。");
        if (previous == null) return reportText("版本对照  ·  没有可供比较的前版索引。");
        var out = new StringBuilder(reportText("版本对照  ·  前版 → 本版"));
        if (previous.incomplete() || current.incomplete()) {
            out.append(reportText("\n未解析项 ")).append(previous.issues().size()).append(" → ").append(current.issues().size())
                    .append(reportText("。只列已识别部分，无法判定实际增删。"));
        }
        out.append(reportText("\n缺少定义的引用或列入请求 ")).append(previous.unresolved().size()).append(" → ")
                .append(current.unresolved().size()).append(reportText(" 处，重复定义涉及的条目 "))
                .append(previous.duplicates().size()).append(" → ").append(current.duplicates().size()).append(reportText(" 条。"));
        if (!previous.sha256().equals(current.sha256())) out.append(reportText("\n所选文件或文件内容有变。"));
        out.append(reportText("\n索引无法判断论断、书目信息或证据是否仍然相符。"));

        Map<String, Integer> contexts = new HashMap<>();
        var before = index(previous, oldSource, contexts);
        var after = index(current, newSource, contexts);
        // Compare only recurring keys with unchanged multiplicity. A new or removed
        // occurrence alone does not establish a change in the relative order.
        if (!order(before, after).equals(order(after, before))) {
            out.append(reportText("\n正文引用顺序有变，请重新核对每处引用对应的证据。"));
        }
        before.keySet().forEach(group -> after.putIfAbsent(group, List.of()));
        Map<String, Integer> keys = new HashMap<>();
        Map<String, Integer> files = new HashMap<>();
        int changes = 0;
        for (var row : after.entrySet()) {
            Group group = row.getKey();
            var old = before.getOrDefault(group, List.of());
            var now = row.getValue();
            if (old.equals(now) || ++changes > MAX_CHANGES) continue;
            if (changes == 1) out.append(reportText("\n键号仅用于本次对照。每项列出次数和首处差异。"));
            int id = keys.computeIfAbsent(group.key, k -> keys.size() + 1);
            int i = 0;
            while (i < Math.min(old.size(), now.size()) && old.get(i).equals(now.get(i))) i++;
            out.append(reportText("\n键 ")).append(id).append(" · ").append(group.category).append(" ")
                    .append(old.size()).append(" → ").append(now.size()).append(reportText(" 次　"))
                    .append(position(old, i, files)).append(" → ").append(position(now, i, files));
            if (i >= Math.min(old.size(), now.size())) continue;
            var prior = old.get(i);
            var latest = now.get(i);
            if (!prior.kind.equals(latest.kind)) out.append(reportText("（命令或条目类型不同）"));
            if (prior.groupSize != latest.groupSize) {
                out.append(reportText("（同一命令内的引文数 ")).append(prior.groupSize).append(" → ").append(latest.groupSize)
                        .append(reportText("，请分条重核）"));
            } else if (prior.commandContext != latest.commandContext) {
                out.append(reportText("（引用命令所在行有变，请按主张重核）"));
            } else if (prior.keyContext != latest.keyContext) {
                out.append(group.category.equals("书目定义")
                        ? reportText("（书目定义所在行有变，请重新核对来源）") : reportText("（引文键所在行有变，请按主张重核）"));
            }
        }
        if (changes == 0) out.append(reportText("\n已识别的键、次数、位置及类型未见变化。"));
        if (changes > MAX_CHANGES) out.append(reportText("\n另有 ")).append(changes - MAX_CHANGES).append(reportText(" 项差异未列出。"));
        return out.toString();
    }

    private static List<String> order(Map<Group, List<Site>> groups, Map<Group, List<Site>> other) {
        return groups.entrySet().stream().filter(row -> row.getKey().category.equals("正文引用")
                        && row.getValue().size() == other.getOrDefault(row.getKey(), List.of()).size())
                .flatMap(row -> row.getValue().stream().map(site -> Map.entry(site, row.getKey().key)))
                .sorted(Map.Entry.comparingByKey(POSITION))
                .map(Map.Entry::getValue).toList();
    }

    private static String position(List<Site> sites, int index, Map<String, Integer> files) {
        if (index == sites.size()) return "—";
        Location at = sites.get(index).at;
        int file = files.computeIfAbsent(at.file(), k -> files.size() + 1);
        return reportText("文件") + file + reportText(" 第") + at.line() + reportText("行第") + at.column() + reportText("列");
    }
}
