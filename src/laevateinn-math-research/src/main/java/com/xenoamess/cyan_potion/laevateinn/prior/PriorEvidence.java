package com.xenoamess.cyan_potion.laevateinn.prior;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/** Local, player-supplied prior work. Parsing an identifier never verifies its contents. */
final class PriorEvidence {
    private static final Set<String> FIELDS = Set.of("题名", "来源", "定位", "范围", "差异", "关系");
    private static final Set<String> RELATIONS = Set.of("待核", "已覆盖", "部分重合", "不同");
    private static final int MAX_FORM = 131_072;
    private static final int MAX_BARE_IDENTIFIER = 2048;
    private static final Pattern PRIVATE_PARAMETER = Pattern.compile(
            "(?i)(?:^|[?&#;])\\s*(?:(?:access|refresh|id)[_-]?token|token|api[_-]?key|"
                    + "x-(?:amz|goog)-signature|signature|sig|authorization|password)\\s*=");
    private static final Pattern DOI = Pattern.compile("(?i)(?:doi:\\h*)?(10\\.\\d{4,9}/[-._;()/:a-z0-9+]+)");
    private static final Pattern ARXIV = Pattern.compile("(?i)(?:arxiv:\\h*)?"
            + "((?:[a-z][a-z.-]*/\\d{2}(?:0[1-9]|1[0-2])\\d{3}|\\d{2}(?:0[1-9]|1[0-2])\\.\\d{4,5}))(?:v([1-9]\\d*))?");
    private static final Pattern INVALID = Pattern.compile("[\\p{Cc}\\p{Cf}\\p{Cs}\\p{Zl}\\p{Zp}]");

    private PriorEvidence() {}

    // Enforce this at save time only, so players can still open and repair older private sheets.
    static boolean hasPrivateLink(Entry entry) {
        if (!isHttps(entry.source())) return false;
        URI uri = URI.create(entry.source());
        return (uri.getQuery() != null && PRIVATE_PARAMETER.matcher(uri.getQuery()).find())
                || (uri.getFragment() != null && PRIVATE_PARAMETER.matcher(uri.getFragment()).find());
    }

    record Entry(String title, String source, String location, String scope, String difference, String relation) {
        Entry {
            title = field(title, 512);
            source = sourceField(source);
            location = field(location, 256);
            scope = field(scope, 1024);
            difference = field(difference, 1024);
            relation = field(relation, 8);
            if (title.isEmpty() || source.isEmpty()) throw new IllegalArgumentException("每条前作都需填写题名和来源。");
            if (relation.isEmpty()) relation = "待核";
            if (!RELATIONS.contains(relation)) throw new IllegalArgumentException("关系请填待核、已覆盖、部分重合或不同。");
            key(source);
        }

        String version() {
            return identify(source).version();
        }
    }

    private static boolean isHttps(String source) {
        return source.regionMatches(true, 0, "https://", 0, 8);
    }

    private static String sourceField(String value) {
        // Keep full paths and queries for indexing and credential checks within the sheet budget.
        return field(value, value != null && isHttps(value.stripLeading()) ? MAX_FORM : MAX_BARE_IDENTIFIER);
    }

    private static String field(String value, int max) {
        if (value == null || value.length() > max || INVALID.matcher(value).find())
            throw new IllegalArgumentException("请检查前作字段的长度和不可见字符。");
        return value.codePoints().allMatch(Character::isSpaceChar) ? "" : value.strip();
    }

    static String template(List<Entry> entries) {
        if (entries.size() > 100) throw new IllegalArgumentException("每版最多记录 100 条前作。");
        StringBuilder out = new StringBuilder("""
                # 每项占一行。题名和来源必填，来源可用 DOI、arXiv 编号或公开 HTTPS 链接。
                # 定位写版本和定理号，范围写前提与结论，差异写本篇新意。
                # 关系由你判断，可填待核、已覆盖、部分重合或不同。仅在本机记录。
                # 另起一行写 --- 再复制下方六行可追加前作，最多 100 条。
                """);
        if (entries.isEmpty()) out.append("题名=\n来源=\n定位=\n范围=\n差异=\n关系=\n");
        for (int i = 0; i < entries.size(); i++) {
            if (i > 0) out.append("---\n");
            Entry e = entries.get(i);
            out.append("题名=").append(e.title()).append("\n来源=").append(e.source())
                    .append("\n定位=").append(e.location()).append("\n范围=").append(e.scope())
                    .append("\n差异=").append(e.difference()).append("\n关系=").append(e.relation()).append('\n');
        }
        if (out.length() > MAX_FORM) throw new IllegalArgumentException("前作表过长，请精简内容。");
        return out.toString();
    }

    static List<Entry> parse(String form) {
        if (form == null || form.length() > MAX_FORM) throw new IllegalArgumentException("请核对前作表的长度。");
        var entries = new ArrayList<Entry>();
        var seen = new HashSet<List<String>>();
        var fields = new HashMap<String, String>();
        for (String raw : (form + "\n---").lines().toList()) {
            String line = raw.strip();
            if (line.isEmpty() || line.startsWith("#")) continue;
            if (!line.equals("---")) {
                int separator = line.indexOf('=');
                String name = separator < 1 ? "" : line.substring(0, separator).strip();
                if (!FIELDS.contains(name)) throw new IllegalArgumentException("请按前作模板填写，每行一个字段。");
                if (fields.put(name, line.substring(separator + 1).strip()) != null)
                    throw new IllegalArgumentException("同一条前作的字段重复，请用独占一行的 --- 分隔条目。");
                continue;
            }
            if (fields.values().stream().anyMatch(v -> !v.isEmpty())) {
                Entry entry = new Entry(fields.getOrDefault("题名", ""), fields.getOrDefault("来源", ""),
                        fields.getOrDefault("定位", ""), fields.getOrDefault("范围", ""),
                        fields.getOrDefault("差异", ""), fields.getOrDefault("关系", ""));
                Source source = identify(entry.source());
                if (!seen.add(List.of(source.key(), source.version(), entry.location())))
                    throw new IllegalArgumentException("来源和定位重复，请合并记录或区分版本与定理编号。");
                entries.add(entry);
            }
            fields.clear();
        }
        template(entries); // Check that the full editable form, including omitted fields, fits on reopening.
        return List.copyOf(entries);
    }

    /** A source index groups versions but the original spelling and version stay in the entry. */
    static String key(String source) {
        return identify(source).key();
    }

    private record Source(String key, String version) {}

    private static Source identify(String source) {
        String id = sourceField(source);
        if (isHttps(id)) {
            URI url;
            try {
                url = new URI(id);
            } catch (URISyntaxException invalid) {
                throw new IllegalArgumentException("请核对前作链接。");
            }
            if (url.getHost() == null || url.getUserInfo() != null || url.getPort() > 65535 || url.getPort() == 0)
                throw new IllegalArgumentException("请使用不含账号信息的公开 HTTPS 链接。");
            String host = url.getHost().toLowerCase(Locale.ROOT);
            String path = url.getPath();
            if (host.equals("doi.org") || host.equals("dx.doi.org")) {
                id = "doi:" + path.replaceFirst("^/", "");
            } else if ((host.equals("arxiv.org") || host.equals("www.arxiv.org"))
                    && (path.startsWith("/abs/") || path.startsWith("/pdf/"))) {
                id = "arxiv:" + path.substring(5).replaceFirst("\\.pdf$", "");
            } else {
                String port = url.getPort() == -1 || url.getPort() == 443 ? "" : ":" + url.getPort();
                String query = url.getRawQuery() == null ? "" : "?" + url.getRawQuery();
                return new Source("https://" + host + port + (path.isEmpty() ? "/" : url.getRawPath()) + query, "");
            }
        }
        var doi = DOI.matcher(id);
        if (doi.matches()) return new Source("doi:" + doi.group(1).toLowerCase(Locale.ROOT), "");
        var arxiv = ARXIV.matcher(id);
        if (arxiv.matches()) {
            String version = arxiv.group(2) == null ? "" : "v" + arxiv.group(2);
            return new Source("arxiv:" + arxiv.group(1).toLowerCase(Locale.ROOT), version);
        }
        throw new IllegalArgumentException("请填写 DOI、arXiv 编号或公开 HTTPS 链接。");
    }
}
