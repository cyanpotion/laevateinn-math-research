package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import java.awt.Color;

/** Desk tools for the selected edition. Rendering never starts a scan or exports files. */
final class StudioPaperTools {
    private static final Color INK = new Color(0x143e37), GOLD = new Color(0x97601e);
    private static final Color RULE = new Color(0xccb487), MUTED = new Color(0x57685f);

    private StudioPaperTools() { }

    static void paint(StudioCanvas c, ResearchSession s) {
        boolean saved = s.paper != null && s.edition > 0 && s.edition <= s.paper.versions().size()
                && s.paper.versions().get(s.edition - 1).number() == s.edition;
        boolean hasRecord = StudioResearch.hasRecord(s);
        boolean editable = saved && s.edition == s.paper.versions().size()
                && s.kind == Notebook.Kind.NOTES && hasRecord;
        boolean imported = s.kind == Notebook.Kind.IMPORTED;
        boolean pdf = saved && s.paper.versions().get(s.edition - 1).pdf().isPresent();
        boolean missingImport = imported && !pdf && !s.legacyText;
        boolean old = saved && s.edition < s.paper.versions().size();
        StudioPaperHeader.paint(c, s, StudioPaperHeader.Tab.TOOLS);
        if (saved) {
            String status = imported ? "导入副本  ·  只读" : old ? "历史版本  ·  只读"
                    : editable ? "本机草稿" : s.kind == Notebook.Kind.COMPLETED ? "已上架  ·  只读" : "只读";
            c.title("第 " + s.edition + " 版   ·   " + status, 68, 213, 23, INK);
        } else {
            String status = s.paper == null ? "请先在书架选择论文。"
                    : hasRecord && s.paper.versions().isEmpty() ? "尚未生成第一版" : "未选中已保存版本";
            c.title(status, 68, 213, 23, INK);
        }
        if (s.execution.debugEnabled()) c.button("literature_watch", "文献跟踪", 824, 182, 150, 45, false, false);
        if (s.paper != null) {
            if (!imported || saved)
                c.button("folder", imported ? "打开副本目录" : "打开论文目录", 989, 182, 184, 45, false, true);
            c.button("manuscript_back", "返回稿件", 1188, 182, 187, 45, true, false);
        }

        c.g.setColor(RULE);
        c.g.drawLine(798, 253, 798, 712);
        section(c, hasRecord ? "研究稿件" : "稿件检查", 68, 272, 769);
        if (hasRecord) {
            c.button("manuscript", "稿件操作", 68, 294, 138, 44, false, false);
            c.button("research_record", "研究记录", 218, 294, 138, 44, false, false);
            if (s.progress.isEmpty()) c.button("timeline", "研究历程", 368, 294, 138, 44, false, false);
        } else if (imported && saved) c.button("assistants", "研究助手", 68, 294, 138, 44, false, false);
        if (saved && !imported && s.edition > 1)
            c.button("diff", "对比前版", hasRecord ? 518 : 68, 294, 131, 44, false, false);
        if (old) c.button("newer", "下一版", hasRecord ? 661 : 218, 294, 108, 44, false, false);

        if (editable) {
            entry(c, "preflight", "源码预检", "只读检查 main.tex，不编译，不含另存的 TeX 原稿。", 363, false);
            entry(c, "citations", "引用索引", "在本版源码中定位引文和文献键，不解析 PDF。", 433, false);
        } else {
            c.title("源码预检与引用索引", 68, 390, 21, MUTED);
            String hint;
            if (missingImport) hint = "导入副本只读，未找到可供检查的稿件。";
            else if (!saved) hint = "生成第一版稿件后即可使用。";
            else if (s.legacyText) hint = "历史材料仅供查阅。请返回研究桌查看原稿，旧证据不会自动生效。";
            else if (imported) hint = "本机只导入了 PDF，没有可供检查的 TeX 原稿。原文件仍在导入前的位置。";
            else if (s.kind == Notebook.Kind.COMPLETED) hint = "上架论文仅供阅读。可打开论文目录查看原稿，或导出所选版本。";
            else if (old && hasRecord) {
                hint = "两项检查只适用于最新草稿。点「下一版」回到研究桌，切到第 "
                        + s.paper.versions().size() + " 版后再打开工具。";
            } else hint = "这篇笔记缺少研究记录。请打开论文目录核对稿件。";
            c.lines(hint, 68, 431, 701, 19, 2, MUTED);
        }
        section(c, "本机环境", 68, 534, 769);
        entry(c, "check_library", "检查论文库", "只读检查当前论文集合，保留原件。", 559, false);
        entry(c, "tools_scan", "查找研究工具", "在本机查找工具，不运行或安装程序。", 629, true);

        section(c, "原稿快照", 824, 272, 1375);
        String archive = saved ? String.format(java.util.Locale.ROOT, "editions/v%03d/", s.edition) : "";
        if (missingImport) {
            c.lines("未找到导入的 PDF，无法导出原稿快照。请点「检查论文库」核对存档。", 824, 325, 551, 19, 2, MUTED);
            if (saved) c.text("请核对缺失的文件   " + archive + "main.pdf", 824, 404, 17, MUTED);
        } else if (saved) {
            if (s.legacyText && !pdf) {
                c.lines("本版收录了旧主稿，没有 PDF。可从副本目录取出原稿。", 824, 325, 551, 19, 2, MUTED);
                c.text("主稿位置   " + archive + "main.tex", 824, 404, 17, MUTED);
            } else {
                String contents = imported ? "仅打包本版 PDF 副本。"
                        : pdf ? "默认打包源码和 PDF，可只选一项。" : "仅打包本版源码，不含 PDF。";
                c.button("export_zip", "导出原稿快照", 824, 294, 184, 45, true, true);
                c.lines(contents + "\n文件可能包含署名，请在确认前核对。", 824, 387, 551, 19, 2, INK);
                c.text("本版存档   " + archive + (imported ? "main.pdf" : "main.tex"), 824, 464, 17, MUTED);
            }
        } else {
            c.lines(s.paper == null ? "请先在书架打开论文。" : "保存第一版稿件后，可单独导出该版的原稿快照。",
                    824, 325, 551, 19, 2, MUTED);
        }
        section(c, "脱敏复现包", 824, 534, 1375);
        c.publicationButton(s, "verify_zip", "独立复编", 824, 559, 184, 49, false);
        if (saved && !imported) c.publicationButton(s, "rebuild_zip", "重建脱敏包", 1024, 559, 184, 49, false);
        c.lines("选择已有的脱敏包，检查其中的材料能否在本机重新编译。", 824, 659, 551, 18, 2, INK);
        footer(c, s);
    }

    private static void section(StudioCanvas c, String title, int x, int y, int right) {
        c.title(title, x, y, 23, GOLD);
        c.g.setColor(RULE);
        c.g.drawLine(x + c.width(title, 23) + 20, y - 8, right, y - 8);
    }

    private static void entry(StudioCanvas c, String id, String label, String note, int y, boolean nativeOnly) {
        c.button(id, label, 68, y, 184, 49, false, nativeOnly);
        c.lines(note, 272, y + 31, 496, 18, 2, INK);
    }

    private static void footer(StudioCanvas c, ResearchSession s) {
        c.g.setColor(RULE);
        c.g.drawLine(68, 737, 1375, 737);
        boolean busy = !s.progress.isEmpty();
        boolean replying = !busy && s.chat.busy();
        String message = busy ? s.progress : s.message;
        int width = s.canQueueConversation() ? 795 : s.canSteer() || replying ? 947 : 1090;
        int y = message.contains("\n") || c.width(message, 18) > width - 6 ? 782 : 812;
        c.lines(message, 68, y, width, 18, 3, MUTED);
        if (s.canQueueConversation()) c.button("next_message", s.hasQueuedConversation() ? "编辑排队" : "排队",
                894, 782, 130, 47, false, true);
        if (s.canSteer()) c.button("steer", "插话", 1040, 782, 130, 47, true, true);
        else if (replying) c.button("cancel", "停止回复", 1040, 782, 130, 47, false, true);
        if (busy) c.button("cancel", "取消", 1188, 782, 187, 47, false, true);
        else c.button("chat", s.chat.anyBusy() ? "回到对话" : StudioCanvas.chatLabel(s),
                1188, 782, 187, 47, false, true);
    }
}
