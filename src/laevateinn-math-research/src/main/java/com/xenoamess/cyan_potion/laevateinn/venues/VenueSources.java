package com.xenoamess.cyan_potion.laevateinn.venues;

import com.xenoamess.cyan_potion.laevateinn.journal.JournalPlanner.Source;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** Manually checked sources for one candidate. Parsing never contacts the host or attests the findings. */
final class VenueSources {
    private static final String DEFAULT = "来源";
    private static final List<String> ITEMS = List.of("分区", "同类成果", "AI研究", "AI写作", "AI披露",
            "AI署名", "AI代投", "费用", "名额", "冷却", "录用估计");
    private static final Pattern PRIVATE = Pattern.compile(
            "(?i)[\\p{Cc}\\p{Cf}\\p{Cs}\\p{Zl}\\p{Zp}\\\\@]|\\b[a-z]:/|file:|/(?:home|users|tmp|root)/|"
            + "姓名|邮箱|手机号|身份证|账号|帐号|口令|密码|令牌|凭据|密钥|投稿号|(?:机构|单位|地址|人员)(?:\\s|[:=])|"
            + "orcid|affiliation|(?:\\bname|e-?mail|author|user(?:name)?)\\s*[:=]|"
            + "password|passwd|bearer\\s|(?:token|secret|api[ _-]?key|session(?:id)?|signature|cookie|"
            + "authorization|[?&#]key|[?&#]sig)\\s*[:=/]|(?:sk-|gh[pousr]_|github_pat_)[a-z0-9_-]{8,}");
    private final Map<String, Source> entries;

    private VenueSources(Map<String, Source> entries) {
        this.entries = Map.copyOf(entries);
    }

    static String template() {
        var text = new StringBuilder("""
                # 每行填写公开网址 | 条款定位与核对结果 | 核对日 | 有效至，日期用年-月-日（如 2026-01-31）。
                # 同一页确实覆盖多项时可共用「来源」，其余请逐项填写。查无明确规定时写明检索范围。
                # 不填写私密链接、身份或凭据。录用估计另需本稿的独立依据。
                来源=
                """);
        for (String item : ITEMS) text.append(item).append("来源=\n");
        return text.toString();
    }

    static boolean handles(String key) {
        return DEFAULT.equals(key) || key.endsWith(DEFAULT)
                && ITEMS.contains(key.substring(0, key.length() - DEFAULT.length()));
    }

    static boolean safe(String input) {
        return input != null && !PRIVATE.matcher(Normalizer.normalize(input, Normalizer.Form.NFKC)).find();
    }

    static VenueSources from(Map<String, String> fields) {
        var entries = new HashMap<String, Source>();
        fields.forEach((key, value) -> {
            if (handles(key) && !value.isBlank()) entries.put(key, parse(key, value));
        });
        return new VenueSources(entries);
    }

    Source get(String item) {
        if (!ITEMS.contains(item)) throw new IllegalArgumentException("选刊核验项无效");
        Source source = entries.get(item + DEFAULT);
        if (source == null && !item.equals("录用估计")) source = entries.get(DEFAULT);
        if (source == null) throw new IllegalArgumentException("请补充" + item + "来源");
        return source;
    }

    private static Source parse(String key, String value) {
        String[] parts = value.split("\\|", 5);
        if (parts.length != 4) throw new IllegalArgumentException("请按四栏填写" + key);
        try {
            URI url = URI.create(parts[0].strip());
            if (!url.isAbsolute() || !safe(URLDecoder.decode(url.toString(), StandardCharsets.UTF_8)) || !safe(parts[1])) {
                throw new IllegalArgumentException();
            }
            return new Source(url, parts[1].strip(),
                    LocalDate.parse(parts[2].strip()), LocalDate.parse(parts[3].strip()));
        } catch (IllegalArgumentException | DateTimeParseException ignored) {
            // A failed URL or date parse may include the private input in its exception message.
            throw new IllegalArgumentException("请检查" + key + "的公开网址、去标识说明及日期范围");
        }
    }
}
