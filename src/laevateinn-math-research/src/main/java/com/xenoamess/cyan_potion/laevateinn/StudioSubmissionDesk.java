package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.submission.PortalBrowser;
import com.xenoamess.cyan_potion.laevateinn.submission.PortalForm;

import java.awt.Color;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;

import static com.xenoamess.cyan_potion.laevateinn.ResearchSession.Screen.REPORT;
import static com.xenoamess.cyan_potion.laevateinn.ResearchSession.Screen.RESEARCH;

/** An author-operated desk. Browser commands are ephemeral, even though the history persists. */
final class StudioSubmissionDesk implements AutoCloseable {
    private static final String TITLE = "帮我投稿";
    private static final Color INK = new Color(0x153f37), MUTED = new Color(0x556959),
            BRASS = new Color(0x92541b), PALE = new Color(0xfffbf0);
    private final ResearchSession s;
    private final StudioSubmissionThread thread;
    private volatile String questionDraft = "";
    private volatile PortalBrowser browser;
    private volatile boolean closed;
    private final StudioPublicationTimeline timeline = new StudioPublicationTimeline();

    private StudioSubmissionDesk(ResearchSession room) throws IOException {
        s = room;
        thread = new StudioSubmissionThread(room);
    }

    static void open(ResearchSession room) {
        open(room, () -> {});
    }

    static void open(ResearchSession room, Runnable ready) {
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
                ready.run();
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
            case "submit_ask" -> s.edit(StudioPublicationTurn.editorTitle(s, false), questionDraft, this::ask);
            case "submit_browser" -> {
                if (linked()) disconnect();
                else s.edit("在独立浏览器中打开期刊官方投稿网址  ·  请在浏览器登录", "", this::connect);
            }
            case "submit_copy" -> {
                if (thread.uncertain()) return;
                s.editPath("选择投稿副本", "", StudioPathPicker.Kind.OPEN_PDF, value -> {
                    if (value == null || !active()) return;
                    Path pdf = Path.of(value.strip().replaceAll("^\"|\"$", ""));
                    if (!pdf.isAbsolute()) {
                        s.message = "请选择本机 PDF 文件。";
                        return;
                    }
                    updateCopy(pdf);
                });
            }
            case "submit_original" -> {
                if (!thread.uncertain() && !thread.copyLabel().isBlank()) updateCopy(null);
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

    private void updateCopy(Path pdf) {
        s.async("正在更新本版的投稿用稿…", () -> {
            try {
                if (pdf == null) thread.clearCopy();
                else thread.selectCopy(pdf);
                return () -> s.message = pdf == null
                        ? "已切回归档原稿。请核对网页上已有的附件。"
                        : "已选用投稿副本。仅保存在本机，上传前请核对版式、署名和摘要。";
            } catch (IOException | IllegalArgumentException unavailable) {
                return () -> s.message = pdf == null
                        ? "无法切回原稿，请同步记录后重试。"
                        : "未能选用副本。请核对本机 PDF、当前版次和投稿记录。";
            }
        });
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
                String reason = PortalBrowser.openingFailure(unavailable);
                thread.note("DISCONNECTED", reason);
                return () -> s.message = reason;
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

    boolean answerDraft(String text) {
        if (!active() || !questionDraft.isBlank() || !StudioSubmissionModel.safe(text)) return false;
        questionDraft = text;
        s.edit(StudioPublicationTurn.editorTitle(s, false), questionDraft, this::ask);
        return true;
    }

    private void ask(String question) {
        if (question == null || !active()) return;
        questionDraft = StudioSubmissionModel.safe(question) ? question : "";
        if (question.isBlank()) return;
        s.async("正在整理本篇投稿对话和页面控件，尚未发送…", () -> {
            StudioPublicationTurn.Channel model;
            try {
                model = s.publicationModel.open(s);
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
                s.review(s.language.texts().get("ui.room.submissionDialogue"), false).show(model.preview(s.language, false),
                        prompt.body(), approved -> {
                    if (!active() || !prompt.body().equals(approved)) return;
                    new StudioPublicationTurn(s, model, this::active,
                            (kind, text) -> thread.supplement(prompt, kind, text), this::ask)
                            .start("莱雯婷正在核对本次投稿…", (send, progress) -> {
                                // PLAYER is the first write, even if saving PAGE or sending the request fails.
                                int before = thread.history().size();
                                try {
                                    thread.answer(prompt, approved, send, progress);
                                } finally {
                                    if (thread.history().size() > before) questionDraft = "";
                                }
                                return thread.plan() == null ? "已将本轮对话保存在本篇。" :
                                        "有一项待核对的操作。请核对浏览器与操作内容。";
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

    void paint(StudioCanvas c) {
        var log = thread.history();
        boolean waiting = !s.progress.isEmpty();
        boolean pending = thread.uncertain();
        var plan = thread.plan();
        c.title(TITLE, 77, 155, 34, INK);
        String copy = thread.copyLabel();
        boolean selected = !copy.isBlank();
        int width = selected ? 377 : 548;
        c.lines(c.tr("caption.accountActions.line") + s.edition + c.tr("ui.preprintDesk.version") + s.paper.title(), 259, 137, width, 19, 1, INK);
        c.lines(selected ? StudioPublicationTimeline.copySummary(copy) : c.tr("ui.submissionDesk.currentManuscriptOriginalManuscriptsArchived"),
                259, 166, width, 17, 1, selected ? BRASS : MUTED);
        if (!pending) {
            c.publicationButton(s, "submit_copy", selected ? c.tr("ui.submissionDesk.replaceTheSubmissionCopy") : c.tr("ui.submissionDesk.selectTheSubmissionCopy"),
                    selected ? 657 : 823, 119, 205, 45, false);
            if (selected) c.publicationButton(s, "submit_original", c.tr("ui.submissionDesk.returnToTheOriginalManuscript"), 877, 119, 151, 45, false);
        }
        c.publicationButton(s, "submit_path", c.tr("ui.preprintDesk.historicalDirectory"), 1043, 119, 147, 45, false);
        c.button("report_close", c.tr("ui.form.back"), 1205, 119, 147, 45, false, false);
        timeline.paint(c, s, log, s.publicationPartial(), false);
        if (log.size() == 0 && !timeline.hasInline()) {
            c.title(c.tr("ui.submissionDesk.whichJournalShouldWeSubmit"), 133, 295, 32, INK);
            c.text(c.tr("ui.submissionDesk.pleaseTellMeTheTarget"), 134, 355, 22, MUTED);
            c.text(c.tr("ui.submissionDesk.afterOpeningTheJournalS"), 134, 397, 22, MUTED);
            c.text(c.tr("ui.submissionDesk.ifTheJournalHasDifferent"), 134, 439, 22, MUTED);
            c.text(c.tr("ui.submissionDesk.signingInIsUpTo"), 134, 481, 22, MUTED);
            c.text(c.tr("ui.submissionDesk.theConversationsAndWebOperations"), 134, 547, 19, BRASS);
        }
        c.publicationButton(s, "submit_reload", c.tr("ui.submissionDesk.synchronousRecording"), 510, 657, 166, 47, false);
        c.publicationButton(s, "submit_ask", s.publicationTurn != null ? c.tr("ui.chatTranscript.responding2") : log.size() == 0 ? c.tr("ui.submissionDesk.discussedWithLaevateinnAboutThe") : c.tr("ui.preprintDesk.continueTheConversation"), 691, 657, 261, 47, true);

        c.g.setColor(new Color(0xd8c39a));
        c.g.drawLine(982, 194, 982, 704);
        int x = 1014, w = 338;
        c.title(c.tr("ui.submissionDesk.journalWebsites"), x, 220, 26, INK);
        c.lines(linked() ? browser.origin().getAuthority() : c.tr("ui.submissionDesk.notYetConnectedYouCan"), x, 261, w, 18, 1, MUTED);
        c.publicationButton(s, "submit_browser", linked() ? c.tr("ui.submissionDesk.disconnectTheWebsite") : c.tr("ui.submissionDesk.openTheSubmissionWebsite"), x, 282, w, 47, false);
        c.title(pending ? c.tr("ui.submissionDesk.pleaseCheckThePreviousOperations") : plan == null ? c.tr("ui.submissionDesk.nextStep") : c.tr("ui.submissionDesk.waitForYourConfirmation"), x, 388, 25, INK);
        String hint = pending ? c.tr("ui.submissionDesk.pleaseCheckTheJournalWebsite")
                : plan != null && linked() ? plan.summary() : linked()
                ? c.tr("ui.submissionDesk.afterSigningInOpenThe")
                : c.tr("ui.submissionDesk.copyTheSubmissionLinkFrom");
        c.lines(hint, x, 427, w, 18, 5, pending ? BRASS : MUTED);
        if (waiting) c.disabledButton(c.tr("ui.submissionDesk.processing"), x, 555, w, 47);
        else if (pending) c.publicationButton(s, "submit_check", c.tr("ui.submissionDesk.recordTheVerificationResults"), x, 555, w, 47, true);
        else if (plan != null && linked()) c.publicationButton(s, "submit_review", c.tr("ui.submissionDesk.thisStepInvolvesVerificationAnd"), x, 555, w, 47, true);
        else c.publicationButton(s, "submit_note", c.tr("ui.submissionDesk.recordTheManualProgress"), x, 555, w, 47, false);
        c.publicationButton(s, "submit_receipt", c.tr("ui.submissionDesk.registrationReceipt"), x, 618, w, 47, false);
        c.text(c.tr("ui.submissionDesk.simplyClickingOnTheButton"), x, 700, 17, MUTED);
    }
}
