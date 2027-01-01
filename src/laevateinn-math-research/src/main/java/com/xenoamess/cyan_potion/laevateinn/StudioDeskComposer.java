package com.xenoamess.cyan_potion.laevateinn;

import java.awt.Color;

/** One per paper. Changing the PDF reference leaves the draft and its undo history intact. */
final class StudioDeskComposer {
    private static final Color MUTED = new Color(0x546c61), WARM = new Color(0x94602a);
    private static final String SHORTCUTS = "Enter 插话　Ctrl+Enter 排队　Shift+Enter 换行";

    final StudioChatInput input = new StudioChatInput();
    final StudioDeskAttachments attachments = new StudioDeskAttachments();
    private String citation = "", excerpt = "";

    void cite(int edition, int page, String excerpt) {
        if (edition < 1 || page < 1) throw new IllegalArgumentException("PDF editions and pages start at 1");
        citation = "引用 PDF 第 " + edition + " 版 · 第 " + page + " 页";
        this.excerpt = excerpt == null || excerpt.isBlank() ? "" : excerpt;
    }

    void clearCitation() {
        citation = "";
        excerpt = "";
    }

    void clear() {
        input.replace("");
        clearCitation();
        attachments.clear();
    }

    // A reference is context for a question, never an instruction on its own.
    boolean hasCitation() { return !citation.isEmpty(); }

    boolean hasContent() { return attachments.size() > 0 || !StudioDialogue.blankDraft(input.text()); }

    String text() {
        if (!hasContent()) return "";
        String message = StudioDialogue.blankDraft(input.text()) ? "请查看所附资料。" : input.text();
        if (citation.isEmpty()) return message;
        String quote = excerpt.isEmpty() ? "" : "原文「" + excerpt + "」\n";
        return "【" + citation + "，如需修改请以当前工作版为准】\n" + quote + "\n" + message;
    }

    void paint(StudioCanvas c, int x, int y, int width, int height, boolean focus, boolean enabled, String hint) {
        var composer = new StudioMessageComposer(c, x, y, width);
        String reference = excerpt.isEmpty() ? citation : citation + "　" + StudioPool.preview(excerpt);
        String placeholder = attachments.size() == 0 ? c.tr("ui.chatPage.messageLaevateinn") : c.tr("ui.deskComposer.sendFilesOrAddA");
        composer.editor("desk_input", input, true, focus, focus, placeholder, reference);
        composer.attachments("desk_attach", attachments.size(), attachments.busy(), true);
        composer.send("desk_send", enabled && !attachments.busy() && hasContent());

        String notice = c.caption(attachments.notice());
        String files = notice.isBlank() ? attachments.summary() : notice;
        // Keep the paper's delivery and save status visible even while the attachment list changes.
        String right = files.isBlank() ? c.caption(SHORTCUTS) : hint;
        int rightX = x + width - 8 - c.width(right, 16);
        int baseline = y + height - 9;
        c.lines(files.isBlank() ? hint : files, x + 8, baseline, rightX - x - 28, 16, 1,
                notice.isBlank() ? MUTED : WARM);
        c.text(right, rightX, baseline, 16, MUTED);
    }
}
