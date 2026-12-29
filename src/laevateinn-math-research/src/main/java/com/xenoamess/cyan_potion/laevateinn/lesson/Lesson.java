package com.xenoamess.cyan_potion.laevateinn.lesson;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * One player-reviewed lesson. Use a local logical locator such as “引理 2，反例 E04” for evidence.
 * The screening below rejects common identifiers, never guesses how to anonymize a person's name.
 */
public record Lesson(String judgment, String discovery, String evidence, String scope, String nextCheck) {
    private static final List<String> FIELDS = List.of("当时判断", "后来发现", "证据位置", "适用边界", "下次先查什么");
    private static final Set<String> PLACEHOLDERS = Set.of("待补", "待补充", "待填写", "待定", "未填写", "未知", "未核实",
            "无", "不详", "暂无", "见上", "同上", "略", "todo", "tbd", "none", "null");
    private static final Pattern IDENTIFIER = Pattern.compile(
            "(?i)【(?:稿件版本|当时判断|后来发现|证据位置|适用边界|下次先查什么|确认已)|"
            + "(?:QQ|微信|wechat|telegram|详细地址|所在学校|工作单位|身份证件|联系方式)\\s*[:=]|"
            + "(?:openai|zenodo)[ _-]?(?:api[ _-]?)?(?:key|token)\\s*[:=]|"
            + "(?:\\[at\\]|\\(at\\)|%40)\\s*[a-z0-9.-]+\\.[a-z]{2,}\\b");
    private static final Pattern UNSAFE = Pattern.compile(
            "[\\p{Cc}\\p{Cf}\\p{Cs}\\p{Zl}\\p{Zp}\\\\@<>`]|\\]\\s*\\(|(?<!\\d)/|/(?!\\d)|"
            + "(?:姓名|署名|致谢|邮箱|手机号|身份证|联系地址|通讯地址|账号|帐号|口令|密码|令牌|凭据|密钥|投稿号|投稿记录|长期授权)|"
            + "我叫|我的名字|通讯作者|通信作者|我的导师|联系人|微信号|(?:人员|作者|机构|单位|地址|用户|电话|微信)\\s*[:=]|"
            + "\\b(?:email|e-mail|orcid|affiliation|acknowledg(?:e)?ments?|username|password|passwd|"
            + "api[ _-]?key|access[ _-]?token|refresh[ _-]?token|authorization|bearer|private[ _-]?key)\\b|"
            + "\\b(?:author|token|secret|account|address|name|phone|user|cookie|login)\\s*[:=]|"
            + "(?:homepath|appdata|userprofile|user\\.home|file:|mailto:|[a-z]:[a-z0-9_-]+\\.)|"
            + "(?:sk-|gh[pousr]_|github_pat_|xox[baprs]-|AKIA)[a-z0-9_-]{6,}|"
            + "eyJ[a-z0-9_-]+\\.[a-z0-9_-]+\\.[a-z0-9_-]+|[a-z0-9_-]{36,}|"
            // find() needs only the first eleven digits, even for a much longer sequence.
            + "(?:\\d[ -]?){10}\\d|(?:\\d{1,3}\\.){3}\\d{1,3}", Pattern.CASE_INSENSITIVE);

    /** Reject ambiguous or unsafe content before it reaches any shared artifact. */
    public Lesson {
        judgment = checked(judgment);
        discovery = checked(discovery);
        evidence = checked(evidence);
        scope = checked(scope);
        nextCheck = checked(nextCheck);
    }

    static String checked(String value) {
        String normalized = value == null ? "" : Normalizer.normalize(value, Normalizer.Form.NFKC);
        if (normalized.isBlank() || UNSAFE.matcher(normalized).find()) {
            throw new IllegalArgumentException("请逐项填写已去标识的单行经验，证据仅用章节或记录编号");
        }
        return value.strip();
    }

    /** Additional form labels and identifiers found in otherwise readable legacy entries. */
    public static boolean privateField(String value) {
        return IDENTIFIER.matcher(Normalizer.normalize(value, Normalizer.Form.NFKC)).find();
    }

    /** A placeholder cannot serve as evidence or a check for the next paper. */
    public static boolean missingAnswer(String value) {
        String simplified = Normalizer.normalize(value, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT)
                .replaceAll("[^\\p{L}\\p{N}]", "");
        return simplified.isEmpty() || PLACEHOLDERS.contains(simplified);
    }

    // Keep old entries readable for local repair, without selecting them or reissuing receipts.
    boolean reusable() {
        return List.of(judgment, discovery, evidence, scope, nextCheck).stream()
                .noneMatch(field -> privateField(field) || missingAnswer(field));
    }

    List<String> lines() {
        var fields = List.of(judgment, discovery, evidence, scope, nextCheck);
        var lines = new ArrayList<String>();
        for (int i = 0; i < fields.size(); i++) lines.add("- " + FIELDS.get(i) + "　" + fields.get(i));
        return lines;
    }

    static Lesson parse(List<String> lines) {
        return new Lesson(field(lines, 0), field(lines, 1), field(lines, 2), field(lines, 3), field(lines, 4));
    }

    private static String field(List<String> lines, int index) {
        String prefix = "- " + FIELDS.get(index) + "　";
        if (!lines.get(index).startsWith(prefix)) throw new IllegalArgumentException("经验格式无效");
        return lines.get(index).substring(prefix.length());
    }

    @Override public String toString() {
        return "Lesson[local]";
    }
}
