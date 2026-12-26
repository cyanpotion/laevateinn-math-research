package com.xenoamess.cyan_potion.laevateinn.refdesk;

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
    private record Site(Location at, String kind) {}
    private static final Comparator<Site> POSITION = Comparator.comparing((Site s) -> s.at.file())
            .thenComparingInt(s -> s.at.line()).thenComparingInt(s -> s.at.column()).thenComparing(Site::kind);

    private static Map<Group, List<Site>> index(Report report) {
        Map<Group, List<Site>> groups = new LinkedHashMap<>();
        for (var citation : report.citations()) {
            var group = new Group(citation.key(), citation.bibliographyOnly() ? "仅列入书目" : "正文引用");
            groups.computeIfAbsent(group, k -> new ArrayList<>()).add(new Site(citation.keyAt(), citation.command()));
        }
        for (var entry : report.entries()) {
            var group = new Group(entry.key(), "书目定义");
            groups.computeIfAbsent(group, k -> new ArrayList<>()).add(new Site(entry.location(), entry.type()));
        }
        // File selection order may differ across editions.
        for (var sites : groups.values()) sites.sort(POSITION);
        return groups;
    }

    static String report(Report previous, Report current) {
        if (current == null) return "版本对照  ·  缺少本版索引，无法比较。";
        if (previous == null) return "版本对照  ·  没有可供比较的前版索引。";
        var out = new StringBuilder("版本对照  ·  前版 → 本版");
        if (previous.incomplete() || current.incomplete()) {
            out.append("\n未解析项 ").append(previous.issues().size()).append(" → ").append(current.issues().size())
                    .append("。只列已识别部分，无法判定实际增删。");
        }
        out.append("\n缺少定义的引用或列入请求 ").append(previous.unresolved().size()).append(" → ")
                .append(current.unresolved().size()).append(" 处，重复定义涉及的条目 ")
                .append(previous.duplicates().size()).append(" → ").append(current.duplicates().size()).append(" 条。");
        if (!previous.sha256().equals(current.sha256())) out.append("\n所选文件或文件内容有变。");
        out.append("\n索引无法判断论断、书目信息或证据是否仍然相符。");

        var before = index(previous);
        var after = index(current);
        // Compare only recurring keys with unchanged multiplicity. A new or removed
        // occurrence alone does not establish a change in the relative order.
        if (!order(before, after).equals(order(after, before))) {
            out.append("\n正文引用顺序有变，请重新核对每处引用对应的证据。");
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
            if (changes == 1) out.append("\n键号仅用于本次对照。每项列出次数和首处差异。");
            int id = keys.computeIfAbsent(group.key, k -> keys.size() + 1);
            int i = 0;
            while (i < Math.min(old.size(), now.size()) && old.get(i).equals(now.get(i))) i++;
            out.append("\n键 ").append(id).append(" · ").append(group.category).append(" ")
                    .append(old.size()).append(" → ").append(now.size()).append(" 次　")
                    .append(position(old, i, files)).append(" → ").append(position(now, i, files));
            if (i < Math.min(old.size(), now.size()) && !old.get(i).kind.equals(now.get(i).kind)) {
                out.append("（命令或条目类型不同）");
            }
        }
        if (changes == 0) out.append("\n已识别的键、次数、位置及类型未见变化。");
        if (changes > MAX_CHANGES) out.append("\n另有 ").append(changes - MAX_CHANGES).append(" 项差异未列出。");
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
        return "文件" + file + " 第" + at.line() + "行第" + at.column() + "列";
    }
}
