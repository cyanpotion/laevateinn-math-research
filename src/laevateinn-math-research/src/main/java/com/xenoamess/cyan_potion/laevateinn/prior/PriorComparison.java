package com.xenoamess.cyan_potion.laevateinn.prior;

import static com.xenoamess.cyan_potion.laevateinn.ReportText.reportText;

import com.xenoamess.cyan_potion.laevateinn.prior.PriorEvidence.Entry;

import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.StringJoiner;
import java.util.regex.Pattern;

/** Passive comparison of the player's evidence. Source identity alone never proves overlap. */
final class PriorComparison {
    private static final String PRIVATE = "〔请在本机表单查看〕";
    private static final Pattern SENSITIVE = Pattern.compile(
            "(?i)[/\\\\@\\p{C}\\p{Zl}\\p{Zp}]|%[0-9a-f]{2}|[?&][^?&\\s=]+=|\\b[a-z]:(?=\\S)|"
                    + "token|bearer|password|secret|api[ _-]?key|\\bsk-|gh[pousr]_|密钥|口令|密码|令牌|[a-z0-9_-]{28}");

    private PriorComparison() { }

    private static LinkedHashMap<String, List<Integer>> groups(List<Entry> entries) {
        var groups = new LinkedHashMap<String, List<Integer>>();
        for (int i = 0; i < entries.size(); i++) {
            Entry entry = entries.get(i);
            groups.computeIfAbsent(PriorEvidence.key(entry.source()), ignored -> new ArrayList<>()).add(i);
        }
        return groups;
    }

    private static boolean overlap(Entry entry) {
        return entry.relation().equals("已覆盖") || entry.relation().equals("部分重合");
    }

    // Only the fixed relation vocabulary is allowed through. Even a short title can contain private data.
    static String excerpt(StringBuilder out, List<Entry> entries) {
        if (entries.isEmpty()) return out.append("尚未登记前作，不能据此推断首创。").toString();
        var grouped = groups(entries);
        out.append("登记 ").append(entries.size()).append(" 条，合并为 ").append(grouped.size())
                .append(" 个来源。需优先核对覆盖风险 ").append(entries.stream().filter(PriorComparison::overlap).count())
                .append(" 条。下列编号对应本机表单，关系仅供复核。");
        int source = 0;
        for (var indices : grouped.values()) {
            source++;
            for (int index : indices) {
                var item = entries.get(index);
                var missing = new StringJoiner("、");
                if (item.location().isBlank()) missing.add("定位");
                if (item.scope().isBlank()) missing.add("适用范围");
                if (item.difference().isBlank()) missing.add("与本稿差异");
                out.append("\n来源 ").append(source).append("  ·  #").append(index + 1)
                        .append("  ").append(item.relation());
                if (missing.length() > 0) out.append("  ·  待补").append(missing);
            }
        }
        return out.toString();
    }

    static String report(List<Entry> entries) {
        if (entries.isEmpty()) return reportText("尚未登记前作。请先在表单记录来源和定理位置，再对照假设、结论与差异。");
        var groups = groups(entries);
        var risk = new StringJoiner(reportText("、"));
        for (int i = 0; i < entries.size(); i++) {
            if (overlap(entries.get(i))) risk.add("#" + (i + 1));
        }
        var out = new StringBuilder(reportText("前作来源索引  ·  玩家登记 ")).append(entries.size())
                .append(reportText(" 条，合并为 ")).append(groups.size()).append(reportText(" 个来源。"))
                .append(reportText("\n编号对应表单顺序。未核对原文，覆盖关系待复核。"));
        if (risk.length() != 0) out.append(reportText("\n优先核对覆盖风险  ")).append(risk);
        int source = 0;
        for (var group : groups.entrySet()) {
            out.append(reportText("\n\n来源 ")).append(++source).append("  ·  ").append(label(group.getKey()));
            List<Integer> rows = group.getValue();
            if (rows.size() > 1) {
                out.append(reportText("  ·  同源登记 ")).append(rows.size()).append(reportText(" 条，核对版本与重复项"));
                if (rows.stream().map(i -> entries.get(i).title().strip().toLowerCase(Locale.ROOT)).distinct().count() > 1)
                    out.append(reportText("\n同源题名不一致，请核对文献。"));
            }
            var marked = new LinkedHashMap<List<String>, Integer>();
            for (int index : rows) {
                Entry entry = entries.get(index);
                out.append("\n#").append(index + 1).append("  ").append(summary(entry.title()))
                        .append("  ·  ").append(entry.relation());
                String version = entry.version();
                if (group.getKey().startsWith("arxiv:"))
                    out.append("  ·  ").append(version.isEmpty() ? reportText("编号未指定版本，请核对定位") : "arXiv " + summary(version));
                String location = entry.location().replaceAll("\\h+", " ").strip().toLowerCase(Locale.ROOT);
                if (!location.isEmpty() && !entry.relation().equals("待核")) {
                    // A revision may strengthen or replace a theorem without changing its number.
                    Integer previous = marked.putIfAbsent(List.of(version, location), index);
                    if (previous != null && !entries.get(previous).relation().equals(entry.relation()))
                        out.append(reportText("  ·  与 #")).append(previous + 1).append(reportText(" 同处的标记冲突，请复核"));
                }
                out.append(reportText("\n定位  ")).append(summary(entry.location()))
                        .append(reportText("  ·  范围  ")).append(summary(entry.scope()))
                        .append(reportText("\n差异  ")).append(summary(entry.difference()));
            }
        }
        return out.toString();
    }

    static String summary(String text) {
        if (text == null || text.isBlank()) return reportText("待补");
        if (SENSITIVE.matcher(text).find()) return PRIVATE;
        return text.codePointCount(0, text.length()) <= 48 ? text : text.substring(0, text.offsetByCodePoints(0, 48)) + "…";
    }

    private static String label(String key) {
        if (key.startsWith("doi:")) {
            String suffix = key.substring(key.indexOf('/') + 1);
            return "DOI " + key.substring(4, key.indexOf('/') + 1) + summary(suffix);
        }
        if (key.startsWith("arxiv:")) {
            String id = key.substring(6);
            return SENSITIVE.matcher(id.replace('/', ' ')).find() ? PRIVATE : "arXiv " + id;
        }
        String host = URI.create(key).getHost();
        if (host == null || !host.contains(".") || host.contains(":")
                || host.matches(".*\\.(?:[0-9]+|local|localhost|lan|internal)\\.?")) return PRIVATE;
        return summary(host);
    }
}
