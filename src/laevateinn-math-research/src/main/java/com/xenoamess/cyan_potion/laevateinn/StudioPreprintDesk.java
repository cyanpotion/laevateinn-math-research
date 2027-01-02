package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.preprints.LocalPreprint;

import java.awt.Color;
import java.io.IOException;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;

/** A private conversation alongside the original Zenodo checks and explicit publication ceremony. */
final class StudioPreprintDesk {
    private static final Color INK = new Color(0x153f37), MUTED = new Color(0x556959), BRASS = new Color(0x92541b);
    private final ResearchSession s;
    private final StudioPreprintThread thread;
    private final StudioPublicationTimeline timeline = new StudioPublicationTimeline();
    private final String paper;
    private final int edition;
    private volatile String questionDraft = "";
    private boolean showReport;
    private StudioOpeningPages pages;

    StudioPreprintDesk(ResearchSession s) throws IOException {
        this.s = s;
        paper = s.paper.id();
        edition = s.edition;
        thread = new StudioPreprintThread(s);
    }

    boolean active() {
        return s.preprint == this && s.screen == ResearchSession.Screen.REPORT && s.paper != null
                && paper.equals(s.paper.id()) && s.edition == edition;
    }

    static void open(ResearchSession s) {
        if (!s.preprintControls() || s.edition != s.paper.versions().size()) return;
        var paper = s.paper;
        var report = s.report;
        s.async("正在读取本篇预印本对话…", () -> {
            var desk = new StudioPreprintDesk(s);
            return () -> {
                if (!s.preprintControls() || s.paper != paper || s.report != report) return;
                s.preprint = desk;
                s.message = "可以接着上次商量，令牌只填在「配置令牌」里。";
            };
        });
    }

    void press(String id) throws IOException {
        if (!active() || !s.preprintControls()) return;
        switch (id) {
            case "preprint_ask" -> s.edit(StudioPublicationTurn.editorTitle(s, true), questionDraft, this::ask);
            case "preprint_path" -> s.edit("预印本历史  ·  可复制本机目录",
                    thread.history().directory().toString(), ignored -> {});
            case "preprint_export" -> localPreview();
            case "preprint_report" -> {
                showReport = !showReport;
                s.reportPage = showReport ? 0 : Integer.MAX_VALUE;
            }
            case "preprint_draft" -> {
                s.async("正在核对草稿和版次…", () -> {
                    thread.reload();
                    var suggestion = thread.draft();
                    return () -> {
                        if (!active()) return;
                        if (suggestion == null) s.message = "草稿或对话已有变化，请重新核对。";
                        else StudioPreprintEntry.proposal(s, suggestion);
                    };
                });
            }
            default -> throw new IllegalArgumentException();
        }
    }

    private void localPreview() {
        var book = s.notebook;
        s.async("正在准备本版主稿、拟公开字段和可核对的附件，未联网…", () -> {
            LocalPreprint draft;
            try {
                draft = LocalPreprint.preview(book, paper, edition, s.profile);
            } catch (IOException | IllegalArgumentException invalid) {
                return () -> s.message = "请重新打开最新保存版，核对主 PDF、存档完整性及敏感内容。";
            }
            return () -> {
                if (!active() || s.notebook != book) return;
                String disclosure = "含原 PDF、预检表及所列附件，可能保留署名。取消只预览。";
                if (s.editor == s.approval) {
                    s.message = "第 " + edition + " 版预印本草稿仅在本机预览，本次尚未导出。";
                    s.edit("仅供本机核对 · " + disclosure + "确认后选择 ZIP 保存位置。", draft.review(), input -> {
                        if (!active() || s.notebook != book || input == null) return;
                        if (!draft.review().equals(input)) {
                            s.message = "预览内容已改动，未导出。请重新核对并保持预览原样。";
                            return;
                        }
                        s.editPath("导出本机草稿", "", StudioPathPicker.Kind.SAVE_ZIP, path -> export(draft, path));
                    });
                } else {
                    String details = "\n" + draft.review();
                    s.edit("仅供本机核对 · 首行填新 ZIP 路径。" + disclosure, details, input -> {
                        if (!active() || s.notebook != book || input == null) return;
                        int split = input.indexOf('\n');
                        if (split < 1 || !details.equals(input.substring(split))) {
                            s.message = "未导出。请保留预览原文，在首行指定论文库和档案外的新 ZIP 绝对路径。";
                            return;
                        }
                        export(draft, input.substring(0, split));
                    });
                }
            };
        });
    }

    private void export(LocalPreprint draft, String path) {
        if (!active() || path == null || path.isBlank()) return;
        Path target;
        try {
            target = StudioExport.destination(path, s.notebook.collection());
        } catch (InvalidPathException invalid) {
            s.message = "未导出。请在论文库和玩家档案外选择新 ZIP 文件。";
            return;
        }
        s.async("正在核对本版文件并导出本机草稿…", () -> {
            try {
                draft.export(target);
                return () -> s.message = "已导出第 " + edition + " 版预印本草稿。仅存本机，未上传或发布。";
            } catch (IOException | IllegalArgumentException invalid) {
                return () -> s.message = "未导出。请核对新文件名和目录权限，重新预览最新稿件与附件。";
            }
        });
    }

    boolean answerDraft(String text) {
        if (!active() || !s.preprintControls() || !questionDraft.isBlank() || !StudioPreprintThread.allowed(text)) return false;
        questionDraft = text;
        s.edit(StudioPublicationTurn.editorTitle(s, true), questionDraft, this::ask);
        return true;
    }

    private void ask(String value) {
        if (value == null || !active()) return;
        questionDraft = StudioPreprintThread.allowed(value) ? value : "";
        if (value.isBlank()) return;
        showReport = false;
        s.async("正在整理拟公开信息和预印本历史，尚未发送…", () -> {
            StudioPublicationTurn.Channel model;
            StudioPreprintThread.Prompt prompt;
            try {
                model = s.publicationModel.open(s);
            } catch (IOException unavailable) {
                return () -> s.message = "请先在研究设置核对已授权的首选账号与模型。";
            }
            try {
                prompt = thread.preview(value);
            } catch (IOException invalid) {
                return () -> s.message = "未发送。请检查有无敏感内容，核对稿件版本和预印本记录。";
            }
            return () -> {
                if (!active()) return;
                s.review(s.language.texts().get("ui.room.preprintDialogue"), false).show(
                        model.preview(s.language, true), prompt.body(), approved -> {
                    if (!active() || !prompt.body().equals(approved)) return;
                    new StudioPublicationTurn(s, model, this::active, thread::note, this::ask)
                            .start("莱雯婷正在核对预印本…", (send, progress) -> {
                                int before = thread.history().size();
                                try {
                                    thread.answer(prompt, approved, send, progress);
                                } finally {
                                    if (thread.history().size() > before) questionDraft = "";
                                }
                                return thread.draft() == null ? "本轮已保存，可以接着问。"
                                        : "点「核对莱雯婷的建议」可查看并编辑拟公开信息。尚未保存草稿。";
                            });
                });
            };
        });
    }

    void saved() throws IOException {
        thread.note("DRAFT", "已保存本版预印本草稿，未上传。");
    }

    void showReport() {
        showReport = true;
        s.reportPage = 0;
    }

    void refresh() {
        if (!active()) return;
        showReport();
        String result = s.message;
        s.async("正在同步本版发布记录…", () -> {
            try {
                thread.reload();
                return () -> s.message = result;
            } catch (IOException invalid) {
                return () -> s.message = "未能同步对话，请核对本机发布记录，勿重复提交。";
            }
        });
    }

    private void report(StudioCanvas c) {
        var fm = c.metrics(19);
        if (pages == null || !pages.matches(s.report)) pages = new StudioOpeningPages(s.report, 821, fm);
        int page = s.reportPage = Math.clamp(s.reportPage, 0, pages.count() - 1);
        c.g.setColor(new Color(0xfffbf0));
        c.g.fillRoundRect(74, 188, 880, 445, 20, 20);
        var lines = pages.rows(s.report, page, fm);
        for (int i = 0; i < lines.size(); i++) c.text(lines.get(i), 102, 220 + 26 * i, 19, INK);
        if (page > 0) c.button("report_prev", c.tr("ui.accounts.prev"), 76, 657, 130, 47, false, false);
        c.text((page + 1) + " / " + pages.count(), 224, 688, 18, MUTED);
        if (page + 1 < pages.count()) c.button("report_next", c.tr("ui.accounts.next"), 339, 657, 130, 47, false, false);
    }

    void paint(StudioCanvas c) {
        c.title(c.tr("ui.preprintDesk.publishAPreprint"), 77, 155, 34, INK);
        c.lines(c.tr("caption.accountActions.line") + edition + c.tr("ui.preprintDesk.version") + s.paper.title(), 290, 152, 707, 19, 1, MUTED);
        c.publicationButton(s, "preprint_path", c.tr("ui.preprintDesk.historicalDirectory"), 1043, 119, 147, 45, false);
        c.button("report_close", c.tr("ui.form.back"), 1205, 119, 147, 45, false, false);
        var log = thread.history();
        if (showReport) report(c);
        else timeline.paint(c, s, log, s.publicationPartial(), true);
        c.publicationButton(s, "preprint_report", showReport ? c.tr("ui.chatActivity.returnToTheConversation") : c.tr("ui.preprintDesk.viewPreReviewResults"), 510, 657, 166, 47, false);
        c.publicationButton(s, "preprint_ask", s.publicationTurn != null ? c.tr("ui.chatTranscript.responding2") : log.size() == 0 ? c.tr("ui.room.discussedWithLaevateinn") : c.tr("ui.preprintDesk.continueTheConversation"), 691, 657, 261, 47, true);

        int x = 1014, w = 338;
        c.g.setColor(new Color(0xd8c39a));
        c.g.drawLine(982, 194, 982, 704);
        c.title("Zenodo", x, 221, 28, INK);
        c.lines(c.tr("ui.preprintDesk.iWorkedWithLaevateinnTo"), x, 257, w, 19, 3, MUTED);
        if (thread.draft() != null) c.publicationButton(s, "preprint_draft", c.tr("ui.preprintDesk.verifiedLaevateinnSSuggestions"), x, 326, w, 47, true);
        else c.disabledButton(c.tr("ui.preprintDesk.noDraftSuggestionsAvailable"), x, 326, w, 47);
        c.publicationButton(s, "preprint_edit", c.tr("caption.assistants.fillInTheInformation"), x, 385, w, 47, false);
        c.publicationButton(s, "zenodo_credentials", c.tr("ui.room.configureTheToken"), x, 444, w, 47, false);
        c.publicationButton(s, "preprint_export", c.tr("ui.preprintDesk.previewOrExportLocalDrafts"), x, 503, w, 47, false);
        c.text(c.tr("ui.preprintDesk.localDraftsDoNotRequire"), x, 583, 18, BRASS);
        c.publicationButton(s, "zenodo_publish", c.tr("ui.room.releaseVerification"), x, 607, w, 47, true);
        c.text(c.tr("ui.preprintDesk.theMaterialsWillOnlyBe"), x, 695, 18, MUTED);
    }
}
