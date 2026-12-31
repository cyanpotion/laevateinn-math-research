package com.xenoamess.cyan_potion.laevateinn;

import java.awt.Color;

/** One per paper. Changing the PDF reference leaves the draft and its undo history intact. */
final class StudioDeskComposer {
    private static final Color INK = new Color(0x143e37), MUTED = new Color(0x52665c);
    private static final String SHORTCUTS = "Enter 发送　Shift+Enter 换行";

    final StudioChatInput input = new StudioChatInput();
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
    }

    // A reference is context for a question, never an instruction on its own.
    boolean hasCitation() { return !citation.isEmpty(); }

    boolean hasContent() { return !input.text().isBlank(); }

    String text() {
        if (!hasContent()) return "";
        if (citation.isEmpty()) return input.text();
        String quote = excerpt.isEmpty() ? "" : "原文「" + excerpt + "」\n";
        return "【" + citation + "，如需修改请以当前工作版为准】\n" + quote + "\n" + input.text();
    }

    void paint(StudioCanvas c, int x, int y, int width, int height, boolean focus, boolean enabled, String hint) {
        var g = c.g;
        int right = x + width;
        int boxHeight = height - 32;
        int referenceHeight = citation.isEmpty() ? 0 : 34;
        int inputTop = y + referenceHeight;
        int inputHeight = boxHeight - referenceHeight;
        g.setColor(new Color(0xfffefa));
        g.fillRoundRect(x, y, width, boxHeight, 24, 24);
        g.setColor(focus || c.hovered("desk_input") ? INK : new Color(0x98ab96));
        g.drawRoundRect(x, y, width - 1, boxHeight - 1, 24, 24);

        if (!citation.isEmpty()) {
            String label = excerpt.isEmpty() ? citation : citation + "　" + StudioPool.preview(excerpt);
            c.lines(label, x + 16, y + 25, width - 150, 17, 1, INK);
            c.button("desk_uncite", "移除引用", right - 116, y + 5, 104, 28, false, true);
        }
        c.area("desk_input", x, inputTop, width - 128, inputHeight, true);
        if (input.text().isEmpty()) {
            c.text("告诉莱雯婷接下来怎么做", x + 20, inputTop + 30, 20, MUTED);
        }
        input.paint(c, x + 16, inputTop + 7, width - 152, inputHeight - 14, focus, focus);

        int sendY = y + boxHeight - 56;
        if (enabled && hasContent()) c.button("desk_send", "发送", right - 116, sendY, 104, 44, false, true);
        else c.disabledButton("发送", right - 116, sendY, 104, 44);

        int shortcutsX = right - 8 - c.width(SHORTCUTS, 16);
        int baseline = y + height - 9;
        c.lines(hint, x + 8, baseline, shortcutsX - x - 28, 16, 1, MUTED);
        c.text(SHORTCUTS, shortcutsX, baseline, 16, MUTED);
    }
}
