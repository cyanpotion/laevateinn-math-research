package com.xenoamess.cyan_potion.laevateinn.rules;

import java.io.IOException;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

import static com.xenoamess.cyan_potion.laevateinn.rules.RuleManifest.require;

/** ATX headings and relative inline and reference links in the distributed Markdown dialect. */
final class RuleMarkdown {
    private static final Pattern HEADING = Pattern.compile("^ {0,3}(#{1,6})[ \\t]+(.+?)\\s*$");
    private static final Pattern FENCE = Pattern.compile("^ {0,3}(`{3,}|~{3,})(.*)$");
    private static final Pattern LINK = Pattern.compile("\\]\\(([^)\\n]+)\\)");
    private static final Pattern REFERENCE = Pattern.compile("\\[([^\\[\\]]{1,999})]\\[([^\\[\\]]{0,999})]");
    private static final Pattern DEFINITION = Pattern.compile(
            "^ {0,3}\\[([^\\[\\]]{1,999})]:[ \\t]*(?:<([^<>]+)>|(\\S++))(?:[ \\t]+(?:\".*\"|'.*'|\\(.*\\)))?[ \\t]*$");
    private static final Pattern FORMAT = Pattern.compile("\\p{Cf}");
    // Public policies discuss keys and authentication. Reject assignments with values,
    // including settings pasted in code fences, without rejecting those terms in prose.
    private static final Pattern CREDENTIAL_ASSIGNMENT = Pattern.compile(
            "(?i)(?:(?:(?:api|private)[_ -]?key|(?:access|refresh|auth|id|bearer)[_ -]?token|client[_ -]?secret|"
                    + "password|passwd|口令|密钥|令牌|密码|凭据|(?<![a-z0-9])(?:secret|token))"
                    + "[\"'`]?\\h*+[:=]\\h*+[\"'`]?|authorization[\"'`]?\\h*+[:=]\\h*+[\"'`]?(?:bearer|basic)\\h++)"
                    + "[^\\s\"',;}]");
    private static final Pattern SENSITIVE = Pattern.compile(
            "(?i)@|[a-z]:[/\\\\]|\\\\\\\\|/(?:home|users|root|mnt|var|tmp)/|~/|"
                    + "身份|姓名|署名|致谢|账号|帐号|口令|密钥|凭据|密码|长期授权|投稿记录|投稿号|通讯作者|"
                    + "(?:作者|人员|机构|地址|授权|昵称|邮箱|用户|用户名|姓名)[\"']?\\s*[:=]|"
                    + "\\\\(?:author|address|affil|institute|thanks|homepage|phone)\\b|"
                    + "author[_ -]?profile|acknowledg|author[\"']?\\s*:|affiliation|orcid|e-?mail|"
                    + "password|token|api[_ -]?key|secret|bearer|private[_ -]?key|submission[_ -]?id|"
                    + "(?:user(?:name)?|account|name|address)[\"']?\\s*[:=]|sk-[a-z0-9_-]{12,}");

    private record Heading(int level, String title, int start) { }

    private final List<Heading> headings = new ArrayList<>();
    private final List<String> links = new ArrayList<>();
    private final List<String> references = new ArrayList<>();
    private final Map<String, String> definitions = new HashMap<>();
    private final String source;
    private final String file;

    RuleMarkdown(String file, String source) throws IOException {
        this.file = file;
        this.source = source;
        String fence = "";
        int offset = 0;
        for (String line : source.split("\n", -1)) {
            int start = offset;
            offset += line.length() + 1;
            var marker = FENCE.matcher(line);
            if (!fence.isEmpty()) {
                if (marker.matches() && marker.group(1).startsWith(fence) && marker.group(2).isBlank()) {
                    fence = "";
                }
                continue;
            }
            if (marker.matches()) {
                fence = marker.group(1);
                continue;
            }
            var heading = HEADING.matcher(line);
            if (heading.matches()) {
                headings.add(new Heading(heading.group(1).length(), heading.group(2).replaceFirst("\\s+#+$", ""), start));
            }
            var definition = DEFINITION.matcher(line);
            if (definition.matches()) {
                String target = definition.group(2) == null ? definition.group(3) : definition.group(2);
                definitions.merge(label(definition.group(1)), target, (a, b) -> a.equals(b) ? a : "");
                continue;
            }
            var use = REFERENCE.matcher(line);
            while (use.find()) {
                references.add(label(use.group(2).isEmpty() ? use.group(1) : use.group(2)));
            }
            var link = LINK.matcher(line);
            while (link.find()) {
                String target = link.group(1).strip();
                if (!target.matches("(?i)(https?://|mailto:).*")) {
                    links.add(target);
                }
            }
        }
        require(fence.isEmpty(), file + " 代码块不完整");
    }

    private static String label(String value) {
        return value.strip().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }

    List<String> links(String approvedDocument) throws IOException {
        if (references.isEmpty()) return links;
        // An active heading can refer to definitions at the end of its document. The caller
        // has already narrowed this document to the approved excerpts and selected role.
        var lookup = source.equals(approvedDocument) ? definitions : new RuleMarkdown(file, approvedDocument).definitions;
        var targets = new ArrayList<>(links);
        for (String reference : references) {
            String target = lookup.get(reference);
            if (target == null || target.matches("(?i)(https?://|mailto:).*")) continue;
            require(!target.isBlank(), file + " 存在相互冲突的链接定义，请核对引用名称。");
            targets.add(target);
        }
        return targets;
    }

    String section(String title, boolean secondLevel) throws IOException {
        int start = -1;
        int end = source.length();
        int level = 0;
        for (Heading heading : headings) {
            if (start >= 0 && level >= heading.level()) {
                end = Math.min(end, heading.start());
            }
            boolean match = secondLevel ? heading.level() == 2 && heading.title().equals(title)
                    : heading.title().toLowerCase(Locale.ROOT).replace(' ', '-').equals(title.toLowerCase(Locale.ROOT));
            if (match) {
                require(start < 0, file + " 章节重复，请核对必读标题是否唯一。");
                start = heading.start();
                level = heading.level();
            }
        }
        // The title can come from an untrusted link, including a private local path.
        require(start >= 0, file + " 缺少章节，请核对" + (secondLevel ? " rules.json 的角色与二级标题。" : "文档链接及标题。"));
        String section = source.substring(start, end).strip();
        require(section.contains("\n"), file + " 章节为空，请补全必读内容。");
        return section;
    }

    static void checkPublic(String text) throws IOException {
        String visible = FORMAT.matcher(Normalizer.normalize(text, Normalizer.Form.NFKC)).replaceAll("")
                .replace("\\_", "_");
        require(!CREDENTIAL_ASSIGNMENT.matcher(visible).find(), "公共规范含疑似凭据赋值，请清除后重新加载。");
    }

    /** Consent applies to exact lines, never to matching filenames, regexes or future edits. */
    static String approved(String file, String document, List<String> excerpts) throws IOException {
        String problem = file + " 请重新选取已去标识的规范段落";
        require(excerpts != null && !excerpts.isEmpty(), problem);
        var selected = new ArrayList<String>();
        String remaining = "\n" + document + "\n";
        for (String excerpt : excerpts) {
            String block = excerpt.replace("\r\n", "\n").strip();
            String lines = "\n" + block + "\n";
            // Screen pasted full-width punctuation and invisible separators without normalizing
            // either the consent comparison or the mathematical notation sent to the model.
            String visible = FORMAT.matcher(Normalizer.normalize(block, Normalizer.Form.NFKC)).replaceAll("");
            require(!visible.isBlank() && !SENSITIVE.matcher(visible).find() && remaining.contains(lines), problem);
            remaining = remaining.replace(lines, "\n");
            selected.add(block);
        }
        require(!remaining.isBlank(), problem);
        return String.join("\n\n", selected);
    }
}
