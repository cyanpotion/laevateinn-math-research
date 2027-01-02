package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.preprints.PreprintDesk;
import com.xenoamess.cyan_potion.laevateinn.preprints.PreprintDesk.Destination;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.SubmissionHistory;
import com.xenoamess.cyan_potion.laevateinn.publication.PublicationJournal;
import com.xenoamess.cyan_potion.laevateinn.publication.PublicationJournal.Recovery;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore.Paper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;

import static com.xenoamess.cyan_potion.laevateinn.ResearchSession.Screen.RESEARCH;

/** Both desktop entry points lead to the same edition. Setup never grants publication consent. */
final class StudioPreprintEntry {
    private static final String KEY = "preprints";
    private static final String MISSING = "可直接预览或导出本机草稿。发布前请点「填写信息」选择站点，填写本机账号别名。";
    private static final String CHANGED = "稿件或站点已变化，请重新打开本版预印本核对。";
    private enum Action { OPEN, SAVED, CREDENTIALS, PUBLISH }

    private final ResearchSession s;
    private final Notebook book;
    private final Paper paper;
    private final int edition;
    private final String report;

    private StudioPreprintEntry(ResearchSession s) {
        this.s = s;
        book = s.notebook;
        paper = s.paper;
        edition = s.edition;
        report = s.report;
    }

    static void open(ResearchSession s) throws IOException {
        open(s, null);
    }

    static void open(ResearchSession s, Runnable ready) throws IOException {
        if (s.screen != RESEARCH || !s.progress.isEmpty() || s.paper == null || s.edition < 1
                || s.edition > s.paper.versions().size() || s.paper.versions().get(s.edition - 1).pdf().isEmpty()) {
            s.message = "请先选择已归档 PDF 的稿件版本。";
            return;
        }
        var entry = new StudioPreprintEntry(s);
        var run = s.run;
        s.async("正在预检本版预印本，尚未联网…", () -> {
            String result = ReportText.display(s.language, () -> StudioAssistantActions.report(KEY, entry.book,
                    entry.paper.id(), entry.edition, s.installation(), s.profile));
            var desk = entry.latest() ? new StudioPreprintDesk(s) : null;
            return () -> {
                if (s.screen != RESEARCH || s.run != run || !entry.selected()) return;
                s.preprintReport(result);
                s.preprint = desk;
                if (entry.latest() && ready != null) ready.run();
                else if (entry.latest()) new StudioPreprintEntry(s).guide(Action.OPEN);
                else s.message = "历史版仅可核对本版已有记录。";
            };
        });
    }

    static void edit(ResearchSession s) throws IOException {
        if (s.preprintControls() && s.edition == s.paper.versions().size()) new StudioPreprintEntry(s).form();
    }

    static void proposal(ResearchSession s, String template) {
        var entry = new StudioPreprintEntry(s);
        if (entry.visible() && entry.latest())
            s.edit("核对莱雯婷的建议  ·  可继续修改。只保存本机草稿，不上传。请勿填写令牌。", template, entry::save);
    }

    static void credentials(ResearchSession s) {
        if (s.preprintControls()) new StudioPreprintEntry(s).guide(Action.CREDENTIALS);
    }

    static void publish(ResearchSession s) throws IOException {
        if (s.preprintControls()) new StudioPreprintEntry(s).guide(Action.PUBLISH);
    }

    private boolean selected() {
        return s.notebook == book && s.paper == paper && s.edition == edition && !s.formOpen() && !s.quitting();
    }

    private boolean visible() { return selected() && s.report == report && s.preprintControls(); }
    private boolean latest() { return edition == paper.versions().size(); }

    private void form() {
        s.message = MISSING;
        s.async("正在读取本版预印本草稿…", () -> {
            String initial;
            try {
                initial = StudioAssistantActions.template(KEY, book, paper.id(), edition, s.installation(), s.profile);
            } catch (IOException | IllegalArgumentException invalid) {
                return () -> { if (visible()) s.message = "无法读取本版草稿，请核对最新归档 PDF 和玩家档案。"; };
            }
            return () -> {
                if (!visible()) return;
                s.edit(s.language.texts().get("assistants.preprintDetails"), initial, this::save);
            };
        });
    }

    private void save(String input) {
        if (!visible()) return;
        var desk = s.preprint;
        s.async("正在保存本版预印本草稿…", () -> {
            String result = StudioAssistantActions.save(KEY, book, paper.id(), edition, s.installation(), s.profile, input);
            if (result.startsWith("已保存") && desk != null) {
                try {
                    desk.saved();
                } catch (IOException unavailable) {
                    return () -> { if (visible()) s.message = "本机草稿已保存，但对话未同步。请重新打开本版核对。"; };
                }
            }
            return () -> {
                if (!visible()) return;
                s.report = result;
                s.reportTitle = StudioAssistantActions.title(KEY);
                s.reportPage = 0;
                if (result.startsWith("已保存")) new StudioPreprintEntry(s).guide(Action.SAVED);
                else {
                    if (desk != null) desk.showReport();
                    s.message = "草稿未保存，请核对报告后重新填写。";
                }
            };
        });
    }

    private Destination destination() throws IOException {
        return PreprintDesk.destination(book, paper.id(), edition, s.profile);
    }

    // Do not prompt for a token to view a verified DOI, or create a journal just by visiting.
    private Recovery recovery(Destination target) throws IOException {
        var directory = s.profile.resolve("publications");
        if (Files.notExists(directory, LinkOption.NOFOLLOW_LINKS)) return Recovery.CONFIRM_NEW;
        var pdf = paper.versions().get(edition - 1).pdf().orElseThrow(IOException::new);
        var journal = new PublicationJournal(directory, target.account(), target.site(), paper.id(),
                "v" + edition, RecoveryFiles.digest(pdf));
        return journal.recovery();
    }

    private void guide(Action action) {
        s.async("正在核对本版站点、令牌和本机发布记录…", () -> {
            Destination target;
            try {
                target = destination();
            } catch (IOException | IllegalArgumentException missing) {
                return () -> {
                    if (!visible()) return;
                    if (!latest()) s.message = "历史版本只读，请核对本版原站点和本机草稿。";
                    else if (action == Action.SAVED || action == Action.OPEN) s.message = MISSING;
                    else form();
                };
            }
            boolean configure;
            try {
                if (action == Action.CREDENTIALS) configure = true;
                else {
                    var recovery = recovery(target);
                    if (recovery == Recovery.CONFIRM_NEW && latest() && StudioPreprintThread.hasRecord(
                            SubmissionHistory.readPreprints(s.installation(), book.collection(), paper.id()),
                            edition, target.site())) {
                        return () -> {
                            if (visible()) s.message = "本版对话与本站发布日志不符。请恢复原日志并在原账号核对，勿重复提交。";
                        };
                    }
                    configure = action == Action.PUBLISH && recovery != Recovery.OPEN_RECORD
                            && (latest() || recovery != Recovery.CONFIRM_NEW)
                            && s.zenodoCredentials.revision(target.site(), target.account()) == 0;
                }
            } catch (IOException | IllegalArgumentException invalid) {
                return () -> { if (visible()) s.message = "请核对原账号、本版 PDF 和本机发布记录，勿重复提交。"; };
            }
            return () -> {
                if (!visible()) return;
                if (configure) prompt(target, action);
                else if (action == Action.PUBLISH) {
                    try {
                        var desk = s.preprint;
                        StudioZenodo.request(s, s.installation(), s.profile, () -> {
                            if (desk != null) desk.refresh();
                        });
                    } catch (IOException invalid) {
                        s.message = CHANGED;
                    }
                } else s.message = "请先检查本版信息，再点「发布核对」。确认前不会上传。";
            };
        });
    }

    private void prompt(Destination target, Action action) {
        var visit = new Object();
        s.zenodoSettingsVisit = visit;
        ZenodoCredentials.Guard guard = () -> {
            // Recheck before a test or change and again after a slow connection test.
            try {
                if (target.equals(destination()) && s.zenodoSettingsVisit == visit) return;
            } catch (IOException | IllegalArgumentException unavailable) {
                // Never expose storage diagnostics in the password panel's result.
            }
            throw new IOException(CHANGED);
        };
        s.async("请在独立密码框中配置本站的 Zenodo 令牌…", () -> {
            String message;
            try {
                message = s.zenodoCredentials.manage(target.site(), target.account(), guard);
                if (action != Action.CREDENTIALS && s.zenodoCredentials.revision(target.site(), target.account()) != 0) {
                    message = latest() ? "已保存本次游戏的令牌。请点「发布核对」查看本版进度和下一步。"
                            : "已保存本次游戏的令牌。请点「只读核对」查询原记录。";
                }
            } catch (IOException invalid) {
                message = invalid.getMessage();
            }
            String result = message;
            return () -> {
                if (s.zenodoSettingsVisit != visit) return;
                s.zenodoSettingsVisit = null;
                if (visible()) s.message = result;
            };
        });
    }
}
