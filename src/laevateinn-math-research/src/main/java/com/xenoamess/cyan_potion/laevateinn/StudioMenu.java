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
        entry(c, "accounts", "账号管理", "启用或禁用账号，调整优先级，核对授权和用量。", 486, false);

        section(c, "03", "使用帮助", 587);
        entry(c, "guide", "操作手册", "查看开题、取稿、账号设置和常用快捷键。", 609, false);
    }

    static void guide(StudioCanvas c) {
        c.title("操作手册", 78, 159, 36, INK);
        c.button("keymap", "修改快捷键", 352, 122, 151, 45, true, true);
        c.button("daily", "窗边日常", 516, 122, 151, 45, false, false);
        c.button("more", "Esc 返回菜单", 680, 122, 160, 45, false, false);

        section(c, "01", "常用研究路线", 196);
        row(c, "思维池选题", "「单抽」目标 1 张，收满即停。选卡后点「写论文」。", 224);
        row(c, "请博士写首稿", "就绪后可调「优化目标」，点「自动研究」核对授权。", 247);
        row(c, "手写英文稿", "可选「快速笔记」或「正式排版」。排版后点「编辑正式稿」。", 270);
        row(c, "续写与研究记录", "书架打开最新版。存稿后从「研究记录」进「研究助手」。", 293);

        section(c, "02", "常用快捷键", 324);
        row(c, "默认 F1–F4 / Alt+1–4", "依次打开研究室、思维池、书架和研究设置。可改绑。", 352);
        row(c, "Tab", "研究室按 Tab 进思维池，池内再按可切换垃圾桶。", 375);
        row(c, "Ctrl + V", "在思维池手录题卡，在研究桌编辑最新稿。再按可粘贴。", 398);
        row(c, "回车或空格", "思维池选卡后可开题。揭牌时按空格或 Esc 跳过。", 421);
        row(c, "方向键与滚轮", "左右翻页或翻信。放大阅读时按上下键或滚动滚轮。", 444);
        row(c, "Esc 或鼠标右键", "手册回菜单，研究助手回研究记录，研究桌回书架。", 467);
        row(c, "窗边日常", "信箱或讲堂按 Esc 回日常，再按一次回研究室。", 490);

        section(c, "03", "本地存档与退出", 522);
        c.text("题卡和设置默认在主目录的 .laevateinn，论文默认在游戏目录的 researches。", 83, 550, 18, INK);
        c.text("手录、写稿和阅读可离线完成。研究桌点「打开目录」取稿，切换目录不会搬动旧稿。", 83, 573, 18, INK);
        c.text("点 × 收至托盘，托盘不可用时最小化。研究仍可继续。要结束游戏，请点「退出游戏」。", 83, 596, 18, INK);

        section(c, "04", "ChatGPT 方案", 628);
        c.text("到「研究设置 → 账号管理」登录并授权。登录后默认启用，点「禁用」保留登录。", 83, 656, 18, INK);
        c.text("新任务按顺序选首个可用账号。调序不转移原委托。发送前核对材料，用量查「管理用量」。", 83, 679, 18, INK);
        c.text("首选就绪且研究室空闲时，点「研究设置 → 测试方案连接」。确认发送例题可能消耗用量。", 83, 702, 18, INK);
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
