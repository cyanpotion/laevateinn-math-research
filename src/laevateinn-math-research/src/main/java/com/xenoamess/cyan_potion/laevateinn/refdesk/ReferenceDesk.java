package com.xenoamess.cyan_potion.laevateinn.refdesk;

import com.xenoamess.cyan_potion.laevateinn.bibliography.BibliographyIndex;
import com.xenoamess.cyan_potion.laevateinn.bibliography.BibliographyIndex.Location;
import com.xenoamess.cyan_potion.laevateinn.bibliography.BibliographyIndex.Report;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** Local source evidence for one archived edition. No report or player entry is a review receipt. */
public final class ReferenceDesk {
    private static final int SHOWN = 16;
    private static final String IMPORTED = "导入的 PDF 没有原稿源码，无法完整盘点。请在保留正文的论文版本中登记。";

    private ReferenceDesk() {}

    /**
     * Read the archive and reload both roles' rules without touching the editable manuscript.
     *
     * @param notebook active local collection
     * @param paperId permanent paper ID
     * @param edition one-based archive number
     * @param gameHome installation directory with the public rule pack
     * @param profile absolute local player profile
     * @return Chinese summary of candidate locations, changes and outstanding checks
     * @throws IOException for unreadable archives or corrupt records
     */
    public static String report(Notebook notebook, String paperId, int edition, Path gameHome, Path profile)
            throws IOException {
        if (edition < 1) return "引用核验  ·  待核\n请先保存稿件，再选择要核验的版本。";
        if (notebook.kind(paperId) == Notebook.Kind.IMPORTED) return "引用核验  ·  待核\n" + IMPORTED;
        var current = scan(notebook, paperId, edition);
        String saved = ReferenceLedger.read(profile, paperId, edition, current.digest);
        return render(notebook, paperId, edition, rules(gameHome), current, saved);
    }

    /**
     * Prepare evidence rows. Preserve the first line across edits and pasted imports.
     *
     * @param notebook active local collection
     * @param paperId permanent paper ID
     * @param edition one-based archive number
     * @param gameHome installation directory with the public rule pack
     * @param profile absolute local player profile
     * @return editable text with a first-line binding to this revision
     * @throws IOException for missing manuscript sources or unreadable records
     */
    public static String template(Notebook notebook, String paperId, int edition, Path gameHome, Path profile)
            throws IOException {
        var snapshot = selected(notebook, paperId, edition);
        String previous = ReferenceLedger.read(profile, paperId, edition, snapshot.digest);
        String heading = heading(profile, paperId, edition, snapshot.digest, rules(gameHome), previous);
        return heading + "\n" + SourceEvidence.template(snapshot.index, previous);
    }

    /**
     * Accept edits only for the original edition, rules and previous records.
     *
     * @param notebook active local collection
     * @param paperId permanent paper ID
     * @param edition one-based archive number
     * @param gameHome installation directory with the public rule pack
     * @param profile absolute local player profile
     * @param form edited template with the original first line
     * @return a new summary without exposing the evidence text
     * @throws IOException for stale or absent records or a failed atomic write
     * @throws IllegalArgumentException for a malformed evidence row
     */
    public static String save(Notebook notebook, String paperId, int edition, Path gameHome, Path profile, String form)
            throws IOException {
        if (form == null || form.length() > 1024 * 1024) throw new IOException("请检查表单长度。");
        var current = selected(notebook, paperId, edition);
        String previous = ReferenceLedger.read(profile, paperId, edition, current.digest);
        String policy = rules(gameHome);
        String marker = heading(profile, paperId, edition, current.digest, policy, previous) + "\n";
        String input = form.replace("\r\n", "\n");
        if (!input.startsWith(marker)) throw new IOException("稿件、规范或证据已变化，请重开表单。");
        String updated = SourceEvidence.parse(current.index, input.substring(marker.length()));
        if (updated.isBlank()) throw new IOException("没有可登记的证据。原有记录已保留。");
        String preview = render(notebook, paperId, edition, policy, current, updated);
        ReferenceLedger.save(profile, paperId, edition, current.digest, previous, updated);
        return "已保存本机证据，未提交核验结论。\n" + preview;
    }

    private record Snapshot(Report index, String digest, boolean notes) {}

    private static Snapshot selected(Notebook notebook, String paperId, int edition) throws IOException {
        if (edition < 1) throw new IOException("请先保存稿件。");
        if (notebook.kind(paperId) == Notebook.Kind.IMPORTED) throw new IOException(IMPORTED);
        return scan(notebook, paperId, edition);
    }

    private static Snapshot scan(Notebook notebook, String paperId, int edition) throws IOException {
        String archive = notebook.store().readVersion(paperId, edition);
        // Notes escape TeX commands. The original archived text can still suggest candidate citations.
        var draft = notebook.draft(paperId, edition);
        var index = BibliographyIndex.scanText(draft.map(Notebook.Draft::body).orElse(archive));
        return new Snapshot(index, hash(archive), draft.isPresent());
    }

    private static String rules(Path home) {
        try {
            Path root = home.toRealPath().resolve("math_research_public");
            if (!Files.isDirectory(root, NOFOLLOW_LINKS) || !root.toRealPath().equals(root)) return "";
            var loader = new RuleLoader(root);
            var coordinator = loader.snapshot(6, RuleLoader.Role.COORDINATOR);
            var independent = loader.snapshot(6, RuleLoader.Role.INDEPENDENT);
            if (coordinator.digest().equals(independent.digest())) return coordinator.digest();
        } catch (IOException | SecurityException unavailable) {
            // Offline notes are still useful, but there is no basis for a formal review.
        }
        return "";
    }

    private static String heading(Path profile, String paperId, int edition, String digest, String rules, String data) {
        return "# 请保留本行  第 " + edition + " 版  绑定=" + hash(profile.toAbsolutePath().normalize() + "\0"
                + paperId + "\0" + edition + "\0" + digest + "\0" + rules + "\0" + data);
    }

    private static String hash(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(UTF_8)));
        } catch (NoSuchAlgorithmException unsupported) {
            throw new AssertionError(unsupported);
        }
    }

    private static String render(Notebook notebook, String paperId, int edition, String rules, Snapshot snapshot,
                                 String saved) {
        var index = snapshot.index;
        var out = new StringBuilder("第 6 步  ·  引用核验  ·  第 ").append(edition).append(" 版  ·  待核\n")
                .append(snapshot.notes ? "按英文草稿正文定位，首行从标题下一行算起。命令仅作引文线索。"
                        : "按已归档的 main.tex 定位，行列从 1 开始。")
                .append("\n未检查外部文献库、分章、原文和 PDF。手录证据不计入核验率。\n")
                .append(rules.isEmpty() ? "第 6 步公共规范缺失或两种角色的依赖不一致，请核对规范包。"
                        : "第 6 步规范版本  " + rules.substring(0, 12))
                .append("  ·  稿源摘要  ").append(snapshot.digest, 0, 12)
                .append("\n\n").append(SourceEvidence.report(index, saved)).append("\n\n");
        inventory(out, index);
        out.append("\n\n").append(BlindGaps.report(paperId, snapshot.digest, index));
        if (edition > 1) {
            out.append("\n\n与第 ").append(edition - 1).append(" 版对照  ·  新版需逐项重核\n");
            try {
                var prior = scan(notebook, paperId, edition - 1);
                if (prior.notes != snapshot.notes) out.append("稿件格式已变化，行列可能无法直接比较。\n");
                out.append(ReferenceChanges.report(prior.index, index));
            } catch (IOException unreadable) {
                out.append("前版稿源无法核对，无法比较变化。");
            }
        }
        return out.toString();
    }

    private static String at(Location point) {
        return "L" + point.line() + ":" + point.column();
    }

    private static void inventory(StringBuilder out, Report index) {
        var first = new HashMap<String, Location>();
        var duplicates = new HashSet<String>();
        for (var entry : index.entries()) {
            if (first.putIfAbsent(entry.key(), entry.location()) != null) duplicates.add(entry.key());
        }
        var citations = index.citations();
        long requests = citations.stream().filter(BibliographyIndex.Citation::bibliographyOnly).count();
        out.append("正文引用 ").append(citations.size() - requests).append(" 处，单列书目请求 ")
                .append(requests).append(" 处，文内书目 ").append(index.entries().size()).append(" 条。")
                .append("\n缺少定义 ").append(index.unresolved().size()).append(" 处，重复键 ")
                .append(duplicates.size()).append(" 个，正文未引 ").append(index.uncited().size()).append(" 条。");
        if (index.incomplete()) {
            out.append("\n有 ").append(index.issues().size()).append(" 处未完整解析，请从 ")
                    .append(at(index.issues().getFirst().location())).append(" 开始核对。");
        }
        for (int i = 0; i < Math.min(SHOWN, citations.size()); i++) {
            var cite = citations.get(i);
            var location = first.get(cite.key());
            out.append("\n").append(i + 1).append("  ").append(at(cite.keyAt()));
            if (cite.bibliographyOnly()) out.append("  单列书目");
            if (cite.bibliographyOnly() && "*".equals(cite.key())) out.append("  全部条目");
            else if (location == null) out.append("  主稿未见书目");
            else if (duplicates.contains(cite.key())) out.append("  定义重复，首处 ").append(at(location));
            else out.append("  →  书目 ").append(at(location));
        }
        if (citations.size() > SHOWN) out.append("\n这里只列前 ").append(SHOWN).append(" 处。");
        index.duplicates().stream().limit(SHOWN).forEach(entry ->
                out.append("\n重复定义  ").append(at(entry.location())));
    }
}
