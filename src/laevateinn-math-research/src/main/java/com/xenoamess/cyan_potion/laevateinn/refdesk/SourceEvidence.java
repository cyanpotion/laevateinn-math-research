package com.xenoamess.cyan_potion.laevateinn.refdesk;

import static com.xenoamess.cyan_potion.laevateinn.ReportText.reportText;

import com.xenoamess.cyan_potion.laevateinn.bibliography.BibliographyIndex.Report;

import java.net.URI;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.regex.Pattern;

/** Local notes about individual citation occurrences. Never produces an audit receipt. */
final class SourceEvidence {
    private static final String HELP = """
            # 稿内位置 | 文献键 | 公开来源 | 来源定位 | 证据摘记
            # 每处一行，摘记含竖线时粘贴五列制表符文本。后三项可留空。来源用 DOI、公开网址或「书目:稳定标识」。
            # L行:列 指主稿引用键起点。补录举例　手录:第2页 | Euler | 10.1234/example | §2 | 对照主张与原文
            # 同一处支持多条主张时，首条保留原位置，后续另起一行，例如 L1:7#2 | Euler | 10.1234/example | §3 | 第二条主张
            # 不要粘贴凭据、私人路径或受限全文。保存仅登记线索，仍需逐处查原文并独立盲核。
            """;
    private static final List<String> HEADERS = HELP.lines().toList();
    private static final String LEGACY_MORE = "# 未列完全部空行，可追加五列，保存再打开会继续列出未填位置。";
    private static final Pattern KEY = Pattern.compile("[\\p{L}\\p{M}\\p{N}_:.+!?-]{1,120}");
    private static final Pattern EXTRA_CLAIM = Pattern.compile("L[1-9][0-9]*:[1-9][0-9]*#(?:[2-9]|[1-9][0-9]{1,3})");
    private static final Pattern PRIVATE = Pattern.compile(
            "(?i)(?<![\\p{L}\\p{N}])[A-Z]:[\\\\/]|\\\\\\\\|(?:^|[|\\s])/(?:home|users|mnt|tmp)/|file:/{1,3}|"
                    + "(?<![\\p{L}\\p{N}_])(?:sk-|ghp_|github_pat_|Bearer\\s+)[\\w.-]{5,}|(?:token|api[_-]?key|password|secret)\\s*[:=]");
    private static final Pattern DOI = Pattern.compile("(?i)(?:doi:)?10\\.\\d{4,9}/\\S+");

    private SourceEvidence() {}

    private record Site(String location, String key) {
        boolean manual() { return location.startsWith("手录:"); }

        String anchor() {
            int suffix = location.indexOf('#');
            return !manual() && suffix >= 0 ? location.substring(0, suffix) : location;
        }

        boolean valid(Map<String, String> keys) {
            if (manual()) return !location.substring(3).isBlank() && KEY.matcher(key).matches();
            return (location.indexOf('#') < 0 || EXTRA_CLAIM.matcher(location).matches())
                    && key.equals(keys.get(anchor()));
        }
    }

    private record Note(Site site, String source, String locator, String note) {
        String line() {
            String separator = note.contains("|") ? "\t" : " | ";
            return String.join(separator, site.location(), site.key(), source, locator, note).stripTrailing();
        }

        String missing() {
            List<String> fields = new ArrayList<>();
            if (source.isEmpty()) fields.add("公开来源");
            if (locator.isEmpty()) fields.add("来源定位");
            if (note.isEmpty()) fields.add("证据摘记");
            return String.join("、", fields);
        }
    }

    private static Map<String, String> keys(Report index) {
        return keys(index, null);
    }

    private static Map<String, String> keys(Report index, Map<String, String> hiddenByLocation) {
        var keys = new LinkedHashMap<String, String>();
        for (var citation : index.citations()) {
            var at = citation.keyAt();
            if (citation.bibliographyOnly() || !"main.tex".equals(at.file())) continue;
            String location = "L" + at.line() + ":" + at.column();
            String key = citation.key();
            // A manuscript can contain private identifiers. Keep the position when a key is unsafe.
            if (!KEY.matcher(key).matches() || PRIVATE.matcher(key).find()) {
                if (hiddenByLocation != null) hiddenByLocation.put(location, key);
                key = "键_" + (keys.size() + 1);
            }
            keys.put(location, key);
        }
        return keys;
    }

    static String template(Report index, String previous) {
        var keys = keys(index);
        var notes = read(keys, previous);
        StringBuilder form = new StringBuilder(HELP);
        for (Note note : notes.values()) {
            form.append(note.line()).append('\n');
            keys.remove(note.site().location());
        }
        for (var entry : keys.entrySet()) {
            form.append(entry.getKey()).append(" | ").append(entry.getValue()).append(" |  |  |\n");
        }
        return form.toString();
    }

    static String parse(Report index, String form) {
        return parseRows(index, rows(form));
    }

    static String parseRows(Report index, Iterator<String> lines) {
        StringBuilder output = new StringBuilder();
        for (var note : read(keys(index), lines).values()) output.append(note.line()).append('\n');
        return output.toString();
    }

    /** Group by exact source key, never by a redacted alias, ordinal or the offset alone. */
    static String recheck(Report previous, String saved, Report current) {
        var records = read(keys(previous), saved);
        var marked = records.keySet().stream().filter(site -> !site.manual()).map(Site::anchor)
                .collect(Collectors.toSet());
        var before = occurrences(previous, marked);
        var after = occurrences(current, null);
        var out = new StringBuilder("前版登记 ").append(records.size()).append(" 项，手录 ")
                .append(records.keySet().stream().filter(Site::manual).count())
                .append(" 项。旧证据不自动沿用，须逐处复核主张和出处。");
        var additional = records.keySet().stream().filter(site -> !site.location().equals(site.anchor()))
                .map(Site::location).toList();
        if (!additional.isEmpty()) {
            out.append("\n前版同处追加的主张 ").append(positions(additional))
                    .append("。请逐条确认本版的对应位置，编号仅在前版有效。");
        }
        if (before.isEmpty()) return out.toString();
        out.append("\n前版有记录的位置 → 本版同键候选位置。多处同键时请逐条对照上下文，勿按顺序套用。");
        int shown = 0;
        for (var row : before.entrySet()) {
            if (++shown > 8) {
                out.append("\n另有 ").append(before.size() - 8).append(" 个键，请回前版核对。");
                break;
            }
            var now = after.get(row.getKey());
            out.append('\n').append(positions(row.getValue())).append(" → ")
                    .append(now == null ? "未识别到同键正文引用" : positions(now));
        }
        return out.toString();
    }

    private static Map<String, List<String>> occurrences(Report index, Set<String> selected) {
        var groups = new LinkedHashMap<String, List<String>>();
        for (var citation : index.citations()) {
            var at = citation.keyAt();
            if (citation.bibliographyOnly() || !"main.tex".equals(at.file())) continue;
            String location = "L" + at.line() + ":" + at.column();
            if (selected == null || selected.contains(location)) {
                groups.computeIfAbsent(citation.key(), ignored -> new ArrayList<>()).add(location);
            }
        }
        return groups;
    }

    private static String positions(List<String> locations) {
        if (locations.size() <= 4) return String.join("、", locations);
        return String.join("、", locations.subList(0, 4)) + " 等 " + locations.size() + " 处";
    }

    private static Iterator<String> rows(String text) {
        if (text == null) throw new IllegalArgumentException("请提供证据表。");
        return text.lines().iterator();
    }

    private static Map<Site, Note> read(Map<String, String> keys, String text) {
        return read(keys, rows(text));
    }

    private static Map<Site, Note> read(Map<String, String> keys, Iterator<String> lines) {
        var notes = new LinkedHashMap<Site, Note>();
        int number = 0;
        while (lines.hasNext()) {
            String row = lines.next();
            number++;
            if (row.isBlank() || HEADERS.contains(row) || row.equals(LEGACY_MORE)) continue;
            String error = "证据表第 " + number + " 行";
            if (row.codePoints().anyMatch(c -> c != '\t' && (Character.isISOControl(c)
                    || Character.getType(c) == Character.FORMAT || c == 0x2028 || c == 0x2029))
                    || PRIVATE.matcher(row).find()) {
                throw new IllegalArgumentException(error + "含控制符、私人路径或疑似凭据。");
            }
            // A sixth column is always invalid. Do not allocate unbounded fields for a malformed paste.
            String[] f = row.split(row.contains("\t") ? "\t" : "\\|", 6);
            if (f.length != 5 || f[0].contains("|") || f[1].contains("|") || f[2].contains("|") || f[3].contains("|")) {
                throw new IllegalArgumentException(error + "请用竖线或制表符分成五列。");
            }
            for (int i = 0; i < f.length; i++) f[i] = f[i].strip();
            var site = new Site(f[0], f[1]);
            if (!site.valid(keys)) {
                throw new IllegalArgumentException(error + "请核对稿内位置和文献键，补录用「手录:具体位置」。");
            }
            if (!f[2].isEmpty() && !validSource(f[2])) {
                throw new IllegalArgumentException(error + "请填 DOI、公开网址或带书目前缀的标识。");
            }
            // The blank first row is regenerated by the scanner. Explicit extra claims
            // and handwritten citations are independent gaps even without a source yet.
            if (keys.containsKey(site.location()) && f[2].isEmpty() && f[3].isEmpty() && f[4].isEmpty()) continue;
            if (notes.putIfAbsent(site, new Note(site, f[2], f[3], f[4])) != null) {
                throw new IllegalArgumentException(error + "位置和文献键重复。同一处的其他主张请在位置后加 #2、#3 等编号。");
            }
        }
        return notes;
    }

    private static boolean validSource(String source) {
        if (DOI.matcher(source).matches() || source.startsWith("书目:") && !source.substring(3).isBlank()) return true;
        try {
            URI uri = URI.create(source);
            return ("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))
                    && uri.getHost() != null && uri.getRawUserInfo() == null;
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    static String report(Report index, String text) {
        return status(index, text) + reportText("\n实际支持范围待核。此表未查原文，不能代替独立盲核。");
    }

    /** Counts and fixed gap labels only. Manual locations may contain sensitive text, so use ordinals. */
    static String status(Report index, String text) {
        var hiddenByLocation = new HashMap<String, String>();
        var keys = keys(index, hiddenByLocation);
        var notes = read(keys, text);
        int saved = notes.size();
        for (var entry : keys.entrySet()) {
            var site = new Site(entry.getKey(), entry.getValue());
            notes.putIfAbsent(site, new Note(site, "", "", ""));
        }
        var lines = new StringBuilder();
        var firstKey = new HashMap<String, String>();
        int missing = 0, manual = 0, duplicates = 0, sources = 0;
        for (var item : notes.values()) {
            String label = item.site().manual() ? reportText("手录第 ") + (++manual) + reportText(" 项") : item.site().location();
            if (!item.source().isEmpty()) {
                sources++;
                String source = item.source().replaceFirst("(?i)^(?:https?://(?:dx\\.)?doi\\.org/|doi:)", "");
                if (DOI.matcher(source).matches()) source = source.toLowerCase(Locale.ROOT);
                // Compare the manuscript keys locally. A position label can change or match a literal key.
                String key = hiddenByLocation.getOrDefault(item.site().anchor(), item.site().key());
                String other = firstKey.putIfAbsent(source, key);
                if (other != null && !other.equals(key) && ++duplicates <= 8) {
                    lines.append('\n').append(label).append(reportText("  不同键指向同一来源，核对是否重复收录。"));
                }
            }
            String gaps = item.missing();
            if (!gaps.isEmpty() && ++missing <= 16) {
                lines.append('\n').append(label).append(reportText("  缺")).append(gaps);
            }
        }
        int extra = notes.size() - keys.size() - manual;
        return reportText("证据登记  ·  主稿正文 ") + keys.size() + reportText(" 处，手录 ") + manual + reportText(" 项，已登记 ") + saved + reportText(" 项")
                + (extra == 0 ? "" : reportText("（含同处追加主张 ") + extra + reportText(" 项）"))
                + reportText("，其中填写来源 ") + sources + reportText(" 项。\n缺项 ") + missing + reportText(" 处，疑似重复来源 ") + duplicates
                + reportText(" 处。") + lines + (missing > 16 || duplicates > 8 ? reportText("\n仅列部分问题，请在表中逐项检查。") : "")
                + (keys.isEmpty() ? reportText("\n未识别到主稿正文引用，请核对手写引文和遗漏项。") : "");
    }
}
