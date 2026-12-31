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
        c.title("论文工具", 78, 159, 36, INK);
        if (s.execution.debugEnabled()) c.button("literature_watch", "文献跟踪", 486, 120, 146, 48, false, false);
        if (saved) {
            String status = imported ? "导入副本  ·  只读" : old ? "历史版本  ·  只读"
                    : editable ? "本机草稿" : s.kind == Notebook.Kind.COMPLETED ? "已上架  ·  只读" : "只读";
            c.text("第 " + s.edition + " 版   ·   " + status, 254, 157, 18, GOLD);
        } else {
            c.text(hasRecord && s.paper.versions().isEmpty() ? "尚未生成第一版" : "未选中已保存版本", 254, 157, 18, GOLD);
        }
        if (s.paper != null && (!imported || saved))
            c.button("folder", imported ? "打开副本目录" : "打开论文目录", 646, 120, 184, 48, false, true);
        c.lines(s.paper == null ? "请先在书架选择论文。" : s.paper.title(), 81, 197, 740, 20, 1, INK);

        section(c, hasRecord ? "研究稿件" : "稿件检查", 242);
        if (saved && !imported && s.edition > 1)
            c.button("diff", "对比前版", hasRecord ? 326 : 672, 213, 158, 40, false, false);
        if (hasRecord) {
            c.button("manuscript", "稿件操作", 197, 213, 120, 40, false, false);
            c.button("research_record", "研究记录", 499, 213, 158, 40, false, false);
            if (s.progress.isEmpty()) c.button("timeline", "研究历程", 672, 213, 158, 40, false, false);
        }
        if (editable) {
            entry(c, "preflight", "源码预检", "只读检查本版 main.tex，不编译，不含另存的「TeX 原稿」。", 262, false);
            entry(c, "citations", "引用索引", "在本版源码中定位引文和文献键，不解析 PDF。", 328, false);
        } else {
            c.title("源码预检与引用索引", 85, 300, 23, MUTED);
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
            if (imported && saved)
                c.button("assistants", "研究助手", old ? 444 : 646, 264, 184, 48, false, false);
            if (old) c.button("newer", "下一版", 646, 264, 184, 48, false, false);
            c.lines(hint, 85, 342, 740, 19, 2, MUTED);
        }
        section(c, "本机环境", 417);
        entry(c, "check_library", "检查论文库", "只读检查当前论文集合，保留原件。", 437, false);
        entry(c, "tools_scan", "查找研究工具", "在本机查找工具，不运行或安装程序。", 503, true);

        section(c, "资料导出", 592);
        if (s.paper != null) projectButton(c, 222, 563);
        if (s.progress.isEmpty()) {
            if (saved && !imported)
                c.button("rebuild_zip", "重建脱敏包", 434, 563, 189, 44, false, true);
            c.button("verify_zip", "独立复编", 646, 563, 184, 44, false, true);
        }
        String archive = saved ? String.format(java.util.Locale.ROOT, "editions/v%03d/", s.edition) : "";
        if (missingImport) {
            c.text("未找到导入的 PDF，无法导出原稿快照。请点「检查论文库」核对存档。", 85, 652, 19, MUTED);
            if (saved) c.text("请核对缺失的文件   " + archive + "main.pdf", 84, 710, 17, MUTED);
        } else if (saved) {
            if (s.legacyText && !pdf) {
                c.text("本版收录了旧主稿，没有 PDF。可从副本目录取出原稿。", 85, 652, 19, MUTED);
                c.text("主稿位置   " + archive + "main.tex", 84, 710, 17, MUTED);
            } else {
                String contents = imported ? "仅打包本版 PDF 副本。"
                        : pdf ? "默认打包源码和 PDF，可只选一项。" : "仅打包本版源码，不含 PDF。";
                entry(c, "export_zip", "导出原稿快照", contents + "文件可能包含署名，请在确认前核对。", 619, true);
                c.text("打开目录后查看本版存档   " + archive + (imported ? "main.pdf" : "main.tex"), 84, 710, 17, MUTED);
            }
        } else {
            c.text(s.paper == null ? "请先在书架打开论文。" : "现在可以导出论文工程。保存第一版稿件后还可单独导出原稿快照。", 85, 652, 19, MUTED);
        }
    }

    static void projectButton(StudioCanvas c, int x, int y) {
        c.button("project_zip", "导出论文工程", x, y, 184, 44, false, true);
    }

    private static void section(StudioCanvas c, String title, int y) {
        c.title(title, 82, y, 23, GOLD);
        c.g.setColor(RULE);
        c.g.drawLine(209, y - 8, 831, y - 8);
        c.g.fillPolygon(new int[]{827, 833, 839, 833}, new int[]{y - 8, y - 14, y - 8, y - 2}, 4);
    }

    private static void entry(StudioCanvas c, String id, String label, String note, int y, boolean nativeOnly) {
        c.button(id, label, 82, y, 184, 49, "export_zip".equals(id), nativeOnly);
        c.lines(note, 293, y + 31, 535, 18, 2, INK);
    }
}
