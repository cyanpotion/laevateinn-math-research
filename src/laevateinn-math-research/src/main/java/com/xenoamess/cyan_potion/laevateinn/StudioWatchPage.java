package com.xenoamess.cyan_potion.laevateinn;

import java.awt.Color;

/** Navigation is local. Configuration and all network actions require a desktop gesture. */
final class StudioWatchPage {
    private static final Color INK = new Color(0x143e37), MUTED = new Color(0x51645b),
            BRASS = new Color(0x93602c), RULE = new Color(0xd5c297);

    private StudioWatchPage() { }

    static void paint(StudioCanvas c, ResearchSession s) {
        c.title(c.tr("ui.paperTools.literatureWatch"), 80, 160, 35, INK);
        c.button("watch_back", s.watchFromPaper() ? c.tr("ui.watchPage.returnToPaperTools") : c.tr("ui.watchPage.returnToSettings"), 662, 118, 157, 46, false, false);
        c.text(intro(s), 82, 202, 19, s.progress.isEmpty() ? MUTED : BRASS);
        section(c, s, 248, "01", c.tr("ui.watchPage.trackingSettings"), c.tr("ui.watchPage.selectThePaperPublicSources"), "watch_settings", c.tr("ui.watchPage.setTheRange"));
        section(c, s, 360, "02", c.tr("ui.watchPage.examineNewTrends"), c.tr("ui.watchPage.searchByTheScopeOf"), "watch_check", c.tr("ui.watchPage.nowLetSConductThe"));
        section(c, s, 472, "03", c.tr("ui.watchPage.trackingRecords"), c.tr("ui.watchPage.reviewTheIndexCluesOn"), "watch_history", c.tr("ui.watchPage.viewRecords"));
        c.g.setColor(RULE);
        c.g.drawLine(82, 573, 818, 573);
        c.lines(s.watchNote(), 84, 613, 725, 18, 2, INK);
        c.lines(c.tr("ui.watchPage.checkTheUseOfThe"), 84, 698, 728, 17, 1, MUTED);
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
