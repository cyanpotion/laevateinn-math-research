package com.xenoamess.cyan_potion.laevateinn.preprints;

import com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient.Author;
import com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient.Metadata;

import java.text.Normalizer;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/** Only explicitly entered public fields. Local profiles, credentials and publication consent are separate. */
final class ReleaseMetadata {
    private static final List<String> KEYS = List.of("英文题名", "摘要", "AI 披露", "关键词", "日期", "许可");
    private static final Pattern PRIVATE = Pattern.compile(
            "(?i)@|\\bBearer\\s+|\\bsk-[\\w-]{8,}|(?:access[_ -]?token|api[_ -]?key|password|token|密钥|令牌|密码)"
            + "\\s*[=:]|[a-z0-9_-]{50,}|-----BEGIN .*PRIVATE KEY|file:/|\\b[a-z]:[\\\\/]|/(?:home|users)/");
    private static final Pattern ASSISTANT = Pattern.compile(
            "(?iu)\\b(?:chatgpt|codex|openai|gpt-?\\d*|lævateinn|laevateinn)\\b|莱雯婷");
    private final Map<String, String> values;
    private final List<Author> authors;
    private final Optional<Metadata> metadata;

    private ReleaseMetadata(Map<String, String> values, List<Author> authors) {
        this.values = Map.copyOf(values);
        this.authors = List.copyOf(authors);
        String date = values.get("日期");
        LocalDate parsed = null;
        if (!date.isEmpty()) {
            try {
                parsed = LocalDate.parse(date);
            } catch (DateTimeException ex) {
                throw new IllegalArgumentException("请填写有效的发布日期，格式为 YYYY-MM-DD。");
            }
        }
        if (!values.get("许可").matches("[A-Za-z0-9.+-]{0,80}")) {
            throw new IllegalArgumentException("请核对 Zenodo 许可标识。");
        }
        List<String> keywords = Arrays.stream(values.get("关键词").split("[;；]"))
                .map(String::strip).filter(k -> !k.isEmpty()).toList();
        metadata = missing().isEmpty()
                ? Optional.of(new Metadata(values.get("英文题名"), values.get("摘要"), values.get("AI 披露"),
                        this.authors, keywords, parsed, values.get("许可")))
                : Optional.empty();
    }

    static String blank() {
        return parse("").form();
    }

    static ReleaseMetadata parse(String form) {
        if (form == null || form.length() > 131_072) throw new IllegalArgumentException("请检查元数据长度。");
        var fields = new HashMap<String, StringBuilder>();
        var authors = new ArrayList<Author>();
        var ids = new HashSet<String>();
        StringBuilder continuation = null;
        for (String row : form.lines().toList()) {
            if (row.codePoints().anyMatch(c -> Character.isISOControl(c) || Character.getType(c) == Character.SURROGATE
                    || Character.getType(c) == Character.FORMAT || c == 0x2028 || c == 0x2029)) {
                throw new IllegalArgumentException("公开元数据含有控制字符，请检查粘贴内容。");
            }
            String line = row.strip();
            if (line.isEmpty() || line.startsWith("#")) continue;
            if (PRIVATE.matcher(Normalizer.normalize(line, Normalizer.Form.NFKC)).find()) {
                throw new IllegalArgumentException("请移除邮箱、私有路径、密钥或疑似令牌。");
            }
            if (line.startsWith("|") && continuation != null) {
                continuation.append('\n').append(line, 1, line.length());
                continue;
            }
            continuation = null;
            int equal = line.indexOf('=');
            if (equal <= 0) throw new IllegalArgumentException("字段后请加等号，摘要与 AI 披露续行以 | 开头。");
            String key = line.substring(0, equal).strip();
            String value = line.substring(equal + 1).strip();
            if (key.equals("作者")) {
                if (value.isEmpty()) continue;
                String[] parts = value.split("\\|", -1);
                if (parts.length > 3 || ASSISTANT.matcher(parts[0]).find()) {
                    throw new IllegalArgumentException("请按格式逐行填写人类作者，AI 工具只在披露中说明。");
                }
                var person = new Author(parts[0], parts.length > 1 ? parts[1] : "", parts.length > 2 ? parts[2] : "");
                if (!person.orcid().isEmpty() && !ids.add(person.orcid())) {
                    throw new IllegalArgumentException("作者 ORCID 重复，请核对署名。");
                }
                authors.add(person);
            } else {
                if (!KEYS.contains(key) || fields.putIfAbsent(key, new StringBuilder(value)) != null) {
                    throw new IllegalArgumentException("请核对公开字段的名称及重复项。");
                }
                if (key.equals("摘要") || key.equals("AI 披露")) continuation = fields.get(key);
            }
        }
        var values = new HashMap<String, String>();
        for (String key : KEYS) {
            String value = fields.containsKey(key) ? fields.get(key).toString().strip() : "";
            if (value.length() > 32_768) throw new IllegalArgumentException("请缩短公开字段内容。");
            values.put(key, value);
        }
        return new ReleaseMetadata(values, authors);
    }

    String form() {
        StringBuilder result = new StringBuilder("""
                # 只填拟公开内容。可留空暂存，请勿填写邮箱、私人地址或令牌。
                # 每位人类作者一行，依次填写 姓, 名|单位|ORCID 。单位和 ORCID 可留空。
                """);
        if (authors.isEmpty()) result.append("作者=\n");
        for (Author person : authors) {
            result.append("作者=").append(person.name()).append('|').append(person.affiliation())
                    .append('|').append(person.orcid()).append('\n');
        }
        result.append("# 摘要与 AI 披露续行用 | 开头。请说明工具、目的和实际影响范围。\n")
                .append("# 关键词用分号分隔。日期用 YYYY-MM-DD，许可填 Zenodo 许可标识。\n");
        for (String key : KEYS) result.append(key).append('=').append(values.get(key).replace("\n", "\n|")).append('\n');
        return result.toString();
    }

    List<Author> authors() { return authors; }

    Optional<Metadata> metadata() { return metadata; }

    boolean complete() { return metadata.isPresent(); }

    private List<String> missing() {
        var missing = new ArrayList<String>();
        if (authors.isEmpty()) missing.add("作者");
        for (String key : KEYS) {
            if (!key.equals("关键词") && values.get(key).isEmpty()) missing.add(key);
        }
        return missing;
    }

    String summary() {
        if (!complete()) return "公开元数据待补充 " + String.join("、", missing()) + "。";
        return "公开元数据必填项已填写，共 " + authors.size() + " 位作者。仅检查格式，仍需核对署名、研究贡献、披露和许可。";
    }
}
