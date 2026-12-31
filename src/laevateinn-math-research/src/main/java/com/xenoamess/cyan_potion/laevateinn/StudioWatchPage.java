package com.xenoamess.cyan_potion.laevateinn;

import java.awt.Color;

/** Navigation is local. Configuration and all network actions require a desktop gesture. */
final class StudioWatchPage {
    private static final Color INK = new Color(0x143e37), MUTED = new Color(0x51645b),
            BRASS = new Color(0x93602c), RULE = new Color(0xd5c297);

    private StudioWatchPage() { }

    static void paint(StudioCanvas c, ResearchSession s) {
        c.title("文献跟踪", 80, 160, 35, INK);
        c.button("watch_back", s.watchFromPaper() ? "返回论文工具" : "返回研究设置", 662, 118, 157, 46, false, false);
        c.text(intro(s), 82, 202, 19, s.progress.isEmpty() ? MUTED : BRASS);
        section(c, s, 248, "01", "跟踪设置", "选择论文、公开来源和检查周期。", "watch_settings", "设置范围");
        section(c, s, 360, "02", "检查新动向", "按保存的范围查询。不会上传稿件或私人笔记。", "watch_check", "现在检查");
        section(c, s, 472, "03", "跟踪记录", "在本机回顾索引线索。请在引用之前核对原文。", "watch_history", "查看记录");
        c.g.setColor(RULE);
        c.g.drawLine(82, 573, 818, 573);
        c.lines(s.watchNote(), 84, 613, 725, 18, 2, INK);
        c.lines("检查使用公开索引，不使用 ChatGPT 方案。游戏关闭后暂停检查。", 84, 698, 728, 17, 1, MUTED);
    }

    static String intro(ResearchSession s) {
        if (!s.progress.isEmpty()) {
            String when = s.chat.busy() ? "正在与莱雯婷对话。对话结束后" : "正在处理其他任务。任务结束后";
            return when + "可设置范围、检查新动向和查看记录。";
        }
        return s.watchFromPaper() ? "从本篇开始，可在设置中选定跟踪范围。" : "只查询你选定的公开资料。默认关闭。";
    }

    private static void section(StudioCanvas c, ResearchSession s, int y, String number, String title, String hint,
                                String id, String action) {
        c.g.setColor(RULE);
        c.g.drawLine(82, y - 22, 818, y - 22);
        c.text(number, 84, y + 17, 17, BRASS);
        c.title(title, 132, y + 18, 24, INK);
        c.text(hint, 132, y + 57, 18, MUTED);
        c.publicationButton(s, id, action, 655, y + 1, 164, 48, id.equals("watch_settings"));
    }
}
