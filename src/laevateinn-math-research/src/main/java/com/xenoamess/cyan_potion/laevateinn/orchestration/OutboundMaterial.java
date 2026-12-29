package com.xenoamess.cyan_potion.laevateinn.orchestration;

import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;

import java.io.IOException;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/** Last check for accidental private data. Does not grant permission to send a document. */
public final class OutboundMaterial {
    // A TeX function such as f:\mathbb{R}\to\mathbb{R} begins like a Windows drive.
    // Allow only complete mappings with a mathematical terminator. A macro alone may be a folder.
    private static final Pattern DRIVE = Pattern.compile("(?<![a-zA-Z])[a-zA-Z]:(?!"
            + mapping(false) + "|" + mapping(true) + ")[/\\\\]");

    // The same approved formula may occur inside a serialized draft in the next turn's history.
    // Match one consistent level of escaping for the entire map, never a prefix of a path.
    private static String mapping(boolean json) {
        String slash = json ? "\\\\\\\\" : "\\\\";
        String end = json ? "(?=$|\\s|\")" : "(?=$|\\s)";
        String space = slash + "(?:mathbb|mathcal|mathbf|mathrm|mathfrak)"
                + "(?:" + slash + ")?\\{[a-zA-Z](?:" + slash + ")?}"
                + "(?:(?:\\^|" + slash + "textasciicircum\\{\\})[a-zA-Z0-9])?";
        return space + "\\s*+" + slash + "(?:to|rightarrow|longrightarrow)\\s*+(?:" + space + "|[a-zA-Z])"
                + "(?=" + end + "|[$,;)]|" + slash + "[$)\\]]|\\." + end + ")";
    }

    private static final Pattern PRIVATE = Pattern.compile(
            "(?i)file:/|(?:^|[\\s(])(?:~?/|\\\\\\\\)(?:home|users|root|mnt|var|tmp)[/\\\\]|"
                    + "[\\w.+-]@[\\w-]+\\.[\\w-]+|\\b(?:bearer\\s+|sk-[a-z\\d_-]{10,}|github_pat_|ghp_)|"
                    + "(?:access[_ -]?token|refresh[_ -]?token|api[_ -]?key|password|口令|令牌|密钥|密码)[\"']?\\s*[:=]|"
                    + "-----BEGIN [A-Z ]*PRIVATE KEY|AUTHOR_PROFILE\\.md|acknowledgments\\.tex");
    private static final Pattern SIGNED = Pattern.compile(
            // Notebook and IdentityBook render anonymous manuscripts with an empty author field.
            "(?i)\\\\author\\b(?!\\s*\\{\\s*(?:anonymous\\s*)?})|"
                    + "\\\\(?:authornote|authorrunning)\\b|\\bpdfauthor\\s*=|/Author\\s*(?:\\(|<|\\[)|<dc:creator\\b");
    private static final Pattern BLIND_METADATA = Pattern.compile(
            "(?im)\\\\(?:thanks|address|curraddr|email|ead|affil|affiliation|institute|orcid|orcidlink)\\b|"
                    + "^\\h*+(?:姓名|署名|邮箱|通讯地址|通讯作者|orcid|affiliation)\\h*+[:=]");
    private static final String CREDIT_LABEL =
            "(?i:(?:corresponding\\h++)?authors?|(?:(?:written|prepared)\\h++)?by|作者(?:姓名)?|通讯作者|署名)";
    // Require a complete name-like line after "By". Mathematical prose often starts with that word.
    private static final String NAME_PART = "(?!(?i:induction|theorem|lemma|inequality|formula|definition)\\b)"
            + "(?:(?:\\p{Lu}\\.)++|\\p{Lu}[\\p{L}\\p{M}]*+(?:[-'’]\\p{Lu}[\\p{L}\\p{M}]*+)*+\\.?)";
    private static final Pattern CREDIT = Pattern.compile(
            // Leave BibTeX author = {...} and author = "..." untouched.
            "(?m)^[\\h#>*_~-]*+(?!(?i:author)\\h*+=\\h*+[{\"])" + CREDIT_LABEL
                    + "(?:[\\h*_]*+[:=](?![\\h*_]*+(?i:anonymous|匿名)[\\h*_]*+$)|"
                    + "\\h++(?:\\p{IsHan}{2,8}|" + NAME_PART
                    + "(?:[\\h,]++(?:(?:and|&|van|von|de)\\h++)?+" + NAME_PART + ")++)"
                    + "[\\h*_]*+(?:\\([^\\r\\n]*\\))?\\h*+$)");
    private static final Pattern SECTION = Pattern.compile(
            "(?im)^\\h*+(?:[\\h#*]*+(references|bibliography|参考文献)[\\h:*]*+$|"
                    + "#{1,6}\\h|\\\\section\\b|\\\\begin\\{document}|当前可编辑稿件)");
    private static final Pattern ITEM = Pattern.compile("[RC][0-9]{1,8}(?: 缺原文| 待核| 未通过)?"
            + "|C[1-9][0-9]{0,3} 两表摘录的主张不重叠，请对照原句重核。若有多个主张，请拆分引用标记。");
    private static final Set<String> LABELS = labels();

    private OutboundMaterial() {}

    /**
     * Reject common credentials, local file locations, contact details and signed documents before sharing.
     * The caller remains responsible for access checks and confirming the exact text.
     *
     * @param value proposed material in plain text
     * @param blind also reject affiliation and contact metadata
     * @throws IOException if the material needs a local privacy review
     */
    public static void check(String value, boolean blind) throws IOException {
        String normalized = Normalizer.normalize(value, Normalizer.Form.NFKC).replaceAll("\\p{Cf}", "");
        // The plain-text editor escapes literal commands and punctuation in archived TeX.
        // Inspect both representations but preserve the authorized original byte for byte.
        String commands = normalized.replace("\\textbackslash{}", "\\");
        if (DRIVE.matcher(commands).find() || sensitive(normalized, blind)
                || normalized.indexOf('\\') >= 0 && sensitive(commands.replace("\\_", "_")
                .replace("\\{", "{").replace("\\}", "}"), blind)) {
            throw new IOException("本轮资料可能含私人信息、凭据或未匿名的盲核材料，请核对后重新授权。");
        }
    }

    private static boolean sensitive(String text, boolean blind) {
        if (PRIVATE.matcher(text).find() || SIGNED.matcher(text).find()
                || blind && BLIND_METADATA.matcher(text).find()) return true;
        // The frozen material contains the original title and body, without the TeX wrapper.
        // Only plain bibliographic labels get the references exception, never document metadata.
        var credit = CREDIT.matcher(text);
        var section = SECTION.matcher(text);
        boolean references = false;
        int from = 0;
        while (credit.find()) {
            section.region(from, credit.start()).useAnchoringBounds(false);
            while (section.find()) references = section.group(1) != null;
            if (!references) return true;
            from = credit.end();
        }
        return false;
    }

    // Free-form gaps can include a path, private correspondence or a transport error. Only
    // local check labels and bounded reference identifiers travel without renewed approval.
    static List<String> gaps(List<String> gaps) {
        var safe = new ArrayList<String>();
        for (String gap : gaps) {
            if (LABELS.contains(gap) || ITEM.matcher(gap).matches()) safe.add(gap);
        }
        // Authorized history can already contain these answers. Reporting a count
        // of omitted details as a task made the next worker request them again.
        return safe;
    }

    private static Set<String> labels() {
        var labels = new HashSet<>(List.of("主任务尚无明确完成结论及原句", "回复仍含条件或未完成事项，请核对全文",
                "需核实同刊估计达标或主线已讲透且无可执行改进", "请核对盲核会话和表格的独立性",
                "须在两次独立轮次分别提交审稿记录", "请另存衍生目标并重新查重", "寻找衍生问题，另存目标并重新查重",
                "指令或版本已变更，旧提案已隔离，须重读", "已收到新指令，恢复后须重新核对"));
        for (var check : StepReport.Check.values()) {
            for (String prefix : List.of("回执版本不符", "回执重复", "缺少核验", "缺少唯一同版回执")) {
                labels.add(prefix + " · " + check.description());
            }
        }
        return Set.copyOf(labels);
    }
}
