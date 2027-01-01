package com.xenoamess.cyan_potion.laevateinn.preprints;

import static com.xenoamess.cyan_potion.laevateinn.ReportText.reportText;

import com.xenoamess.cyan_potion.laevateinn.identity.IdentityBook;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient.Site;
import com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient.Metadata;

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
    private static final String BYLINE = "请重新核对本版正文署名。作者、顺序、已选机构和 ORCID 须与本版署名一致。";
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
            var paper = notebook.store().open(id);
            if (local.startsWith(paper.directory().getParent().toRealPath())) {
                throw new IOException(BLOCKED);
            }
            String hash = PreprintPdf.digest(notebook, id, edition);
            String saved = ReleaseDraft.read(local, id, edition, hash);
            // The PDF can survive a source replacement. Only an explicit edition binding matters,
            // never the live identity card. Keep all identity fields out of the editor and draft.
            String source = digest(notebook.store().readVersion(id, edition));
            String byline = new IdentityBook(local).snapshot(id, edition).preview();
            String stamp = STAMP + digest(source + "\0" + byline) + "\n";
            // Appending an edition expires an open editor without invalidating the saved historical draft.
            String binding = digest(local + "\0" + id + "\0" + edition + "\0" + paper.versions().size()
                    + "\0" + hash + "\0" + stamp + saved);
            String warning = saved.isEmpty() || saved.startsWith(stamp) ? "" : REVIEW;
            return new Draft(hash, saved, stamp, "# 第 " + edition + " 版 · 本地草稿。" + warning
                    + "站点填沙盒或正式站。本机账号填本地标识，准备资料时可留空。请勿填写令牌。\n"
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

    /** Private account selection. No credential or permission to publish. */
    public record Destination(Site site, String account) {
        @Override public String toString() { return "Destination[" + site + "]"; }
    }

    /** The only public material on the native confirmation screen. Never include this in chat or MCP state. */
    public record Publication(Destination destination, Metadata metadata, Path pdf, String sha256, int size,
                              String binding) {
        @Override public String toString() { return "Publication[" + destination.site() + "]"; }
    }

    /** Read the destination from the saved form, including while public metadata is incomplete. */
    public static Destination destination(Notebook notebook, String id, int edition, Path profile) throws IOException {
        return destination(Draft.load(notebook, id, edition, profile).entry());
    }

    private static Destination destination(Entry entry) throws IOException {
        if (entry.account.isBlank()) throw new IOException("请先在「填写信息」选择站点、填写本机账号标识并保存。");
        return new Destination(entry.site, entry.account);
    }

    /** Bind the reviewed public fields to the PDF, source, byline and local form. No network operation. */
    public static Publication publication(Notebook notebook, String id, int edition, Path profile) throws IOException {
        var publication = archived(notebook, id, edition, profile);
        if (notebook.store().open(id).versions().size() != edition) {
            throw new IOException("请打开本篇带有研究记录的最新归档稿件。");
        }
        return publication;
    }

    /** Reconstruct an existing record for read-only recovery. Never authorizes a new release. */
    public static Publication archived(Notebook notebook, String id, int edition, Path profile) throws IOException {
        var draft = Draft.load(notebook, id, edition, profile);
        if (draft.needsReview()) throw new IOException(REVIEW);
        var entry = draft.entry();
        var account = destination(entry);
        var metadata = entry.fields.metadata().orElseThrow(() -> new IOException(entry.fields.summary()));
        if (notebook.kind(id) == Notebook.Kind.IMPORTED) {
            throw new IOException("请打开本篇带有研究记录的最新归档稿件。");
        }
        if (notebook.draft(id, edition).isPresent() && !notebook.articleBuildVerified(id, edition)) {
            throw new IOException("笔记预览不能直接发布。请先归档正式编译的主稿与 PDF。");
        }
        checkAuthors(new IdentityBook(profile).snapshot(id, edition), metadata);
        var pdf = inspectPdf(notebook, id, edition, draft, entry.fields);
        if (!pdf.clear()) throw new IOException(pdf.summary());
        Path file = notebook.store().pdf(id, edition).orElseThrow(() -> new IOException(BLOCKED));
        if (!draft.equals(Draft.load(notebook, id, edition, profile))) throw new IOException(REVIEW);
        return new Publication(account, metadata, file, pdf.sha256(), pdf.size(), digest(draft.header));
    }

    // Do not infer a byline from the active identity. Only the frozen choices constrain this edition.
    private static void checkAuthors(IdentityBook.Snapshot byline, Metadata metadata) throws IOException {
        if (byline.anonymous()) return;
        if (byline.authors().size() != metadata.authors().size()) throw new IOException(BYLINE);
        for (int i = 0; i < metadata.authors().size(); i++) {
            var archived = byline.authors().get(i);
            var author = metadata.authors().get(i);
            if (!sameName(archived.get("英文署名"), author.name())
                    || archived.containsKey("机构") && !archived.get("机构").equals(author.affiliation())
                    || archived.containsKey("ORCID") && !archived.get("ORCID").equals("https://orcid.org/" + author.orcid())) {
                throw new IOException(BYLINE);
            }
        }
    }

    // Ignore spacing around the separator only. Neither name is rewritten for publication.
    private static boolean sameName(String archived, String entered) {
        String[] parts = entered.split(",", 2);
        String family = ReleaseMetadata.strip(parts[0]), given = ReleaseMetadata.strip(parts[1]);
        String[] original = archived.split(",", 2);
        if (original.length == 2) {
            return family.equals(ReleaseMetadata.strip(original[0])) && given.equals(ReleaseMetadata.strip(original[1]));
        }
        String name = ReleaseMetadata.strip(archived);
        return name.equals(given + " " + family) || name.equals(family + " " + given);
    }

    /** Summarize local checks without returning the author's fields, local path or account. */
    public static String report(Notebook notebook, String paperId, int edition, Path gameHome, Path profile)
            throws IOException {
        try {
            var draft = Draft.load(notebook, paperId, edition, profile);
            if (draft.needsReview()) return reportText(HEADING) + reportText(REVIEW);
            return inspect(notebook, paperId, edition, gameHome, profile, draft, draft.entry());
        } catch (IOException | IllegalArgumentException | SecurityException failure) {
            return reportText(HEADING) + reportText(BLOCKED);
        }
    }

    // Keep the local export independent of site credentials and publication history. A new
    // edition contributes its own title and explicit abstract, never an old author's approval.
    static String localReview(Notebook book, String id, int edition, Path profile) throws IOException {
        var source = book.draft(id, edition);
        StringBuilder text = new StringBuilder("第 ").append(edition)
                .append(" 版预印本草稿 · 仅供本机核对，未授权上传或发布。\n");
        if (source.isPresent()) {
            var paper = source.get();
            text.append("本版题名  ").append(paper.title()).append('\n')
                    .append("本版摘要  ").append(paper.abstractText().isBlank() ? "待补充" : paper.abstractText()).append('\n');
            if (!book.articleBuildVerified(id, edition)) text.append(PREVIEW);
        }
        text.append(research(book, id)).append('\n')
                .append("公开前仍须另行核对正式稿、作者及授权、许可、AI 披露、引用回执和附件。\n");
        try {
            var draft = Draft.load(book, id, edition, profile);
            if (draft.needsReview()) return text.append(REVIEW).toString();
            var fields = draft.entry().fields;
            text.append(inspectPdf(book, id, edition, draft, fields).summary()).append('\n');
            if (source.isPresent()) text.append(DraftComparison.report(source.get(), fields));
            return text.append(fields.summary()).append("\n\n本版已填的拟公开字段\n").append(fields.form()).toString();
        } catch (IOException | IllegalArgumentException unavailable) {
            if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException();
            return text.append("本机拟公开字段或署名待核，未附元数据表单。\n").toString();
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
                    + fields.summary() + "\n" + (notebook.draft(paperId, edition).isPresent()
                    && !notebook.articleBuildVerified(paperId, edition) ? PREVIEW : "")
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
        var source = notebook.draft(id, edition);
        String note = source.isEmpty() ? "" : (notebook.articleBuildVerified(id, edition)
                ? reportText("本版主稿与 PDF 已有匹配的本机构建记录。\n") : reportText(PREVIEW))
                + DraftComparison.report(source.orElseThrow(), fields);
        return reportText(HEADING) + reportText("第 ") + edition + reportText(" 版 · 仅主稿 main.pdf · ") + pdf.size()
                + reportText(" 字节\nSHA-256 ") + pdf.sha256() + "\n" + pdf.summary() + "\n" + note
                + fields.summary() + "\n"
                + ReleaseHistory.report(profile, id, edition, draft.hash, entry.account, entry.site) + "\n"
                + research(notebook, id) + "\n" + rules(home, profile)
                + reportText("\n公开前还需核对正文与图像、作者贡献及依据、全体作者授权、材料权利和目标期刊政策。")
                + reportText("\n本页不验证账号、许可适用性或发表资格。预印本不计入期刊录用。");
    }

    private static String research(Notebook notebook, String paperId) throws IOException {
        if (notebook.kind(paperId) == Notebook.Kind.IMPORTED) {
            return reportText("只读导入件。未核对著作权、研究贡献和本版引用。");
        }
        var task = notebook.run(paperId);
        if (task.isEmpty()) return reportText("缺少研究记录。本机形式化和本版引用均未核实。");
        var run = task.get();
        String skipped = run.skipped().isEmpty() ? "" : reportText(" · 已跳过步骤 ") + run.skipped().stream().sorted().toList();
        return reportText("本篇研究记录 · 当前第 ") + run.step() + reportText(" 步") + skipped
                + reportText("\n本机形式化") + evidence(run, 4) + reportText("。参考文献") + evidence(run, 6)
                + reportText("。\n历史记录未与本版 PDF 逐项比对。公开前请复核本版的全量引用回执。");
    }

    private static String evidence(ResearchRun run, int step) {
        for (var event : run.history().reversed()) {
            if (event.action() == ResearchRun.Action.DERIVE) break;
            if (event.step() != step) continue;
            if (event.action() == ResearchRun.Action.SKIP) return reportText("已跳过");
            if (event.action() == ResearchRun.Action.PASS && event.report() != null
                    && event.report().gaps(step).isEmpty()) return reportText("有历史通过回执");
            if (event.report() != null) break;
        }
        return reportText("待核实");
    }

    private static String rules(Path home, Path profile) {
        try {
            var snapshot = RuleLoader.selected(home, profile).snapshot("zenodo_preprint", RuleLoader.Role.COORDINATOR);
            if (snapshot.privateSource()) return reportText("本机预印本规范 · 已核准私人摘录");
            return reportText("本机预印本规范 · 版本 ") + snapshot.digest().substring(0, 12);
        } catch (IOException | SecurityException failure) {
            return reportText("预印本规范未就绪。请检查当前规范库的发布清单、引用规则与私人摘录核准。");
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
