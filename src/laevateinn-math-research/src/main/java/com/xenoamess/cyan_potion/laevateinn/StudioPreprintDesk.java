package com.xenoamess.cyan_potion.laevateinn;

import java.awt.Color;
import java.io.IOException;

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
        c.lines("先填写站点与本机账号别名。\n令牌只填在独立密码框里。", x, 529, w, 18, 3, BRASS);
        c.publicationButton(s, "zenodo_publish", "发布核对", x, 607, w, 47, true);
        c.text("核对材料并由你确认后才会发布。", x, 695, 18, MUTED);
    }
}
