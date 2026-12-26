package com.xenoamess.cyan_potion.laevateinn.refdesk;

import com.xenoamess.cyan_potion.laevateinn.bibliography.BibliographyIndex.Report;

import java.net.URI;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/** Local notes about individual citation occurrences. Never produces an audit receipt. */
final class SourceEvidence {
    private static final String HELP = """
            # 稿内位置 | 文献键 | 公开来源 | 来源定位 | 证据摘记
            # 每处一行，摘记含竖线时粘贴五列制表符文本。后三项可留空。来源用 DOI、公开网址或「书目:稳定标识」。
            # L行:列 指主稿引用键起点。补录举例　手录:第2页 | Euler | 10.1234/example | §2 | 对照主张与原文
            # 不要粘贴凭据、私人路径或受限全文。保存仅登记线索，仍需逐处查原文并独立盲核。
            """;
    private static final List<String> HEADERS = HELP.lines().toList();
    private static final String MORE = "# 未列完全部空行，可追加五列，保存再打开会继续列出未填位置。";
    private static final Pattern KEY = Pattern.compile("[\\p{L}\\p{M}\\p{N}_:.+!?-]{1,120}");
    private static final Pattern PRIVATE = Pattern.compile(
            "(?i)(?<![\\p{L}\\p{N}])[A-Z]:[\\\\/]|\\\\\\\\|(?:^|[|\\s])/(?:home|users|mnt|tmp)/|file:/{1,3}|"
                    + "(?<![\\p{L}\\p{N}_])(?:sk-|ghp_|github_pat_|Bearer\\s+)[\\w.-]{5,}|(?:token|api[_-]?key|password|secret)\\s*[:=]");
    private static final Pattern DOI = Pattern.compile("(?i)(?:doi:)?10\\.\\d{4,9}/\\S+");
    private static final int MAX_LENGTH = 512 * 1024;

    private SourceEvidence() {}

    private record Site(String location, String key) {
        boolean manual() { return location.startsWith("手录:"); }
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
        var keys = new LinkedHashMap<String, String>();
        for (var citation : index.citations()) {
            var at = citation.keyAt();
            if (citation.bibliographyOnly() || !"main.tex".equals(at.file())) continue;
            String key = citation.key();
            // A manuscript can contain private identifiers. Keep the position when a key is unsafe.
            if (!KEY.matcher(key).matches() || PRIVATE.matcher(key).find()) key = "键_" + (keys.size() + 1);
            keys.put("L" + at.line() + ":" + at.column(), key);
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
        // Always preserve saved rows. Large manuscripts can also be filled by pasting coordinates.
        for (var entry : keys.entrySet()) {
            if (form.length() > 250_000) {
                form.append(MORE).append('\n');
                break;
            }
            form.append(entry.getKey()).append(" | ").append(entry.getValue()).append(" |  |  |\n");
        }
        return form.toString();
    }

    static String parse(Report index, String form) {
        StringBuilder output = new StringBuilder();
        for (var note : read(keys(index), form).values()) output.append(note.line()).append('\n');
        return output.toString();
    }

    private static Map<Site, Note> read(Map<String, String> keys, String text) {
        if (text == null || text.length() > MAX_LENGTH + HELP.length()) {
            throw new IllegalArgumentException("证据表为空或过长，请缩短摘记。");
        }
        var notes = new LinkedHashMap<Site, Note>();
        int number = 0;
        for (var row : text.lines().toList()) {
            number++;
            if (row.isBlank() || HEADERS.contains(row) || row.equals(MORE)) continue;
            String error = "证据表第 " + number + " 行";
            if (row.codePoints().anyMatch(c -> c != '\t' && (Character.isISOControl(c)
                    || Character.getType(c) == Character.FORMAT || c == 0x2028 || c == 0x2029))
                    || PRIVATE.matcher(row).find()) {
                throw new IllegalArgumentException(error + "含控制符、私人路径或疑似凭据。");
            }
            String[] f = row.split(row.contains("\t") ? "\t" : "\\|", -1);
            if (f.length != 5 || f[0].contains("|") || f[1].contains("|") || f[2].contains("|") || f[3].contains("|")) {
                throw new IllegalArgumentException(error + "请用竖线或制表符分成五列。");
            }
            for (int i = 0; i < f.length; i++) f[i] = f[i].strip();
            var site = new Site(f[0], f[1]);
            if (site.manual() ? f[0].substring(3).isBlank() || !KEY.matcher(f[1]).matches()
                    : !f[1].equals(keys.get(f[0]))) {
                throw new IllegalArgumentException(error + "请核对稿内位置和文献键，补录用「手录:具体位置」。");
            }
            if (!f[2].isEmpty() && !validSource(f[2])) {
                throw new IllegalArgumentException(error + "请填 DOI、公开网址或带书目前缀的标识。");
            }
            if (!site.manual() && f[2].isEmpty() && f[3].isEmpty() && f[4].isEmpty()) continue;
            if (notes.putIfAbsent(site, new Note(site, f[2], f[3], f[4])) != null) {
                throw new IllegalArgumentException(error + "位置和文献键重复。不同主张可另行手录并区分位置。");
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
        var keys = keys(index);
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
            String label = item.site().manual() ? "手录第 " + (++manual) + " 项" : item.site().location();
            if (!item.source().isEmpty()) {
                sources++;
                String source = item.source().replaceFirst("(?i)^(?:https?://(?:dx\\.)?doi\\.org/|doi:)", "");
                if (DOI.matcher(source).matches()) source = source.toLowerCase(Locale.ROOT);
                String other = firstKey.putIfAbsent(source, item.site().key());
                if (other != null && !other.equals(item.site().key()) && ++duplicates <= 8) {
                    lines.append('\n').append(label).append("  不同键指向同一来源，核对是否重复收录。");
                }
            }
            String gaps = item.missing();
            if (!gaps.isEmpty() && ++missing <= 16) {
                lines.append('\n').append(label).append("  缺").append(gaps);
            }
        }
        return "证据登记  ·  主稿正文 " + keys.size() + " 处，手录 " + manual + " 项，已登记 " + saved
                + " 项，其中填写来源 " + sources + " 项。\n缺项 " + missing + " 处，疑似重复来源 " + duplicates
                + " 处。" + lines + (missing > 16 || duplicates > 8 ? "\n仅列部分问题，请在表中逐项检查。" : "")
                + (keys.isEmpty() ? "\n未识别到主稿正文引用，请核对手写引文和遗漏项。" : "")
                + "\n实际支持范围待核。此表未查原文，不能代替独立盲核。";
    }
}
