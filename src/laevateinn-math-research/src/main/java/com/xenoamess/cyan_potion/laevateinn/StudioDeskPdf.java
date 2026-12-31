package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import java.awt.Color;

/** The paper's conversation and its PDF share the same title and view selector. */
final class StudioDeskPdf {
    private static final Color INK = new Color(0x143e37), GOLD = new Color(0x89591c);
    private static final Color RULE = new Color(0xccb487), MUTED = new Color(0x52665c);

    private StudioDeskPdf() { }

    static boolean active(ResearchSession s) {
        return s.screen == ResearchSession.Screen.READER && s.reading == null && StudioResearch.hasRecord(s);
    }

    // Use only the shelf snapshot while painting. A source-only save must not displace a readable PDF.
    static int adjacent(ResearchSession s, int direction) {
        if (direction == 0 || s.paper == null) return 0;
        int step = Integer.signum(direction);
        return readable(s, s.edition + step, step);
    }

    static int latest(ResearchSession s) {
        return s.paper == null ? 0 : readable(s, s.paper.versions().size(), -1);
    }

    private static int readable(ResearchSession s, int from, int step) {
        var versions = s.paper.versions();
        for (int number = from; number > 0 && number <= versions.size(); number += step) {
            var v = versions.get(number - 1);
            if (v.number() == number && v.pdf().isPresent()) return number;
        }
        return 0;
    }

    static void currentTab(StudioCanvas c, String label, int x) {
        c.g.setColor(new Color(0xffe3ae));
        c.g.fillRoundRect(x, 110, 145, 45, 14, 14);
        c.g.setColor(INK);
        c.g.fillRoundRect(x + 12, 152, 121, 3, 3, 3);
        c.text(label, x + (145 - c.width(label, 22)) / 2, 141, 22, INK);
    }

    static void paperTitle(StudioCanvas c, ResearchSession s, int renameX) {
        var clip = c.g.getClip();
        try {
            c.g.clipRect(64, 106, renameX - 76, 51);
            c.lines(StudioPool.preview(s.displayTitle(s.paper)), 67, 142, renameX - 98, 25, 1, INK);
        } finally {
            c.g.setClip(clip);
        }
        c.button("paper_rename", "改名", renameX, 110, 80, 45, false, true);
    }

    static void paint(StudioCanvas c, ResearchSession s, boolean visible) {
        boolean busy = !s.progress.isEmpty();
        paperTitle(c, s, 646);
        c.button("reader_close", "研究对话", 740, 110, 145, 45, false, false);
        currentTab(c, "论文 PDF", 895);
        c.button("paper_tools", "版本与工具", 1055, 110, 143, 45, false, false);
        if (visible) {
            String lecture = "单独" + StudioCanvas.chatLabel(s);
            if (busy) c.disabledButton(lecture, 1210, 110, 165, 45);
            else c.button("chat", lecture, 1210, 110, 165, 45, false, true);
            String status = s.edition < s.paper.versions().size() ? "历史版只读"
                    : s.kind == Notebook.Kind.COMPLETED ? "已上架" : "最新存档";
            c.text(status, 64, 241, 16, GOLD);
            c.text("左右键翻页", 62, 540, 15, INK);
            c.text("上下键滚动", 62, 566, 15, INK);
            c.text("Esc 回对话", 62, 592, 15, INK);
        }

        int latest = latest(s);
        if (!visible) {
            String hint = latest == 0 ? "还没有生成 PDF" : "本版暂无 PDF";
            c.text(hint, 720 - c.width(hint, 24) / 2, 474, 24, MUTED);
            if (latest == 0) return;
        }
        c.g.setColor(RULE);
        c.g.drawLine(60, 801, 1380, 801);
        if (adjacent(s, -1) != 0) c.button("older", "上一版", 60, 812, 112, 44, false, false);
        else c.disabledButton("上一版", 60, 812, 112, 44);
        if (adjacent(s, 1) != 0) c.button("newer", "下一版", 184, 812, 112, 44, false, false);
        else c.disabledButton("下一版", 184, 812, 112, 44);
        if (s.edition > 1) c.button("diff", "对比前版原稿", 308, 812, 126, 44, false, false);
        if (latest > 0 && latest != s.edition) c.text("第 " + latest + " 版可读", 456, 841, 20, GOLD);
        String message = busy ? s.progress : s.message;
        int y = message.contains("\n") || c.width(message, 16) > 532 ? 829 : 840;
        c.lines(message, 640, y, 538, 16, 2, MUTED);
        if (busy) c.button("cancel", "取消", 1196, 812, 179, 44, false, true);
        else if (visible) c.button("desk_cite", s.readTools.passage(s) == null ? "引用本页提问" : "引用本段提问",
                1196, 812, 179, 44, true, true);
    }
}
