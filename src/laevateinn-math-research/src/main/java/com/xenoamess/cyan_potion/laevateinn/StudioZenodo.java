package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.autopilot.ProofStage;
import com.xenoamess.cyan_potion.laevateinn.formalization.Formalization;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ReferenceStage;
import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage.Context;
import com.xenoamess.cyan_potion.laevateinn.identity.IdentityBook;
import com.xenoamess.cyan_potion.laevateinn.lesson.LessonBook;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.OutboundMaterial;
import com.xenoamess.cyan_potion.laevateinn.preprints.PreprintDesk;
import com.xenoamess.cyan_potion.laevateinn.preprints.ResearchSupplement;
import com.xenoamess.cyan_potion.laevateinn.preprints.PreprintDesk.Publication;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.SubmissionHistory;
import com.xenoamess.cyan_potion.laevateinn.publication.PublicationJournal;
import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient;
import com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient.Receipt;
import com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient.Site;
import com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient.Stage;

import java.awt.Desktop;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.io.IOException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.BreakIterator;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Native-only publication. The game canvas, assistant excerpts and automation receive no private form fields. */
final class StudioZenodo {
    private static final String MISSING = "请先在「填写信息」选择站点、填写本机账号标识并保存。";
    private static final String CHANGED = "稿件、规范、证据或账号已变化，请重新核对发布预览。";
    private static final String INCOMPLETE = "请先核对本版正式 PDF、公开元数据、署名和第 6 步引用回执。";
    private static final String INTERRUPTED = "操作未能完成。请在预印本预检中核对已有草稿和发布记录，勿重复提交。";
    private static final String THREAD_CHANGED = "预印本对话已变化或无法核对，请重新打开后再确认。";
    private static final String RIGHTS = "我已逐页核对正文、图片和作者，取得全体作者授权，确认材料权利、许可、AI 披露与期刊政策，接受已列风险。";

    private StudioZenodo() {}

    @FunctionalInterface
    interface SettingsPrompt {
        String manage(Site site, String account, ZenodoCredentials.Guard guard) throws IOException;
    }

    /** A settings visit has no implicit author, paper or publication destination. */
    static void settings(ResearchSession s, Path profile) throws IOException {
        if (s.screen != ResearchSession.Screen.SETTINGS || !s.progress.isEmpty()) return;
        var visit = new Object();
        s.zenodoSettingsVisit = visit;
        var identity = new IdentityBook(profile);
        // Hold only a fingerprint. A second window can change the active card during a connection test.
        String stamp = identityStamp(identity);
        ZenodoCredentials.Guard guard = () -> {
            if (!stamp.equals(identityStamp(identity)) || s.zenodoSettingsVisit != visit) {
                throw new Notice("已切换页面或身份，请重新打开 Zenodo 令牌设置。");
            }
        };
        s.editFields("Zenodo 站点与本机账号  ·  请勿在这里输入令牌", """
                # 站点填「沙盒」或「正式站」。两站的令牌分别管理，仅在本次游戏中有效。
                # 本机账号填自定标识，如 lab01。预印本表单也要填相同的站点与标识。
                # 确认后，在独立密码框中管理令牌。这里不会上传论文或授权发布。
                站点=沙盒
                本机账号=""", form -> {
            if (!s.progress.isEmpty()) return;
            PreprintDesk.Destination target;
            try {
                guard.check();
                target = settingsTarget(form);
                s.zenodoCredentials.revision(target.site(), target.account());
            } catch (IOException invalid) {
                s.message = safe(invalid, "请核对本机身份和账号标识，勿填令牌。");
                return;
            }
            s.async("请在独立密码框中核对 Zenodo 站点和账号…", () -> {
                String message;
                try {
                    message = s.zenodoSettingsPrompt.manage(target.site(), target.account(), guard);
                } catch (IOException failure) {
                    message = failure.getMessage();
                }
                String result = message;
                return () -> {
                    if (s.zenodoSettingsVisit != visit) return;
                    s.zenodoSettingsVisit = null;
                    s.message = result;
                };
            });
        });
    }

    private static String identityStamp(IdentityBook identity) throws IOException {
        try {
            return digest(identity.template().getBytes(UTF_8));
        } catch (IOException failure) {
            throw new Notice("无法核对当前身份，请检查本机身份卡后重新打开。");
        }
    }

    private static PreprintDesk.Destination settingsTarget(String form) throws IOException {
        var rows = form.lines().filter(row -> !row.startsWith("#") && !row.isBlank()).toList();
        if (rows.size() != 2 || !rows.getLast().startsWith("本机账号=")) {
            throw new Notice("请依次填写站点与本机账号，令牌只填在下一步的密码框。");
        }
        var site = switch (rows.getFirst().strip()) {
            case "站点=沙盒" -> Site.SANDBOX;
            case "站点=正式站" -> Site.PRODUCTION;
            default -> throw new Notice("站点请填沙盒或正式站。");
        };
        return new PreprintDesk.Destination(site, rows.getLast().substring("本机账号=".length()).strip());
    }

    static void request(ResearchSession s, Path home, Path profile) throws IOException {
        request(s, home, profile, () -> {});
    }

    static void request(ResearchSession s, Path home, Path profile, Runnable refresh) throws IOException {
        var selection = new Selection(s.notebook, s.paper.id(), s.edition, home, profile, s.zenodoCredentials);
        request(s, selection, null, null, refresh);
    }

    static void editDataFiles(ResearchSession s, BooleanSupplier visible, Consumer<List<Path>> confirm) {
        s.picker.open("预印本附件", List.of("只用本版归档材料", "添加公开数据文件…"), 0,
                458, 286, 388, 44, index -> {
                    if (!visible.getAsBoolean()) return;
                    if (index == 0) {
                        confirm.accept(List.of());
                        return;
                    }
                    s.editPath("添加公开数据", "", StudioPathPicker.Kind.DATA_FILES, value -> {
                        if (value == null || !visible.getAsBoolean()) return;
                        var files = value.lines().map(Path::of).toList();
                        if (files.isEmpty() || files.stream().anyMatch(path -> !path.isAbsolute())) {
                            s.message = "请选择本机数据文件。";
                            return;
                        }
                        confirm.accept(files);
                    });
                });
    }

    private static void request(ResearchSession s, Selection selection, Conversation previous, List<Path> data,
                                Runnable refresh) {
        var paper = s.paper;
        var report = s.report;
        BooleanSupplier visible = () -> s.screen == ResearchSession.Screen.REPORT && s.report == report
                && s.paper == paper && s.notebook == selection.book && s.edition == selection.edition;
        s.async("核对本版归档、引用回执与本机发布日志，尚未联网…", () -> {
            Conversation conversation;
            Preview preview;
            try {
                // Adding public data opens a second dialog. Only the initial request captures the log head.
                conversation = previous == null ? new Conversation(selection, selection.home) : previous;
                preview = selection.preview(data);
            } catch (IOException | IllegalArgumentException invalid) {
                String notice = safe(invalid, INCOMPLETE);
                return () -> s.message = notice;
            }
            return () -> {
                if (!visible.getAsBoolean()) return;
                if (preview.fresh() && data == null) {
                    editDataFiles(s, visible, files -> request(s, selection, conversation, files, refresh));
                    return;
                }
                s.edit(preview.caption(), preview.form(), form -> {
                    if (!visible.getAsBoolean()) {
                        s.message = CHANGED;
                        return;
                    }
                    if (preview.verified()) {
                        s.async("正在核对本机稿件与发布记录…", () -> {
                            try {
                                String result = preview.openRecord(form);
                                return () -> s.message = result;
                            } catch (IOException | RuntimeException failure) {
                                String notice = safe(failure, "无法打开或复制本版记录，请重新核对。");
                                return () -> s.message = notice;
                            }
                        });
                        return;
                    }
                    s.async(preview.fresh() ? "正在核对本次公开授权，请勿重复操作…"
                            : "只读核对原记录，不重复创建或发布…", () -> {
                        String result = conversation.execute(preview, form);
                        return () -> {
                            if (visible.getAsBoolean()) {
                                s.report = result;
                                s.reportPage = 0;
                                s.reportTitle = "Zenodo 预印本";
                                s.message = "请核对本次处理结果。预印本不计入期刊录用。";
                                refresh.run();
                            } else {
                                s.message = "请回到原稿件的预印本预检查看记录。";
                            }
                        };
                    });
                });
            };
        });
    }

    private static String safe(Exception error, String fallback) {
        if (error instanceof Notice || error instanceof ZenodoClient.RouteUnavailable) return error.getMessage();
        String message = error.getMessage();
        if (message != null && message.matches("Zenodo HTTP [0-9]{3}，[^\\r\\n]{1,30}。")) return message + fallback;
        if (message != null && message.matches("Zenodo 回读的[\\p{IsHan} A-Z、]{1,30}与预览不符，请核对远端记录。")) {
            return message;
        }
        return fallback;
    }

    private static final class Notice extends IOException {
        private static final long serialVersionUID = 1L;
        Notice(String message) { super(message); }
    }

    /** Never copy the private report, remote metadata or exception text into the conversation. */
    private enum AttachmentNote {
        NONE(""),
        EMPTY("只读核对时，原草稿尚无附件。"),
        MISSING_SUPPLEMENT("只读核对时，原草稿仅有本版主 PDF，缺少 research.zip。"),
        MISMATCH("附件校验结果与本次预览不符。");

        private final String text;

        AttachmentNote(String text) { this.text = text; }
    }

    private record Reply(String report, Receipt receipt, AttachmentNote attachments) {
        Reply(String report, Receipt receipt) { this(report, receipt, AttachmentNote.NONE); }

        @Override public String toString() { return "ZenodoReply"; }
    }

    static final class Conversation {
        private final Selection selection;
        private final Path installation;
        private UUID head;
        private boolean started;

        Conversation(Selection selection, Path installation) throws IOException {
            this.selection = selection;
            this.installation = installation;
            head = latest();
        }

        private UUID latest() throws IOException {
            try {
                return SubmissionHistory.readPreprints(installation, selection.book.collection(), selection.id).head();
            } catch (IOException unavailable) {
                throw new Notice(THREAD_CHANGED);
            }
        }

        private void check() throws IOException {
            if (!Objects.equals(head, latest())) throw new Notice(THREAD_CHANGED);
        }

        private void append(String kind, String text) throws IOException {
            try {
                head = SubmissionHistory.appendPreprint(installation, selection.book.collection(), selection.id,
                        head, selection.edition, kind, text).head();
            } catch (IOException unavailable) {
                throw new Notice(THREAD_CHANGED);
            }
        }

        private void begin(Preview preview) throws IOException {
            String site = "Zenodo " + preview.site();
            if (preview.fresh()) append("APPROVED", "作者已核对材料并授权本次公开到 " + site + "。");
            else append("PUBLISH", "正在只读核对 " + site + " 的原记录，不上传或发布。");
            started = true;
        }

        String execute(Preview preview, String input) {
            if (selection != preview.selection || started) return CHANGED;
            Reply result;
            try {
                result = preview.execute(input, this);
            } catch (IOException | RuntimeException failure) {
                if (!started) return preview.failure(failure);
                // Read the durable checkpoint and save only the local receipt after cancellation.
                boolean interrupted = Thread.interrupted();
                try {
                    return finish(preview.failed(failure), true);
                } finally {
                    if (interrupted) Thread.currentThread().interrupt();
                }
            }
            return finish(result, false);
        }

        private String finish(Reply result, boolean failed) {
            try {
                String status = result.receipt == null ? "未能确认发布状态，请核对原站点，勿重复提交。"
                        : summary(result.receipt);
                append("RESULT", (failed ? "本次操作未完成。" : "") + status + result.attachments.text);
                return result.report;
            } catch (IOException unavailable) {
                return result.report + "\n本次结果未写入预印本对话，请以原站点和本机发布日志为准，勿重复提交。";
            }
        }

        private static String summary(Receipt receipt) {
            String site = receipt.site() == Site.SANDBOX ? "Zenodo 沙盒（仅测试）" : "Zenodo 正式站";
            return site + " · " + switch (receipt.stage()) {
                case CREATE_REJECTED -> "创建草稿被拒。";
                case CREATING -> "创建结果未知，请核对原草稿，勿重复创建。";
                case DRAFT -> "已有草稿，尚未确认公开。";
                case UPLOADED -> "附件已上传，尚未确认公开。";
                case PUBLISHING -> "发布结果待确认，请只读核对原记录。";
                case PENDING -> "已受理，等待公开记录与 DOI 核验。";
                case VERIFIED -> "已核验公开记录，本版 DOI " + receipt.doi()
                        + (receipt.conceptDoi().isEmpty() ? "" : "，系列 DOI " + receipt.conceptDoi()) + "。";
            };
        }
    }

    @FunctionalInterface
    interface ArchiveCheck {
        void verify(Notebook book, String id, ResearchRun.Event pass) throws IOException;
    }

    private record Prior(Receipt receipt, int size, String supplement) {}

    record Selection(Notebook book, String id, int edition, Path home, Path profile, ZenodoCredentials credentials,
                     ArchiveCheck archive) {
        Selection(Notebook book, String id, int edition, Path home, Path profile, ZenodoCredentials credentials) {
            this(book, id, edition, home, profile, credentials, ReferenceStage::verifyPublication);
        }

        @Override public String toString() { return "ZenodoSelection[v" + edition + "]"; }

        private Publication publication(boolean readOnly) throws IOException {
            try {
                return readOnly ? PreprintDesk.archived(book, id, edition, profile)
                        : PreprintDesk.publication(book, id, edition, profile);
            } catch (IOException ex) {
                String message = ex.getMessage();
                if (MISSING.equals(message)) throw new Notice(MISSING);
                if (message != null && (message.startsWith("公开元数据待补充") || message.startsWith("笔记预览不能")
                        || message.startsWith("请重新核对本版正文") || message.startsWith("PDF 待核对项包括"))) {
                    throw new Notice(message);
                }
                throw new Notice(INCOMPLETE);
            }
        }

        private PublicationJournal journal(Publication pub, int version, String hash) throws IOException {
            var target = pub.destination();
            return new PublicationJournal(profile.resolve("publications"), target.account(), target.site(),
                    id, "v" + version, hash);
        }

        private Prior previous(Publication pub) throws IOException {
            var versions = book.store().open(id).versions();
            for (int n = edition - 1; n > 0; n--) {
                byte[] pdf;
                try {
                    if (versions.get(n - 1).pdf().isEmpty()) {
                        // The shelf also omits missing registered files. Only skip a source-only
                        // edition, and still check its journal if the PDF was restored mid-scan.
                        book.store().verifyArchivedPdf(id, n);
                        if (book.store().pdf(id, n).isEmpty()) continue;
                    }
                    pdf = book.store().readPdf(id, n);
                } catch (IOException unreadable) {
                    throw new Notice("无法核对第 " + n + " 版归档 PDF。请核对原文件，缺失时从本机历史或备份恢复后重试。");
                }
                var history = journal(pub, n, digest(pdf)).history();
                if (history.isEmpty()) continue;
                var prior = history.getLast().receipt();
                if (prior.stage() == Stage.CREATE_REJECTED) continue;
                if (prior.stage() != Stage.VERIFIED) throw new Notice("前一版发布状态未确认，请先核对已有草稿或公开记录。");
                return new Prior(prior, pdf.length, history.getLast().supplementSha256());
            }
            return null;
        }

        private long token(Publication pub) throws IOException {
            var target = pub.destination();
            long generation = credentials.revision(target.site(), target.account());
            if (generation == 0) throw new Notice("请先点「配置令牌」，为本站和本机账号配置本人的 Zenodo 令牌。");
            return generation;
        }

        Preview preview() throws IOException { return preview(List.of()); }

        private ResearchSupplement supplement(List<Path> files, Evidence evidence) throws IOException {
            var installation = home.toAbsolutePath().normalize();
            for (var path : files) {
                try {
                    if (!RecoveryFiles.attributes(path).isRegularFile()) throw new IOException();
                } catch (IOException | SecurityException unavailable) {
                    throw new Notice("无法读取所选公开数据。请检查文件是否存在、路径和读取权限，再重新预览。");
                }
                if (path.startsWith(profile.toRealPath()) || path.startsWith(installation.resolve("research-workspaces"))
                        || path.startsWith(installation.resolve("runtime")) || path.startsWith(book.collection().toRealPath())) {
                    throw new Notice("请将核准公开的数据单独导出到玩家档案、论文库、工作区及运行目录之外。");
                }
            }
            try {
                return ResearchSupplement.forPublication(book, id, edition, files, evidence.proof());
            } catch (IOException invalid) {
                throw new Notice("无法核对公开附件，请检查同版稿件、证明、数据文件及隐私信息。");
            }
        }

        Preview preview(List<Path> data) throws IOException {
            boolean historical = book.store().open(id).versions().size() != edition;
            Publication pub = publication(historical);
            var journal = journal(pub, edition, pub.sha256());
            var history = journal.history();
            if (historical && history.isEmpty()) {
                throw new Notice("历史稿件仅可核对已有发布记录。未找到本版日志，请勿重复提交。");
            }
            var current = history.isEmpty() ? null : history.getLast().receipt();
            if (current != null && current.stage() == Stage.CREATE_REJECTED) {
                if (historical) throw new Notice("历史稿件仅可核对已有发布记录。本版建稿被拒，不能重新提交历史稿。");
                current = null;
            }
            boolean verified = current != null && current.stage() == Stage.VERIFIED;
            return new Preview(this, pub, verified ? 0 : token(pub), journal, history, current,
                    verified ? null : previous(pub), current == null ? evidence(pub) : null,
                    current == null && data != null ? List.copyOf(data) : null);
        }

        private Evidence evidence(Publication pub) throws IOException {
            var run = book.run(id).orElseThrow(() -> new Notice(INCOMPLETE));
            if (run.pending() != null) throw new Notice("本篇还有未结请求，请先核对研究进度。");
            String revision = LessonBook.revision(book.store(), id);
            var loader = RuleLoader.selected(home, profile);
            String selection, release, rules;
            try {
                selection = loader.selectionRevision();
                release = loader.snapshot("zenodo_preprint", RuleLoader.Role.COORDINATOR).digest();
                rules = loader.snapshot(6, RuleLoader.Role.COORDINATOR).digest();
                if (!selection.equals(loader.selectionRevision())) throw new IOException();
            } catch (IOException | SecurityException invalid) {
                throw new Notice("请核对当前预印本和第 6 步规范及私人摘录核准。");
            }
            var pass = reference(run, revision, pub.sha256(), rules);
            try {
                archive.verify(book, id, pass);
            } catch (IOException stale) {
                throw new Notice("第 6 步封存记录、构建或 PDF 无法回读，请核对本篇存档并重新核验。");
            }
            return new Evidence(run, revision, release, pass.attempt().id(), selection, proofResult(run, revision));
        }

        // Local proof coverage is advisory. Snapshot it for the same consent recheck as the PDF and audit.
        private Optional<Formalization.Result> proofResult(ResearchRun run, String revision) {
            if (run.skipped().contains(4)) return Optional.empty();
            try {
                return ProofStage.currentResult(new Context(book, home, profile, run, edition,
                        StudioGoal.target(profile, id), revision));
            } catch (IOException | IllegalArgumentException unavailable) {
                return Optional.empty();
            }
        }
    }

    private record Evidence(ResearchRun run, String revision, String rules, String audit, String selectionRevision,
                            Optional<Formalization.Result> proof) {
        @Override public String toString() { return "Private release checks"; }

        String localChecks() {
            if (proof.isPresent()) return "本版回执  " + proof.get().summary();
            return missingProofs() + "，未做 Palomar 官方核验";
        }

        private String missingProofs() {
            for (var event : run.history().reversed()) {
                if (event.action() == ResearchRun.Action.DERIVE) break;
                if (event.step() != 4) continue;
                if (event.action() == ResearchRun.Action.SKIP) return "已人工跳过，未核实本版覆盖范围";
                if (event.action() == ResearchRun.Action.PASS && event.report() != null
                        && event.report().gaps(4).isEmpty()) {
                    if (!revision.equals(event.report().revision())) return "第 4 步仅有早期稿件的通过记录，未确认覆盖本版";
                    break;
                }
            }
            return "暂无可核实的本版全量通过回执";
        }
    }

    static ResearchRun.Event reference(ResearchRun run, String revision, String pdf, String rules) throws IOException {
        for (var event : run.history().reversed()) {
            if (event.action() == ResearchRun.Action.DERIVE || event.action() == ResearchRun.Action.REAUDIT) break;
            if (event.step() != 6) continue;
            if (event.action() == ResearchRun.Action.SKIP) break;
            var report = event.report();
            if (report == null) continue;
            if (event.action() == ResearchRun.Action.PASS && event.attempt() != null
                    && rules.equals(event.attempt().rulesVersion()) && revision.equals(report.revision())
                    && report.gaps(6).isEmpty() && report.receipts().stream().anyMatch(receipt ->
                    receipt.check() == StepReport.Check.FINAL_FILES && receipt.revision().equals(revision)
                            && receipt.source().equals("reference-files") && receipt.location().equals("sha256:" + pdf))) {
                return event;
            }
            break;
        }
        throw new Notice("本版引用回执未覆盖当前规范、正文或主 PDF。请先完成第 6 步全量核验。");
    }

    static final class Preview {
        private final Selection selection;
        private final Publication pub;
        private final long token;
        private final PublicationJournal journal;
        private final List<PublicationJournal.Checkpoint> confirmedHistory;
        private final Receipt current;
        private final Prior prior;
        private final Evidence evidence;
        private final List<Path> data;
        private final ResearchSupplement supplement;
        private final String supplementHash;
        private final AtomicBoolean used = new AtomicBoolean();

        private Preview(Selection selection, Publication pub, long token, PublicationJournal journal,
                        List<PublicationJournal.Checkpoint> confirmedHistory, Receipt current, Prior prior, Evidence evidence,
                        List<Path> data) throws IOException {
            this.selection = selection;
            this.pub = pub;
            this.token = token;
            this.journal = journal;
            this.confirmedHistory = confirmedHistory;
            this.current = current;
            this.prior = prior;
            this.evidence = evidence;
            this.data = data;
            supplement = data == null ? null : selection.supplement(data, evidence);
            supplementHash = current == null ? (supplement == null ? "" : supplement.sha256())
                    : confirmedHistory.getLast().supplementSha256();
        }

        boolean fresh() { return current == null; }
        boolean verified() { return !fresh() && current.stage() == Stage.VERIFIED; }
        private String site() { return pub.destination().site() == Site.SANDBOX ? "沙盒" : "正式站"; }
        String caption() {
            return "Zenodo " + site() + " · 第 " + selection.edition + " 版 · "
                    + (verified() ? "已有记录" : fresh() ? "公开发布到 Zenodo" : "只读恢复");
        }

        private String challenge() {
            return (fresh() ? "授权公开到" : "仅查询") + site() + " " + pub.sha256().substring(0, 12);
        }

        private String previousRecord() {
            if (prior == null) return "";
            var receipt = prior.receipt();
            return "\n上一份已核验记录 " + receipt.version() + " · 原版 DOI " + receipt.doi()
                    + (receipt.conceptDoi().isEmpty() ? "\n原系列 DOI 未记录，请在原站点核对。"
                    : "\n原系列 DOI " + receipt.conceptDoi());
        }

        String form() {
            String heading = caption() + "\n本机账号标识  " + pub.destination().account()
                    + "\nmain.pdf  " + pub.size() + " 字节\nSHA-256  " + pub.sha256() + "\n";
            if (supplement != null) heading += "\n" + supplement.description() + "\n";
            else if (!supplementHash.isEmpty()) heading += "research.zip  SHA-256  " + supplementHash + "\n";
            if (verified()) return heading + outcome(current) + "\n在末行填「打开记录」或「复制本版 DOI」。\n操作=";
            if (!fresh()) {
                String action = current.depositId() == 0
                        ? "仅查询原账号草稿列表的前 100 条。候选编号和预留 DOI 均不能证明本版已公开。"
                        : "只核对原编号的公开记录，尚在草稿阶段时也核对原草稿与附件。";
                return heading + outcome(current) + previousRecord() + "\n" + action + "不会上传、创建或发布。\n"
                        + "请在最后一行填「" + challenge() + "」。\n确认=";
            }
            var metadata = pub.metadata();
            if (!confirmedHistory.isEmpty()) heading += "上次建稿被拒。请先核对本站令牌及写入权限，再重新授权。\n";
            var text = new StringBuilder(heading)
                    .append(prior == null ? "新建公开预印本" : "发布新版本，继承并替换上一版 main.pdf。" + previousRecord())
                    .append("\n将公开 main.pdf、research.zip 与下列元数据。请核对证明、数据的公开权利和许可，发布后不保证能撤回。")
                    .append("\n上传的是经过本版引用核验的归档主 PDF，不含另行导出的本地署名稿。")
                    .append("\n类型  预印本  ·  公开获取\n题名  ").append(metadata.title())
                    .append("\n日期  ").append(metadata.date()).append("\n许可  ").append(metadata.license())
                    .append("\n关键词  ").append(metadata.keywords()).append("\n作者顺序、单位和 ORCID");
            int index = 0;
            for (var author : metadata.authors()) {
                text.append('\n').append(++index).append(". ").append(author.name()).append("  ·  ")
                        .append(author.affiliation()).append("  ·  ").append(author.orcid());
            }
            return text.append("\n摘要\n").append(metadata.abstractText())
                    .append("\nAI disclosure — ").append(metadata.aiDisclosure())
                    .append("\n\n本机核对  ·  第 6 步回执与本版相符，已跳过步骤 ")
                    .append(evidence.run.skipped().stream().sorted().toList())
                    .append("。\n本机 Lean 和 Comparator 记录  ").append(evidence.localChecks())
                    .append("。本次不执行形式化检查。")
                    .append("\n请逐项核对授权，修改上文须回到预印本表单。")
                    .append("\n").append(RIGHTS)
                    .append("\n下方依据和核查过程只留在本机。请从本版正文复制本人研究所对应的完整原句，另写可复核的独立推导。")
                    .append("\n仅提示生成的作品不可发布。确认以上声明并授权发布时，在末行填「").append(challenge())
                    .append("」。取消则不发请求。\n本版原句=\n本人核查过程=\n确认=").toString();
        }

        private static boolean containsSentence(String body, String quote) {
            // Split the original prose, so a fragment ending at the right punctuation still fails.
            var sentences = BreakIterator.getSentenceInstance(Locale.ENGLISH);
            for (var lines = body.lines().iterator(); lines.hasNext();) {
                String line = lines.next().strip();
                if (line.startsWith("#") || line.startsWith("%") || !line.contains(quote)) continue;
                sentences.setText(line);
                for (int start = sentences.first(), end = sentences.next(); end != BreakIterator.DONE;
                        start = end, end = sentences.next()) {
                    if (line.substring(start, end).strip().equals(quote)) return true;
                }
            }
            return false;
        }

        private String contribution(String answer) throws IOException {
            String preview = form();
            String prefix = preview.substring(0, preview.lastIndexOf("本版原句=")) + "本版原句=";
            if (!answer.startsWith(prefix)) throw new Notice("发布预览有改动。请回到预印本预检核对。");
            String[] rows = answer.substring(prefix.length()).split("\n", -1);
            if (rows.length != 3 || !rows[1].startsWith("本人核查过程=") || !rows[2].equals("确认=" + challenge()))
                throw new Notice("未确认本次公开授权，未发送请求。");
            String quote = rows[0].strip(), reasoning = rows[1].substring("本人核查过程=".length()).strip();
            String source = selection.book.store().readVersion(selection.id, selection.edition);
            String body = selection.book.draft(selection.id, selection.edition).map(Notebook.Draft::body).orElse(source);
            if (quote.length() > 4096 || quote.codePoints().filter(Character::isLetterOrDigit).limit(2).count() < 2
                    || !containsSentence(body, quote)
                    || reasoning.length() > 8192 || source.contains(reasoning) || body.contains(reasoning)
                    || reasoning.codePoints().filter(Character::isLetterOrDigit).limit(2).count() < 2) {
                throw new Notice("请从本版正文同一行复制完整原句，并填写独立核查过程。仅有署名或声明不足以证明研究贡献。");
            }
            OutboundMaterial.check(quote + "\n" + reasoning, false);
            byte[] bytes = String.join("\n", pub.binding(), pub.sha256(), supplementHash, evidence.revision, evidence.rules,
                    evidence.audit, RIGHTS, quote, reasoning).getBytes(UTF_8);
            String id = digest(bytes);
            ProfileFiles.write(selection.profile, "zenodo-contributions", id + ".txt", bytes);
            return id;
        }

        private void recheck() throws IOException {
            if (Thread.currentThread().isInterrupted() || !verified() && token != selection.token(pub)
                    || !pub.equals(selection.publication(!fresh()))
                    || !verified() && !Objects.equals(prior, selection.previous(pub))
                    || fresh() && !evidence.equals(selection.evidence(pub))) {
                throw new Notice(CHANGED);
            }
            if (!fresh() && !confirmedHistory.equals(journal.history())) throw new Notice(CHANGED);
        }

        String failure(Exception cause) {
            return failed(cause).report;
        }

        private Reply failed(Exception cause) {
            String note = safe(cause, INTERRUPTED);
            try {
                var history = journal.history();
                // Restoring a backup can bring back a denial from before an uncertain publication.
                if (history.size() < confirmedHistory.size()
                        || !history.subList(0, confirmedHistory.size()).equals(confirmedHistory)) {
                    return new Reply(note + "\n本机发布记录与预览不符，请在原站点核对，勿重复提交。", null);
                }
                // A retry that stopped before the reservation has no result of its own.
                if (history.isEmpty() || fresh() && history.equals(confirmedHistory)) return new Reply(note, null);
                var last = history.getLast().receipt();
                if (last.stage() == Stage.CREATE_REJECTED) note = safe(cause, "");
                var attachments = !fresh() && history.equals(confirmedHistory)
                        && cause instanceof ZenodoClient.AttachmentMismatch ? AttachmentNote.MISMATCH : AttachmentNote.NONE;
                return new Reply(note + "\n最近一次本机记录\n" + outcome(last), last, attachments);
            } catch (IOException unreadable) {
                return new Reply(note + "\n本机日志无法核对，请保留原日志并在原站点核对。", null);
            }
        }

        String execute(String input) throws IOException {
            return execute(input, null).report;
        }

        private Reply execute(String input, Conversation conversation) throws IOException {
            if (input == null || verified() || !used.compareAndSet(false, true)) throw new Notice(CHANGED);
            if (conversation != null) conversation.check();
            String answer = input.replace("\r\n", "\n");
            recheck();
            if (fresh() && supplement == null) throw new Notice("请确认本次公开材料清单后再发布。");
            if (fresh() && !selection.supplement(data, evidence).sha256().equals(supplementHash)) throw new Notice(CHANGED);
            String contribution = fresh() ? contribution(answer) : "";
            if (!fresh() && !answer.equals(form() + challenge())) throw new Notice("查询未确认，未发送请求。");
            var destination = pub.destination();
            try (var client = selection.credentials.open(destination.site(), destination.account(), token)) {
                var plan = client.prepare(selection.id, "v" + selection.edition, pub.pdf(), pub.metadata(),
                        prior == null ? null : prior.receipt(), prior == null ? 0 : prior.size(), () -> {
                            recheck();
                            if (conversation != null) conversation.check();
                        });
                if (!plan.sha256().equals(pub.sha256()) || plan.size() != pub.size()) throw new Notice(CHANGED);
                if (prior != null) plan = plan.withPreviousSupplement(prior.supplement());
                if (!supplementHash.isEmpty()) {
                    byte[] zip = fresh() ? supplement.zip() : ProfileFiles.publicationZip(selection.profile, supplementHash);
                    if (!digest(zip).equals(supplementHash)) throw new Notice(CHANGED);
                    plan = plan.withSupplement(zip);
                    if (fresh()) ProfileFiles.savePublicationZip(selection.profile, supplementHash, zip);
                }
                if (conversation != null) {
                    recheck();
                    if (fresh() && !confirmedHistory.equals(journal.history())) throw new Notice(CHANGED);
                    conversation.begin(this);
                }
                if (!fresh()) {
                    if (current.depositId() == 0) {
                        String candidates = client.locateDrafts(plan);
                        // A concurrent restore can change the series or recover the original ID.
                        // Never present candidates selected using the superseded journal.
                        recheck();
                        String host = destination.site() == Site.SANDBOX ? "sandbox.zenodo.org" : "zenodo.org";
                        return new Reply("第 " + selection.edition + " 版 · " + outcome(current) + previousRecord()
                                + "\n" + candidates
                                + "\n请登录 " + host + " 的原账号，在上传列表的草稿中按编号查找。"
                                + (prior == null ? "" : "先核对原版和系列，系列不一致时请停止。")
                                + "核对题名、作者与附件。候选编号和预留 DOI 均不能证明本版已公开。", current);
                    }
                    var status = journal.verifyPublic(client, plan, confirmedHistory);
                    if (status.stage() == Stage.DRAFT || status.stage() == Stage.UPLOADED) {
                        var inspection = client.inspectDraftFiles(plan, status.depositId());
                        var attachments = switch (inspection) {
                            case EMPTY -> AttachmentNote.EMPTY;
                            case MISSING_SUPPLEMENT -> AttachmentNote.MISSING_SUPPLEMENT;
                            case PDF_ONLY, WITH_SUPPLEMENT -> AttachmentNote.NONE;
                        };
                        return new Reply(outcome(status) + "\n" + inspection.report(), status, attachments);
                    }
                    return new Reply(outcome(status), status);
                }
                var review = new ZenodoClient.Review(pub.sha256(), contribution, evidence.audit, true);
                var status = journal.publish(client, plan, review, ZenodoClient.Confirmation.PUBLIC_RELEASE, confirmedHistory);
                return new Reply(outcome(status), status);
            }
        }

        String openRecord(String answer) throws IOException {
            if (!verified() || answer == null || !used.compareAndSet(false, true)) throw new Notice(CHANGED);
            // A local restore or site change can invalidate even a previously verified DOI.
            recheck();
            if (Thread.currentThread().isInterrupted()) throw new Notice(CHANGED);
            answer = answer.replace("\r\n", "\n");
            if (answer.equals(form() + "打开记录")) {
                Desktop.getDesktop().browse(current.publicUrl());
                return "已请求打开本站公开记录。";
            }
            if (answer.equals(form() + "复制本版 DOI")) {
                Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(current.doi()), null);
                return "已复制本版 DOI。";
            }
            return "未选择操作。";
        }
    }

    private static String outcome(Receipt receipt) {
        String label = receipt.site() == Site.SANDBOX ? "Zenodo 沙盒 · 仅测试" : "Zenodo 正式站";
        String target = receipt.depositId() > 0 ? " · 编号 " + receipt.depositId() : "";
        String state = receipt.stage() == Stage.VERIFIED || receipt.stage() == Stage.CREATE_REJECTED ? "" : " · 待复核";
        return label + target + state + "\n" + switch (receipt.stage()) {
            case CREATE_REJECTED -> "本站拒绝创建草稿。请为原账号更正令牌和写入权限，再核对最新版并重新授权。";
            case CREATING -> "创建结果未知，请核对原账号草稿，勿重复创建。";
            case DRAFT, UPLOADED -> "请到原站点核对已有草稿和附件。暂未确认公开。";
            case PUBLISHING -> "发布结果待确认，请稍后只读核对原记录。";
            case PENDING -> "已受理，等待公开记录与 DOI 验收。";
            case VERIFIED -> "已核对公开记录与主 PDF。\n本版 DOI " + receipt.doi()
                    + (receipt.conceptDoi().isEmpty() ? "" : "\n系列 DOI " + receipt.conceptDoi())
                    + "\n" + receipt.publicUrl() + "\n预印本不计入正式录用。";
        };
    }

    private static String digest(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException unsupported) {
            throw new AssertionError(unsupported);
        }
    }
}
