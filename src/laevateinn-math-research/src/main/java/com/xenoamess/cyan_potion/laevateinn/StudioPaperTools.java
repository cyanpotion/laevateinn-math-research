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
        boolean editable = saved && s.edition == s.paper.versions().size()
                && s.kind == Notebook.Kind.NOTES && s.run != null;
        c.title("论文工具", 78, 159, 36, INK);
        c.text(saved ? "第 " + s.edition + " 版" + (editable ? "   ·   本机草稿" : "   ·   只读")
                : "未选中已保存版本", 254, 157, 18, GOLD);
        c.lines(s.paper == null ? "请先在书架选择论文。" : s.paper.title(), 81, 197, 740, 20, 1, INK);

        section(c, "稿件检查", 242);
        if (editable) {
            entry(c, "preflight", "源码预检", "只读检查 TeX 源码，不编译稿件或运行命令。", 262, false);
            entry(c, "citations", "引用索引", "整理本机引用位置与文献键，文献内容仍需核对。", 328, false);
        } else {
            c.title("源码预检与引用索引", 85, 300, 23, MUTED);
            c.text(!saved ? "保存第一份草稿后即可使用。" : "请切换到最新的可编辑研究笔记。",
                    85, 345, 19, MUTED);
        }
        section(c, "本机环境", 417);
        entry(c, "check_library", "检查论文库", "只读检查当前论文集合，保留原件。", 437, false);
        entry(c, "tools_scan", "查找研究工具", "在本机查找工具，不运行或安装程序。", 503, true);

        section(c, "资料导出", 592);
        if (saved) {
            entry(c, "export_zip", "导出复现包", "将所选版本打包为 ZIP。原稿可能包含署名，请在确认前核对。", 619, true);
        } else {
            c.text("请先保存草稿或选择书架上的已有版本，再导出复现包。", 85, 652, 19, MUTED);
        }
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
