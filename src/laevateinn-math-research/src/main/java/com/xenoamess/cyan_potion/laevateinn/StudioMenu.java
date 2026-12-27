package com.xenoamess.cyan_potion.laevateinn;

import java.awt.Color;

/** Index and quick reference for the research room. */
final class StudioMenu {
    private static final Color INK = new Color(0x143E37);
    private static final Color GOLD = new Color(0x97601E);
    private static final Color FOIL = new Color(0xFFDD95);
    private static final Color RULE = new Color(0xCCB487);

    private StudioMenu() { }

    static void paint(StudioCanvas c, ResearchSession s) {
        c.title("更多功能", 78, 159, 36, INK);
        c.text("Esc  回研究室", 706, 155, 18, GOLD);

        section(c, "01", "窗边的故事", 207);
        entry(c, "prologue", "重读序章", "回到初见的雨天，听莱雯婷问「今天，我们研究什么？」", 229, true);
        entry(c, "daily", "窗边日常", "读信、编辑日历提醒、去博士讲堂，或调整日常设置。", 296, false);

        section(c, "02", "研究管理", 397);
        entry(c, "resources", "研究状态", s.progress.isEmpty()
                ? "查看研究任务和本机的资源用量。" : "查看正在进行的请求和本机的资源用量。", 419, false);
        entry(c, "accounts", "账号管理", "选择 ChatGPT 账号，核对授权和用量。", 486, false);

        section(c, "03", "使用帮助", 587);
        entry(c, "guide", "操作手册", "查看开题、选刊、取稿路线和各页面的快捷键。", 609, false);
    }

    static void guide(StudioCanvas c) {
        c.title("操作手册", 78, 159, 36, INK);
        c.button("keymap", "修改快捷键", 352, 122, 151, 45, true, true);
        c.button("daily", "窗边日常", 516, 122, 151, 45, false, false);
        c.button("more", "Esc 返回菜单", 680, 122, 160, 45, false, false);

        section(c, "01", "常用研究路线", 196);
        row(c, "开题与续写", "思维池选卡点「写论文」。续写时从书架打开研究笔记。", 225);
        row(c, "保存首稿", "在研究桌点「写英文草稿」，首行写标题，换行写正文。", 250);
        row(c, "调整计划", "点「研究记录」改优化目标、固定 Lean 或查本步规范。", 275);
        row(c, "选刊与审稿", "保存后从「研究记录」进「研究助手」，左右翻页找工具。", 300);

        section(c, "02", "常用快捷键", 336);
        row(c, "默认 F1–F4 / Alt+1–4", "依次打开研究室、思维池、书架和研究设置。可改绑。", 364);
        row(c, "Tab", "研究室按 Tab 进思维池，池内再按可切换垃圾桶。", 389);
        row(c, "Ctrl + V", "在思维池手录题卡，在研究桌编辑最新草稿。再按可粘贴。", 414);
        row(c, "回车或空格", "思维池选卡后可开题。揭牌时按空格或 Esc 跳过。", 439);
        row(c, "方向键与滚轮", "左右翻页或翻信。放大阅读时按上下键或滚动滚轮。", 464);
        row(c, "Esc 或鼠标右键", "手册回菜单，研究助手回研究记录，研究桌回书架。", 489);
        row(c, "窗边日常", "信箱或讲堂按 Esc 回日常，再按一次回研究室。", 514);

        section(c, "03", "本地存档", 547);
        c.text("题卡和设置默认在主目录的 .laevateinn，论文默认在游戏目录的 researches。", 83, 578, 18, INK);
        c.text("在研究桌点「打开目录」取稿。切换目录不会搬动旧稿，切回原目录可续写。", 83, 604, 18, INK);

        section(c, "04", "ChatGPT 方案", 642);
        c.text("手录、写稿和阅读可离线完成。联网抽题或讨论需先登录并授权 ChatGPT 方案。", 83, 673, 18, INK);
        c.text("发送前请核对材料，请求会计入用量。到「账号管理」点「管理用量」查看。", 83, 699, 18, INK);
    }

    private static void section(StudioCanvas c, String number, String title, int y) {
        c.g.setColor(INK);
        c.g.fillRoundRect(80, y - 24, 46, 33, 9, 9);
        c.g.setColor(RULE);
        c.g.drawRoundRect(82, y - 22, 42, 29, 8, 8);
        c.text(number, 93, y - 1, 17, FOIL);
        c.title(title, 142, y, 23, GOLD);
        c.g.setColor(RULE);
        c.g.drawLine(320, y - 8, 830, y - 8);
        c.g.fillPolygon(new int[]{829, 835, 841, 835}, new int[]{y - 8, y - 14, y - 8, y - 2}, 4);
    }

    private static void entry(StudioCanvas c, String id, String label, String description, int y, boolean gold) {
        c.button(id, label, 82, y, 184, 54, gold, false);
        c.lines(description, 294, y + 35, 546, 18, 1, INK);
    }

    private static void row(StudioCanvas c, String label, String action, int y) {
        c.text(label, 83, y, 18, GOLD);
        c.text(action, 295, y, 18, INK);
    }
}
