package com.xenoamess.cyan_potion.laevateinn.refdesk;

import static com.xenoamess.cyan_potion.laevateinn.ReportText.reportText;

import com.xenoamess.cyan_potion.laevateinn.autopilot.ReferenceAuditSummary;
import com.xenoamess.cyan_potion.laevateinn.bibliography.BibliographyIndex;
import com.xenoamess.cyan_potion.laevateinn.bibliography.BibliographyIndex.Location;
import com.xenoamess.cyan_potion.laevateinn.bibliography.BibliographyIndex.Report;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.references.ReferenceAudit.Inventory;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.nio.file.Path;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Optional;

import static java.nio.charset.StandardCharsets.UTF_8;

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
        if (edition < 1) return reportText("引用核验  ·  待核\n请先保存稿件，再选择要核验的版本。");
        var source = scan(notebook, paperId, edition);
        if (source.isEmpty()) return reportText("引用核验  ·  待核\n") + reportText(IMPORTED);
        var current = source.orElseThrow();
        String saved = ReferenceLedger.read(profile, paperId, edition, current.digest);
        String verified = ReferenceAuditSummary.report(notebook, paperId, edition);
        var policy = rules(gameHome, profile);
        String manual = render(notebook, paperId, edition, profile, policy == null ? "" : policy.digest, current, saved);
        return verified.isEmpty() ? manual : verified + "\n\n" + manual;
    }

    /**
     * Prepare local discussion material without inspecting other editions or independent review data.
     * Only counts, generated line coordinates and missing-field labels are eligible.
     *
     * @param notebook active local collection
     * @param paperId permanent paper ID
     * @param edition one-based archive number
     * @param gameHome installation directory, unused for this evidence-only summary
     * @param profile local player profile
     * @return a preview for the player, or an empty string when no evidence is available
     * @throws IOException if the evidence file cannot be verified
     */
    public static String excerpt(Notebook notebook, String paperId, int edition, Path gameHome, Path profile)
            throws IOException {
        if (paperId == null || paperId.isBlank() || edition < 1) return "";
        Snapshot current;
        try {
            current = selected(notebook, paperId, edition);
        } catch (IOException unavailable) {
            return "";
        }
        String saved = ReferenceLedger.read(profile, paperId, edition, current.digest);
        if (saved.isBlank()) return "";
        String status = SourceEvidence.status(current.index, saved);
        return "第 " + edition + " 版引用证据登记。仅含填写状态，未查阅原文，引用是否支持主张仍待核实。\n"
                + (current.notes ? "按英文笔记正文计行。" : "按本版主稿源码计行。")
                + (current.index.incomplete() ? "引用未完整解析，统计只涵盖已识别项。" : "")
                + "\n" + status;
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
        String heading = heading(profile, paperId, edition, snapshot.digest, editableRules(gameHome, profile), previous);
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
        if (form == null) throw new IOException("请提供引用证据表。");
        var current = selected(notebook, paperId, edition);
        String previous = ReferenceLedger.read(profile, paperId, edition, current.digest);
        var policy = editableRules(gameHome, profile);
        String marker = heading(profile, paperId, edition, current.digest, policy, previous);
        var lines = form.lines().iterator();
        if (!lines.hasNext() || !marker.equals(lines.next())) throw new IOException("稿件、规范或证据已变化，请重开表单。");
        String updated = SourceEvidence.parseRows(current.index, lines);
        if (updated.isBlank()) throw new IOException("没有可登记的证据。原有记录已保留。");
        String preview = render(notebook, paperId, edition, profile, policy.digest, current, updated);
        // A later edition leaves the old archive and its form marker valid. Recheck after building the preview.
        if (notebook.store().open(paperId).versions().size() != edition) {
            throw new IOException("当前稿件已换版。旧版证据仅供查阅，请打开最新版逐处核对后登记。");
        }
        if (!policy.equals(rules(gameHome, profile))) throw new IOException("规范已变化，请重开表单。");
        ReferenceLedger.save(profile, paperId, edition, current.digest, previous, updated);
        return "已保存本机证据，未提交核验结论。\n" + preview;
    }

    private record Snapshot(Report index, String digest, boolean notes, String source) {}

    private static Snapshot selected(Notebook notebook, String paperId, int edition) throws IOException {
        if (edition < 1) throw new IOException("请先保存稿件。");
        return scan(notebook, paperId, edition).orElseThrow(() -> new IOException(IMPORTED));
    }

    private static Optional<Snapshot> scan(Notebook notebook, String paperId, int edition) throws IOException {
        if (notebook.kind(paperId) == Notebook.Kind.IMPORTED) return Optional.empty();
        String archive = notebook.store().readVersion(paperId, edition);
        // A restored PDF may still have its source placeholder after losing the workflow state.
        if (archive.equals(Notebook.PDF_IMPORT_SOURCE)) return Optional.empty();
        // Notes escape TeX commands. The original archived text can still suggest candidate citations.
        var draft = notebook.draft(paperId, edition);
        String source = draft.map(Notebook.Draft::body).orElse(archive);
        return Optional.of(new Snapshot(BibliographyIndex.scanText(source), hash(archive), draft.isPresent(), source));
    }

    private record Policy(String digest, String revision) {}

    private static Policy rules(Path home, Path profile) {
        var loader = RuleLoader.selected(home, profile);
        try {
            String revision = loader.selectionRevision();
            String digest = "";
            try {
                var coordinator = loader.snapshot(6, RuleLoader.Role.COORDINATOR);
                loader.requiringDigest(coordinator.digest()).snapshot(6, RuleLoader.Role.INDEPENDENT);
                digest = coordinator.digest();
            } catch (IOException | SecurityException unavailable) {
                // A missing bundle still permits local notes. Never treat missing consent as that case.
                if (loader.isPrivate()) return null;
            }
            return revision.equals(loader.selectionRevision()) ? new Policy(digest, revision) : null;
        } catch (IOException | SecurityException unavailable) {
            return null;
        }
    }

    private static Policy editableRules(Path home, Path profile) throws IOException {
        var policy = rules(home, profile);
        if (policy == null) throw new IOException("无法核对第 6 步规范，请核对所选规范及两种角色的摘录后重开表单。");
        return policy;
    }

    private static String heading(Path profile, String paperId, int edition, String digest, Policy rules, String data)
            throws IOException {
        return "# 请保留本行  第 " + edition + " 版  绑定=" + hash(profile.toAbsolutePath().normalize() + "\0"
                + paperId + "\0" + edition + "\0" + digest + "\0" + rules.digest + "\0" + rules.revision + "\0", data);
    }

    private static String hash(String... values) throws IOException {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            try (var writer = new BufferedWriter(new OutputStreamWriter(
                    new DigestOutputStream(OutputStream.nullOutputStream(), digest), UTF_8.newEncoder()))) {
                for (String value : values) writer.write(value);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException unsupported) {
            throw new AssertionError(unsupported);
        }
    }

    private static String render(Notebook notebook, String paperId, int edition, Path profile, String rules,
                                 Snapshot snapshot, String saved) {
        var index = snapshot.index;
        var out = new StringBuilder(reportText("手录证据  ·  第 ")).append(edition).append(reportText(" 版  ·  待核\n"))
                .append(snapshot.notes ? reportText("按英文草稿正文定位，首行从标题下一行算起。命令仅作引文线索。")
                        : reportText("按已归档的 main.tex 定位，行列从 1 开始。"))
                .append(reportText("\n手录清单未检查外部文献库、分章、原文和 PDF。手录证据不计入核验率。\n"))
                .append(rules.isEmpty() ? reportText("第 6 步规范未就绪或两种角色的依赖不一致，请核对所选规范及两种角色的摘录。")
                        : reportText("第 6 步规范版本  ") + rules.substring(0, 12))
                .append(reportText("  ·  稿源摘要  ")).append(snapshot.digest, 0, 12)
                .append("\n\n").append(SourceEvidence.report(index, saved)).append("\n\n");
        var blind = BlindGaps.preview(paperId, snapshot.digest, index);
        inventory(out, index, blind.inventory());
        out.append("\n\n").append(blind.text());
        if (edition > 1) {
            out.append(reportText("\n\n与第 ")).append(edition - 1).append(reportText(" 版对照  ·  新版需逐项重核\n"));
            try {
                var prior = selected(notebook, paperId, edition - 1);
                if (prior.notes != snapshot.notes) out.append(reportText("稿件格式已变化，行列可能无法直接比较。\n"));
                out.append(ReferenceChanges.report(prior.index, index, prior.source, snapshot.source));
                try {
                    String old = ReferenceLedger.read(profile, paperId, edition - 1, prior.digest);
                    if (!old.isBlank()) out.append('\n').append(SourceEvidence.recheck(prior.index, old, index));
                } catch (IOException | IllegalArgumentException unavailable) {
                    out.append(reportText("\n前版证据无法读取，请在前版中核对原始记录。"));
                }
            } catch (IOException unreadable) {
                out.append(reportText("前版稿源无法核对，无法比较变化。"));
            }
        }
        return out.toString();
    }

    private static String at(Location point) {
        return "L" + point.line() + ":" + point.column();
    }

    private static void inventory(StringBuilder out, Report index, Inventory candidates) {
        var first = new HashMap<String, Location>();
        var duplicates = new HashSet<String>();
        for (var entry : index.entries()) {
            if (first.putIfAbsent(entry.key(), entry.location()) != null) duplicates.add(entry.key());
        }
        var citations = index.citations();
        var totals = new HashMap<String, Integer>();
        var seen = new HashMap<String, Integer>();
        for (var cite : citations) {
            if (!cite.bibliographyOnly()) totals.merge(cite.key(), 1, Integer::sum);
        }
        long requests = citations.stream().filter(BibliographyIndex.Citation::bibliographyOnly).count();
        out.append(reportText("正文引用 ")).append(citations.size() - requests).append(reportText(" 处，单列书目请求 "))
                .append(requests).append(reportText(" 处，文内书目 ")).append(index.entries().size()).append(reportText(" 条。"))
                .append(reportText("\n缺少定义 ")).append(index.unresolved().size()).append(reportText(" 处，重复键 "))
                .append(duplicates.size()).append(reportText(" 个，正文未引 ")).append(index.uncited().size()).append(reportText(" 条。"));
        if (index.incomplete()) {
            out.append(reportText("\n有 ")).append(index.issues().size()).append(reportText(" 处未完整解析，请从 "))
                    .append(at(index.issues().getFirst().location())).append(reportText(" 开始核对。"));
        }
        if (candidates != null && (!index.entries().isEmpty() || citations.size() > requests)) {
            out.append(reportText("\n本版候选编号  R 表示书目，C 表示正文位置。一个位置有多条主张时请拆行，正式核验另行编号。"));
        }
        int body = 0;
        for (int i = 0; i < Math.min(SHOWN, citations.size()); i++) {
            var cite = citations.get(i);
            var location = first.get(cite.key());
            out.append("\n");
            if (candidates != null && !cite.bibliographyOnly()) {
                var row = candidates.citations().get(body++);
                out.append(row.id());
                if (!row.reference().isEmpty()) out.append(" → ").append(row.reference());
            } else {
                out.append(i + 1);
            }
            out.append("  ").append(at(cite.keyAt()));
            if (cite.bibliographyOnly()) out.append(reportText("  单列书目"));
            else if (totals.get(cite.key()) > 1) {
                out.append(reportText("  同键第 ")).append(seen.merge(cite.key(), 1, Integer::sum))
                        .append('/').append(totals.get(cite.key())).append(reportText(" 处"));
            }
            if (cite.bibliographyOnly() && "*".equals(cite.key())) out.append(reportText("  全部条目"));
            else if (location == null) out.append(reportText("  主稿未见书目"));
            else if (duplicates.contains(cite.key())) out.append(reportText("  定义重复，首处 ")).append(at(location));
            else out.append(reportText("  →  书目 ")).append(at(location));
        }
        if (citations.size() > SHOWN) out.append(reportText("\n这里只列前 ")).append(SHOWN).append(reportText(" 处。"));
        if (candidates != null) {
            for (int i = 0; i < Math.min(SHOWN, candidates.references().size()); i++) {
                var row = candidates.references().get(i);
                out.append('\n').append(row.id()).append("  ");
                if (!row.present()) {
                    out.append(reportText("缺失书目占位，请核对文献库。"));
                    continue;
                }
                var entry = index.entries().get(i);
                out.append(at(entry.location()));
                if (duplicates.contains(entry.key())) out.append(reportText("  定义重复，暂不关联正文。"));
                else if (!totals.containsKey(entry.key())) out.append(reportText("  正文未引，请核对遗漏引用或独立阅读依据。"));
                else out.append(reportText("  正文引用 ")).append(totals.get(entry.key())).append(reportText(" 处"));
            }
            if (candidates.references().size() > SHOWN) out.append(reportText("\n这里只列前 ")).append(SHOWN).append(reportText(" 条书目。"));
        }
        index.duplicates().stream().limit(SHOWN).forEach(entry ->
                out.append(reportText("\n重复定义  ")).append(at(entry.location())));
    }
}
