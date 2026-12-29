package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.provider.workspace.SubmissionHistory.Log;
import com.xenoamess.cyan_potion.laevateinn.submission.PortalBrowser;
import com.xenoamess.cyan_potion.laevateinn.submission.PortalForm;

import java.awt.Color;
import java.io.IOException;
import java.net.URI;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

import static com.xenoamess.cyan_potion.laevateinn.ResearchSession.Screen.REPORT;
import static com.xenoamess.cyan_potion.laevateinn.ResearchSession.Screen.RESEARCH;

/** An author-operated desk. Browser commands are ephemeral, even though the history persists. */
final class StudioSubmissionDesk implements AutoCloseable {
    private static final String TITLE = "帮我投稿";
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd  HH:mm")
            .withZone(ZoneId.systemDefault());
    private static final Color INK = new Color(0x153f37), MUTED = new Color(0x556959),
            BRASS = new Color(0x92541b), PALE = new Color(0xfffbf0);
    private final ResearchSession s;
    private final StudioSubmissionThread thread;
    private volatile PortalBrowser browser;
    private volatile boolean closed;
    private Log visible;
    private String timeline;
    private StudioOpeningPages pages;

    private StudioSubmissionDesk(ResearchSession room) throws IOException {
        s = room;
        thread = new StudioSubmissionThread(room);
    }

    static void open(ResearchSession room) {
        if (room.screen != RESEARCH || room.paper == null || room.edition < 1
                || room.edition != room.paper.versions().size() || !room.progress.isEmpty()) return;
        var selected = room.paper;
        int edition = room.edition;
        room.async("正在读取本篇投稿历史…", () -> {
            StudioSubmissionDesk desk;
            try {
                desk = new StudioSubmissionDesk(room);
            } catch (IOException unavailable) {
                return () -> room.message = "无法打开本篇投稿历史。若正在写稿，请稍后再打开。";
            }
            return () -> {
                if (room.screen != RESEARCH || room.paper != selected || room.edition != edition
                        || room.notebook != desk.thread.book) return;
                if (room.submission != null) room.submission.close();
                room.submission = desk;
                room.reportFromHere("");
                room.reportTitle = TITLE;
                room.message = desk.thread.uncertain() ? "上次操作的结果待核对，请先查看期刊网站。" :
                        "从本篇历史接着聊。每次操作网站前，都由你确认。";
            };
        });
    }

    boolean active() {
        return !closed && s.screen == REPORT && TITLE.equals(s.reportTitle) && s.notebook == thread.book
                && s.paper != null && thread.id.equals(s.paper.id()) && s.edition == thread.edition;
    }

    private boolean linked() { return browser != null && browser.alive(); }

    void press(String id) throws IOException {
        if (!active() || !s.progress.isEmpty()) return;
        switch (id) {
            case "submit_ask" -> s.edit("和博士商量投稿  ·  请勿填写登录凭据", "", this::ask);
            case "submit_browser" -> {
                if (linked()) disconnect();
                else s.edit("在独立浏览器中打开期刊官方投稿网址  ·  请在浏览器登录", "", this::connect);
            }
            case "submit_receipt" -> StudioSubmissionReceipt.open(s);
            case "submit_check" -> checkResult();
            case "submit_note" -> recordProgress();
            case "submit_review" -> review();
            case "submit_reload" -> reload();
            case "submit_path" -> s.edit("投稿历史  ·  可复制本机目录", thread.history().directory().toString(), ignored -> {});
            default -> throw new IllegalArgumentException();
        }
    }

    void receiptSaved() throws IOException {
        thread.reload();
    }

    private void reload() {
        s.async("正在核对本篇投稿记录和历史…", () -> {
            String result;
            try {
                int added = StudioSubmissionReceipt.sync(thread);
                result = added == 0 ? "已同步投稿历史，未执行网页操作。"
                        : "已从本机补录 " + added + " 条进展。请另行核对待确认的网页操作。";
            } catch (IOException | RuntimeException unavailable) {
                result = "未能确认全部记录。请核对「投稿记录」，稍后再同步，勿重复登记。";
            }
            thread.reload();
            String message = result;
            return () -> {
                if (!active()) return;
                s.reportPage = Integer.MAX_VALUE;
                s.message = message;
            };
        });
    }

    private void connect(String value) {
        if (value == null || !active()) return;
        URI destination;
        try {
            destination = URI.create(value.strip());
            if (!"https".equalsIgnoreCase(destination.getScheme()) || destination.getHost() == null
                    || destination.getUserInfo() != null || !StudioSubmissionModel.safe(value))
                throw new IllegalArgumentException();
        } catch (IllegalArgumentException invalid) {
            s.message = "请从期刊官网复制公开的 HTTPS 投稿入口。不要使用含登录信息的地址。";
            return;
        }
        s.async("正在打开独立浏览器，请在期刊网站登录…", () -> {
            thread.reload();
            var name = destination.getAuthority();
            thread.note("OPENING", "打开期刊网站  " + name);
            try {
                // Browser cookies must stay out of the paper workspace and its backups.
                var window = PortalBrowser.open(thread.profile, destination);
                synchronized (this) {
                    if (closed || Thread.currentThread().isInterrupted()) {
                        window.close();
                        throw new InterruptedException();
                    }
                    browser = window;
                }
                thread.note("CONNECTED", "已连接  " + name + "。登录和验证码由作者在浏览器处理。");
                return () -> s.message = "登录并打开投稿表单，再点「继续对话」。";
            } catch (IOException | RuntimeException unavailable) {
                thread.note("DISCONNECTED", "浏览器未连接，请检查 Chrome 或 Edge 与期刊网址。");
                return () -> s.message = "请检查浏览器和期刊网址。也可以先查阅历史。";
            }
        });
    }

    private void disconnect() {
        var old = browser;
        browser = null;
        s.async("正在关闭投稿浏览器…", () -> {
            old.close();
            thread.note("DISCONNECTED", "已关闭投稿浏览器。下次须重新登录期刊网站。");
            return () -> s.message = "已断开网站，保留投稿对话。";
        });
    }

    private void ask(String question) {
        if (question == null || question.isBlank() || !active()) return;
        s.async("正在整理本篇投稿对话和页面控件，尚未发送…", () -> {
            StudioSubmissionModel model;
            try {
                model = StudioSubmissionModel.prepare(s);
            } catch (IOException unavailable) {
                return () -> s.message = "请在研究设置核对已授权的首选账号与模型，再继续投稿对话。";
            }
            StudioSubmissionThread.Prompt prompt;
            try {
                prompt = thread.preview(question, linked() ? PortalForm.inspect(browser) : null);
            } catch (IOException unavailable) {
                return () -> s.message = "未发送。请检查有无私密内容，或断开不支持的页面后继续。";
            }
            return () -> {
                if (!active()) return;
                s.review("投稿对话", false).show(model.label() + "\n本篇投稿历史和下列资料会发给 Codex。此步不操作期刊网站。",
                        prompt.body(), approved -> {
                    if (!active() || !prompt.body().equals(approved)) return;
                    s.async("博士正在核对本次投稿…", () -> {
                        try {
                            thread.answer(prompt, approved, model::send, ignored -> {});
                            return () -> s.message = thread.plan() == null ? "已将本轮对话保存在本篇。" :
                                    "有一项待核对的操作。请核对浏览器与操作内容。";
                        } catch (IOException | RuntimeException problem) {
                            return () -> s.message = "未完成本轮投稿对话，未操作网页。请核对历史、账号和网络。";
                        }
                    });
                });
            };
        });
    }

    private void review() {
        var plan = thread.plan();
        var window = browser;
        if (plan == null || !linked()) return;
        s.review(StudioApprovalPanel.PORTAL_ACTION, false).show(
                "请检查浏览器中打开的期刊网站。确认后会立即执行下列操作。", thread.confirm(plan), answer -> {
            if (answer == null || !active()) return;
            if (!thread.confirm(plan).equals(answer)) {
                s.message = "没有收到这一步的授权，未操作网站。";
                return;
            }
            s.async("正在执行你核对过的这一步，请勿重复操作…", () -> {
                try {
                    thread.perform(plan, answer, window);
                    return () -> s.message = "请查看浏览器和本篇历史，核对网站实际结果。";
                } catch (IOException | RuntimeException error) {
                    return () -> s.message = "操作未确认。请先查看网站和历史，切勿重复递交。";
                }
            });
        });
    }

    private void recordProgress() {
        s.edit("记录手动进展  ·  只保存到本篇，续聊时可预览  ·  勿填登录凭据", "", text -> {
            if (text == null || !active()) return;
            if (!StudioSubmissionModel.safe(text)) {
                s.message = "未记录。请填写进展，移除凭据和本机路径。";
                return;
            }
            s.async("正在保存本篇的手动进展…", () -> {
                try {
                    thread.recordProgress(text);
                    return () -> s.message = "进展已保存，未联网。若期刊已收稿，请另行登记回执。";
                } catch (IOException changed) {
                    return () -> s.message = "未记录。请重新打开最新版，核对本篇历史与上次操作。";
                }
            });
        });
    }

    private void checkResult() {
        s.edit("记录核对结果  ·  如已收稿请改用「登记回执」", "", answer -> {
            if (!active() || !StudioSubmissionModel.safe(answer) || !thread.uncertain()) return;
            s.async("正在记录你核对的网页结果…", () -> {
                thread.note("CHECKED", answer);
                return () -> s.message = "已记录核对结果。可以接着聊，不会自动重试。";
            });
        });
    }

    @Override public synchronized void close() {
        closed = true;
        var old = browser;
        browser = null;
        if (old != null) Thread.startVirtualThread(old::close);
    }

    private String transcript(Log log) {
        StringBuilder out = new StringBuilder();
        for (var e : log.entries()) {
            String text = e.text();
            String name = switch (e.kind()) {
                case "PLAYER" -> "你";
                case "CODEX" -> "博士";
                case "PAGE" -> "网页";
                case "RECEIPT" -> "已核对回执";
                case "RECORDED" -> "本机登记";
                case "PROPOSED" -> "博士建议";
                case "CHECKED" -> "作者核对";
                case "MANUAL" -> "手动进展";
                case "ACTION_APPROVED" -> "已授权";
                default -> "操作记录";
            };
            if (e.kind().equals("CODEX")) text = StudioSubmissionThread.visible(text);
            if (e.kind().equals("PAGE")) text = "已核对投稿页面的可用控件，完整清单保存在本篇历史。";
            out.append(name).append("    ·    第 ").append(e.edition()).append(" 版    ·    ")
                    .append(TIME.format(e.time())).append('\n').append(text.strip()).append("\n\n");
        }
        return out.toString().stripTrailing();
    }

    void paint(StudioCanvas c) {
        var log = thread.history();
        boolean waiting = !s.progress.isEmpty();
        boolean pending = thread.uncertain();
        var plan = thread.plan();
        c.title(TITLE, 77, 155, 34, INK);
        c.lines("第 " + s.edition + " 版   /   " + s.paper.title(), 259, 152, 721, 19, 1, MUTED);
        c.button("submit_path", "历史目录", 1043, 119, 147, 45, false, true);
        c.button("report_close", "返回", 1205, 119, 147, 45, false, false);
        c.g.setColor(PALE);
        c.g.fillRoundRect(74, 188, 880, 445, 20, 20);
        if (visible != log) {
            visible = log;
            timeline = transcript(log);
            pages = new StudioOpeningPages(timeline, 821, c.metrics(19));
            s.reportPage = pages.count() - 1;
        }
        int page = s.reportPage = Math.clamp(s.reportPage, 0, pages.count() - 1);
        if (log.size() == 0) {
            c.title("我们准备投哪一本期刊？", 133, 295, 32, INK);
            c.text("告诉我目标期刊，或者先一起过一遍投稿要求。", 134, 355, 22, MUTED);
            c.text("打开期刊官网后，你可以让我核对表单、填写资料、上传主稿。", 134, 397, 22, MUTED);
            c.text("登录由你完成。每次操作前你都能看到具体内容。", 134, 439, 22, MUTED);
            c.text("这篇论文的对话和网页操作会留在本机，重开后可以接着聊。", 134, 547, 19, BRASS);
        } else {
            var rows = pages.rows(timeline, page, c.metrics(19));
            for (int i = 0; i < rows.size(); i++) {
                String row = rows.get(i);
                c.text(row, 102, 220 + 26 * i, 19, row.contains("    ·    第 ") ? BRASS : INK);
            }
        }
        if (page > 0) c.button("report_prev", "上一页", 76, 657, 130, 47, false, false);
        c.text((page + 1) + " / " + pages.count(), 224, 688, 18, MUTED);
        if (page + 1 < pages.count()) c.button("report_next", "下一页", 339, 657, 130, 47, false, false);
        c.button("submit_reload", "同步记录", 510, 657, 166, 47, false, true);
        c.button("submit_ask", log.size() == 0 ? "和博士商量投稿" : "继续对话", 691, 657, 261, 47, true, true);

        c.g.setColor(new Color(0xd8c39a));
        c.g.drawLine(982, 194, 982, 704);
        int x = 1014, w = 338;
        c.title("期刊网站", x, 220, 26, INK);
        c.lines(linked() ? browser.origin().getAuthority() : "尚未连接 · 可先讨论投稿安排", x, 261, w, 18, 1, MUTED);
        c.button("submit_browser", linked() ? "断开网站" : "打开投稿网站", x, 282, w, 47, false, true);
        c.title(pending ? "请核对上次操作" : plan == null ? "下一步" : "待你确认", x, 388, 25, INK);
        String hint = pending ? "请先查看期刊网站。若已收稿，登记稿号和回执。未递交时记录核对结果后再继续。"
                : plan != null && linked() ? plan.summary() : linked()
                ? "登录后打开投稿表单，点「继续对话」告诉博士接下来做什么。"
                : "从官网复制投稿入口。离开本页会关闭独立浏览器，请先在网站保存草稿。";
        c.lines(hint, x, 427, w, 18, 5, pending ? BRASS : MUTED);
        if (waiting) c.disabledButton("处理中…", x, 555, w, 47);
        else if (pending) c.button("submit_check", "记录核对结果", x, 555, w, 47, true, true);
        else if (plan != null && linked()) c.button("submit_review", "核对并授权这一步", x, 555, w, 47, true, true);
        else c.button("submit_note", "记录手动进展", x, 555, w, 47, false, true);
        c.button("submit_receipt", "登记回执", x, 618, w, 47, false, true);
        c.text("仅凭点击不会记为投稿成功。", x, 700, 17, MUTED);
    }
}
