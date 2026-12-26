package com.xenoamess.cyan_potion.laevateinn.preprints;

import com.xenoamess.cyan_potion.laevateinn.identity.IdentityBook;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient.Site;

import java.io.IOException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Offline preparation of a single archived preprint. No network client or credential is needed. */
public final class PreprintDesk {
    private static final String PREVIEW = "这是笔记生成的纯文本预览，需另行核对正式编译稿。\n";
    private static final String SITE = "站点=";
    private static final String ACCOUNT = "本机账号=";
    private static final String REVIEW = "请重新核对本版正文、署名与公开字段后保存。";
    private static final String BLOCKED = "无法核对本版 PDF 或本机草稿，请检查所选存档、文件摘要和档案权限。";
    private static final String HEADING = "Zenodo 预印本 · 本次仅准备本机草稿，未上传或公开\n";

    private PreprintDesk() { }

    private record Entry(Site site, String account, ReleaseMetadata fields) {
        static Entry parse(String value, boolean fromArchive) {
            if (value.isEmpty()) return new Entry(Site.SANDBOX, "", ReleaseMetadata.parse(""));
            String[] parts = value.split("\n", 3);
            if (parts.length != 3 || !parts[0].startsWith(SITE) || !parts[1].startsWith(ACCOUNT)) {
                throw new IllegalArgumentException("请保留站点、本机账号和元数据。");
            }
            Site site = switch (parts[0].substring(SITE.length()).strip()) {
                case "正式站" -> Site.PRODUCTION;
                case "沙盒" -> Site.SANDBOX;
                default -> throw new IllegalArgumentException("站点请填沙盒或正式站。");
            };
            String name = parts[1].substring(ACCOUNT.length()).strip();
            if (name.startsWith("sk-") || !name.matches("[\\p{L}0-9_-]{0,24}|[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}")) {
                throw new IllegalArgumentException("本机账号可留空，只填账号的本地标识。请勿输入令牌。");
            }
            var fields = fromArchive ? ReleaseMetadata.read(parts[2]) : ReleaseMetadata.parse(parts[2]);
            // Validate the exact form the player will reopen before replacing a working draft.
            if (!fromArchive) ReleaseMetadata.parse(fields.form());
            return new Entry(site, name, fields);
        }

        String format() {
            return SITE + (site == Site.SANDBOX ? "沙盒" : "正式站") + "\n" + ACCOUNT + account + "\n" + fields.form();
        }

        @Override public String toString() { return "Preprint[" + site + "]"; }
    }

    // A stale dialog must fail even for identical PDFs held by different papers.
    private record Draft(String hash, String saved, String stamp, String header) {
        private static final String STAMP = "核对摘要=";

        static Draft load(Notebook notebook, String id, int edition, Path profile) throws IOException {
            if (edition < 1) throw new IOException(BLOCKED);
            Path local = profile.toAbsolutePath().normalize();
            if (local.startsWith(notebook.store().open(id).directory().getParent().toRealPath())) {
                throw new IOException(BLOCKED);
            }
            String hash = PreprintPdf.digest(notebook, id, edition);
            String saved = ReleaseDraft.read(local, id, edition, hash);
            // The PDF can survive a source replacement. Only an explicit edition binding matters,
            // never the live identity card. Keep all identity fields out of the editor and draft.
            String source = digest(notebook.store().readVersion(id, edition));
            String byline = new IdentityBook(local).snapshot(id, edition).preview();
            String stamp = STAMP + digest(source + "\0" + byline) + "\n";
            String binding = digest(local + "\0" + id + "\0" + edition + "\0" + hash + "\0" + stamp + saved);
            String warning = saved.isEmpty() || saved.startsWith(stamp) ? "" : REVIEW;
            return new Draft(hash, saved, stamp, "# 第 " + edition + " 版 · 本地草稿。" + warning
                    + "站点填沙盒或正式站。本机账号只查历史，可留空。\n"
                    + "# 请保留本行和上一行。绑定 " + binding + "\n");
        }

        boolean needsReview() { return !saved.isEmpty() && !saved.startsWith(stamp); }

        // Forms written before source binding remain recoverable in the private editor.
        Entry entry() {
            String form = saved.startsWith(STAMP) ? saved.substring(saved.indexOf('\n') + 1) : saved;
            return Entry.parse(form, true);
        }

        @Override public String toString() { return "Draft[" + hash + "]"; }
    }

    /** Summarize local checks without returning the author's fields, local path or account. */
    public static String report(Notebook notebook, String paperId, int edition, Path gameHome, Path profile)
            throws IOException {
        try {
            var draft = Draft.load(notebook, paperId, edition, profile);
            if (draft.needsReview()) return HEADING + REVIEW;
            return inspect(notebook, paperId, edition, gameHome, profile, draft, draft.entry());
        } catch (IOException | IllegalArgumentException | SecurityException failure) {
            return HEADING + BLOCKED;
        }
    }

    /**
     * Prepare a candidate for manual review using only fixed status labels and counts. Never copy free
     * text, publication history, account identifiers or the PDF fingerprint into the discussion.
     *
     * @param notebook selected collection
     * @param paperId selected manuscript
     * @param edition exact archived edition
     * @param gameHome unused application directory
     * @param profile player profile holding the saved form
     * @return edition-specific local checks, or empty text if unavailable
     * @throws IOException if the local archive cannot be inspected
     */
    public static String excerpt(Notebook notebook, String paperId, int edition, Path gameHome, Path profile)
            throws IOException {
        if (paperId == null || paperId.isBlank() || edition < 1) return "";
        try {
            var draft = Draft.load(notebook, paperId, edition, profile);
            if (draft.saved.isEmpty() || draft.needsReview()) return "";
            var fields = draft.entry().fields;
            if (fields.form().equals(ReleaseMetadata.blank())) return "";
            var pdf = inspectPdf(notebook, paperId, edition, draft, fields);
            return "预印本草稿 · 第 " + edition + " 版 · 仅本机预检，未核实公开状态。\n"
                    + fields.summary() + "\n" + (notebook.draft(paperId, edition).isPresent() ? PREVIEW : "")
                    + pdf.summary();
        } catch (IOException | IllegalArgumentException | SecurityException unavailable) {
            return "";
        }
    }

    /** Populate the native editor only. This form can contain personal author information. */
    public static String template(Notebook notebook, String paperId, int edition, Path gameHome, Path profile)
            throws IOException {
        try {
            var draft = Draft.load(notebook, paperId, edition, profile);
            return draft.header + draft.entry().format();
        } catch (IOException | IllegalArgumentException | SecurityException failure) {
            throw new IOException(BLOCKED);
        }
    }

    /** Save only local form fields. A refusal is returned as a player-readable report. */
    public static String save(Notebook notebook, String paperId, int edition, Path gameHome, Path profile,
                              String form) throws IOException {
        try {
            var draft = Draft.load(notebook, paperId, edition, profile);
            String input = form == null ? "" : form.replace("\r\n", "\n");
            if (!input.startsWith(draft.header) || input.substring(draft.header.length()).isBlank()) {
                return "未保存。稿件、档案或草稿已变化，或绑定行缺失。请重新打开本版表单。";
            }
            Entry entry;
            try {
                entry = Entry.parse(input.substring(draft.header.length()), false);
            } catch (IllegalArgumentException invalid) {
                return "未保存。" + invalid.getMessage();
            }
            String summary = inspect(notebook, paperId, edition, gameHome, profile, draft, entry);
            if (!draft.equals(Draft.load(notebook, paperId, edition, profile))) throw new IOException(BLOCKED);
            ReleaseDraft.save(profile, paperId, edition, draft.hash, draft.saved, draft.stamp + entry.format());
            return "已保存本版预印本草稿。\n" + summary;
        } catch (IOException | IllegalArgumentException | SecurityException failure) {
            return "未保存。" + BLOCKED;
        }
    }

    private static PreprintPdf inspectPdf(Notebook notebook, String id, int edition, Draft draft,
                                          ReleaseMetadata fields) throws IOException {
        // The fields already entered can be checked even while disclosure or licensing is incomplete.
        var pdf = PreprintPdf.inspect(notebook, id, edition, fields.authors(),
                fields.title(), fields.abstractText(), fields.keywords());
        if (!pdf.sha256().equals(draft.hash)) throw new IOException(BLOCKED);
        return pdf;
    }

    private static String inspect(Notebook notebook, String id, int edition, Path home, Path profile,
                                  Draft draft, Entry entry) throws IOException {
        var fields = entry.fields;
        var pdf = inspectPdf(notebook, id, edition, draft, fields);
        String note = notebook.draft(id, edition)
                .map(source -> PREVIEW + DraftComparison.report(source, fields)).orElse("");
        return HEADING + "第 " + edition + " 版 · 仅主稿 main.pdf · " + pdf.size()
                + " 字节\nSHA-256 " + pdf.sha256() + "\n" + pdf.summary() + "\n" + note
                + fields.summary() + "\n"
                + ReleaseHistory.report(profile, id, edition, draft.hash, entry.account, entry.site) + "\n"
                + research(notebook, id) + "\n" + rules(home)
                + "\n公开前还需核对正文与图像、作者贡献及依据、全体作者授权、材料权利和目标期刊政策。"
                + "\n本页不验证账号、许可适用性或发表资格。预印本不计入期刊录用。";
    }

    private static String research(Notebook notebook, String paperId) throws IOException {
        if (notebook.kind(paperId) == Notebook.Kind.IMPORTED) {
            return "只读导入件。未核对著作权、研究贡献和本版引用。";
        }
        var task = notebook.run(paperId);
        if (task.isEmpty()) return "缺少研究记录。本机形式化和本版引用均未核实。";
        var run = task.get();
        String skipped = run.skipped().isEmpty() ? "" : " · 已跳过步骤 " + run.skipped().stream().sorted().toList();
        return "本篇研究记录 · 当前第 " + run.step() + " 步" + skipped
                + "\n本机形式化" + evidence(run, 4) + "。参考文献" + evidence(run, 6)
                + "。\n历史记录未与本版 PDF 逐项比对。公开前请复核本版的全量引用回执。";
    }

    private static String evidence(ResearchRun run, int step) {
        for (var event : run.history().reversed()) {
            if (event.action() == ResearchRun.Action.DERIVE) break;
            if (event.step() != step) continue;
            if (event.action() == ResearchRun.Action.SKIP) return "已跳过";
            if (event.action() == ResearchRun.Action.PASS && event.report() != null
                    && event.report().gaps(step).isEmpty()) return "有历史通过回执";
            if (event.report() != null) break;
        }
        return "待核实";
    }

    private static String rules(Path home) {
        try {
            Path root = home.toRealPath().resolve("math_research_public");
            if (!root.equals(root.toRealPath())) throw new IOException();
            var snapshot = new RuleLoader(root).snapshot("zenodo_preprint", RuleLoader.Role.COORDINATOR);
            return "本机预印本规范 · 版本 " + snapshot.digest().substring(0, 12);
        } catch (IOException | SecurityException failure) {
            return "预印本规范未就绪。请检查 math_research_public 中的发布清单与引用规则。";
        }
    }

    private static String digest(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }
}
