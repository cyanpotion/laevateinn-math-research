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
            case "preprint_ask" -> s.edit("和莱雯婷商量预印本  ·  不要在对话中填写令牌或本机路径", questionDraft, this::ask);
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
                s.review("预印本对话", false).show(model.label()
                        + "\n下列历史和资料将发给 Codex。此步不操作 Zenodo。", prompt.body(), approved -> {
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
        if (page > 0) c.button("report_prev", "上一页", 76, 657, 130, 47, false, false);
        c.text((page + 1) + " / " + pages.count(), 224, 688, 18, MUTED);
        if (page + 1 < pages.count()) c.button("report_next", "下一页", 339, 657, 130, 47, false, false);
    }

    void paint(StudioCanvas c) {
        c.title("发布预印本", 77, 155, 34, INK);
        c.lines("第 " + edition + " 版   /   " + s.paper.title(), 290, 152, 707, 19, 1, MUTED);
        c.publicationButton(s, "preprint_path", "历史目录", 1043, 119, 147, 45, false);
        c.button("report_close", "返回", 1205, 119, 147, 45, false, false);
        var log = thread.history();
        if (showReport) report(c);
        else timeline.paint(c, s, log, s.publicationPartial(), true);
        c.publicationButton(s, "preprint_report", showReport ? "返回对话" : "查看预检", 510, 657, 166, 47, false);
        c.publicationButton(s, "preprint_ask", s.publicationTurn != null ? "正在回复…" : log.size() == 0 ? "和莱雯婷商量" : "继续对话", 691, 657, 261, 47, true);

        int x = 1014, w = 338;
        c.g.setColor(new Color(0xd8c39a));
        c.g.drawLine(982, 194, 982, 704);
        c.title("Zenodo", x, 221, 28, INK);
        c.lines("和莱雯婷拟定题名、摘要和关键词。\n站点与署名由你核对。", x, 257, w, 19, 3, MUTED);
        if (thread.draft() != null) c.publicationButton(s, "preprint_draft", "核对莱雯婷的建议", x, 326, w, 47, true);
        else c.disabledButton("暂无草稿建议", x, 326, w, 47);
        c.publicationButton(s, "preprint_edit", "填写信息", x, 385, w, 47, false);
        c.publicationButton(s, "zenodo_credentials", "配置令牌", x, 444, w, 47, false);
        c.publicationButton(s, "preprint_export", "预览或导出本机草稿", x, 503, w, 47, false);
        c.text("本机草稿无需令牌，不会上传。", x, 583, 18, BRASS);
        c.publicationButton(s, "zenodo_publish", "发布核对", x, 607, w, 47, true);
        c.text("核对材料并由你确认后才会发布。", x, 695, 18, MUTED);
    }
}
