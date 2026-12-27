package com.xenoamess.cyan_potion.laevateinn.venues;

import java.text.Normalizer;
import java.util.Optional;
import java.util.regex.Pattern;

/** A fixed diagnostic for the desk and automatic survey. Never keep the matched text. */
public enum VenueFieldIssue {
    CONTROL("控制字符", "[\\p{Cc}\\p{Cf}\\p{Cs}\\p{Zl}\\p{Zp}]"),
    IDENTITY("身份或联系信息", "@|姓名|邮箱|手机号|身份证|账号|帐号|投稿号|(?:机构|单位|地址|人员)(?:\\s|[:=])"
            + "|affiliation|(?:\\bname|e-?mail|author|user(?:name)?|作 *者|署 *名)\\s*[:=]"),
    PATH("私人路径", "\\\\|\\b[a-z]:/|file:|/(?:home|users|tmp|root)/"),
    SECRET("凭据标记", "口令|密码|令牌|凭据|密钥|password|passwd|bearer\\s"
            + "|(?:token|secret|api[ _-]?key|session(?:id)?|signature|cookie|authorization|[?&#]key|[?&#]sig)\\s*[:=/]"
            + "|(?:sk-|gh[pousr]_|github_pat_)[a-z0-9_-]{8,}");

    // The public pool quotes journal rules requiring an ORCID. Only the policy sentence
    // is harmless. An identifier elsewhere in the same field still disqualifies it.
    private static final Pattern ORCID = Pattern.compile("(?i)o *r *c *i *d");
    private static final Pattern REQUIREMENT = Pattern.compile(
            "(?:作者|投稿人)(?:投稿时)?(?:必须|须|需|应)?提供 *ORCID(?= *[,。;|]| *$)");
    private static final Pattern IDENTIFIER = Pattern.compile(
            "(?<![a-zA-Z0-9])(?:[0-9]{4}[\\p{Pd} ]?){3}[0-9]{3}[0-9Xx](?![0-9])");
    private final String label;
    private final Pattern pattern;

    VenueFieldIssue(String label, String regex) {
        this.label = label;
        this.pattern = Pattern.compile(regex, Pattern.CASE_INSENSITIVE);
    }

    public String label() { return label; }

    public static Optional<VenueFieldIssue> detect(String value) {
        String text = Normalizer.normalize(value, Normalizer.Form.NFKC);
        for (var issue : values()) {
            if (issue.pattern.matcher(text).find()) return Optional.of(issue);
        }
        if (IDENTIFIER.matcher(text).find() || ORCID.matcher(text).find()
                && ORCID.matcher(REQUIREMENT.matcher(text).replaceAll("")).find())
            return Optional.of(IDENTITY);
        return Optional.empty();
    }
}
