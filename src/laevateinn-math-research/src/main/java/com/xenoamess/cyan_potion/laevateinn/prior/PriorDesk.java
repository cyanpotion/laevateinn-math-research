package com.xenoamess.cyan_potion.laevateinn.prior;

import static com.xenoamess.cyan_potion.laevateinn.ReportText.reportText;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;

import java.io.IOException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Local discovery and a player-authored evidence sheet. Neither grants a research receipt. */
public final class PriorDesk {
    private PriorDesk() { }

    /** Read one edition, the local shelf and the current step-one rules without contacting any source. */
    public static String report(Notebook notebook, String paperId, int edition, Path gameHome, Path profile)
            throws IOException {
        Sheet sheet = open(notebook, paperId, edition, gameHome, profile);
        return reportText("前作对照  ·  第 ") + edition + reportText(" 版\n仅检查本机资料。未联网检索，不能据此判断首创或撞题。\n")
                + sheet.notice() + "\n\n" + PriorShelf.report(notebook, paperId, edition) + "\n\n"
                + sheet.search.report() + reportText("\n\n请另查公开论文、预印本、引用链和勘误，核对最强前作的定理与假设。")
                + reportText("若可能已覆盖核心问题，请先暂停并复核。");
    }

    /**
     * Prepare a local, optional discussion excerpt for this archived edition only.
     * Free text, shelf matches, links and bibliographic identifiers stay in the private editor.
     */
    public static String excerpt(Notebook notebook, String paperId, int edition, Path gameHome, Path profile)
            throws IOException {
        Sheet sheet = open(notebook, paperId, edition, gameHome, profile);
        if (sheet.rules.blocked()) return "";
        var search = sheet.search();
        if (search.entries().isEmpty() && search.date().isBlank() && search.channels().isBlank()
                && search.terms().isBlank() && search.gaps().isBlank()) return "";
        var heading = new StringBuilder("前作对照  ·  第 ").append(edition)
                .append(" 版，玩家登记，未核对原文。\n检索日期  ")
                .append(search.date().isEmpty() ? "待补" : search.date());
        if (search.channels().isBlank()) heading.append("  ·  缺已查渠道");
        if (search.terms().isBlank()) heading.append("  ·  缺检索词和别名");
        if (search.gaps().isBlank()) heading.append("  ·  缺遗漏与风险说明");
        String warning = sheet.warning();
        if (!warning.isEmpty()) heading.append('\n').append(warning);
        return PriorComparison.excerpt(heading.append('\n'), search.entries());
    }

    /** Build the editable sheet for this profile, archive and revision of the local notes. */
    public static String template(Notebook notebook, String paperId, int edition, Path gameHome, Path profile)
            throws IOException {
        Sheet sheet = open(notebook, paperId, edition, gameHome, profile);
        if (sheet.rules.blocked()) return "# 第 " + edition + " 版。仅供查阅。" + sheet.warning() + "\n" + sheet.search.body();
        return "# 第 " + edition + " 版。仅保存在本机。日期填 YYYY-MM-DD，未知留空。请保留末行绑定。\n"
                + sheet.search.body() + sheet.binding;
    }

    /** Save to the player's private profile. No manuscript, Git commit or workflow state is modified. */
    public static String save(Notebook notebook, String paperId, int edition, Path gameHome, Path profile,
                              String form) throws IOException {
        if (form == null) return "未保存。缺少前作表单。";
        if (notebook.store().open(paperId).versions().size() != edition) return "未保存。请打开最新版本。";
        Sheet sheet = open(notebook, paperId, edition, gameHome, profile);
        if (sheet.rules.blocked()) return "未保存。" + sheet.warning();
        String normalized = form.replace("\r\n", "\n").stripTrailing();
        if (!normalized.endsWith("\n" + sheet.binding) || !normalized.startsWith("# ")) {
            return "未保存。请重开表单，核对论文、稿件版本、规范和前作记录。";
        }
        String body = normalized.substring(normalized.indexOf('\n') + 1, normalized.lastIndexOf('\n') + 1);
        PriorSearch search;
        try {
            search = PriorSearch.parse(body);
            if (search.futureDate()) return "未保存。请填写已经进行过检索的日期，未知留空。";
            if (search.entries().stream().anyMatch(PriorEvidence::hasPrivateLink)) {
                return "未保存。来源链接含访问凭据或签名参数，请改用公开链接、DOI 或 arXiv 编号。";
            }
        } catch (IllegalArgumentException invalid) {
            return "未保存。" + invalid.getMessage();
        }
        PriorLedger.write(profile, paperId, edition, sheet.digest, sheet.previous, sheet.rules.digest + "\n" + search.body());
        return "第 " + edition + " 版的检索记录和 " + search.entries().size()
                + " 条前作已保存在本机。未联网或核验原文，未改变研究进度。\n\n" + search.report();
    }

    private record Rules(String digest, String selection, boolean privateSource) {
        boolean blocked() { return privateSource && digest.equals("-"); }
    }

    private record Sheet(String digest, Rules rules, String previous, String binding, PriorSearch search) {
        String warning() {
            if (rules.blocked()) return reportText("第 1 步所选规范不可用。请核对规范来源和摘录核准。");
            if (rules.digest.equals("-")) return reportText("第 1 步公共规范不可用。请核对规范包。");
            return previous.isEmpty() || previous.startsWith(rules.digest + "\n") ? ""
                    : reportText("登记时的规范不同或缺失，请按当前规范复查。");
        }

        String notice() {
            String warning = warning();
            if (rules.digest.equals("-")) return warning;
            String label = (rules.privateSource ? reportText("第 1 步私人规范（已核准摘录）") : reportText("第 1 步公共规范"))
                    + "  ·  " + rules.digest.substring(0, 12);
            return warning.isEmpty() ? label : label + "\n" + warning;
        }
    }

    private static Sheet open(Notebook notebook, String id, int edition, Path home, Path profile) throws IOException {
        String digest = hash(notebook.store().readVersion(id, edition));
        Rules rules = rules(home, profile);
        String previous = PriorLedger.read(profile, id, edition, digest);
        String binding = "绑定=" + hash(profile.toAbsolutePath().normalize() + "\0" + id + "\0" + edition
                + "\0" + digest + "\0" + rules.digest + "\0" + rules.selection + "\0" + previous);
        try {
            PriorSearch search = previous.isEmpty() ? new PriorSearch("", "", "", "", List.of())
                    : PriorSearch.parse(previous.substring(previous.indexOf('\n') + 1));
            return new Sheet(digest, rules, previous, binding, search);
        } catch (IllegalArgumentException damaged) {
            throw new IOException("前作记录格式异常，请检查本机档案。");
        }
    }

    private static Rules rules(Path home, Path profile) {
        var loader = RuleLoader.selected(home, profile);
        try {
            String revision = loader.selectionRevision();
            Rules current;
            try {
                var snapshot = loader.snapshot(1, RuleLoader.Role.COORDINATOR);
                current = new Rules(snapshot.digest(), revision, snapshot.privateSource());
            } catch (IOException | SecurityException missing) {
                current = new Rules("-", revision, loader.isPrivate());
            }
            if (revision.equals(loader.selectionRevision())) return current;
        } catch (IOException | SecurityException unavailable) {
            // Keep earlier local evidence readable without substituting the bundled rules.
        }
        return new Rules("-", "", true);
    }

    private static String hash(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(UTF_8)));
        } catch (NoSuchAlgorithmException missing) {
            throw new AssertionError(missing);
        }
    }
}
