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

        section(c, "01", "窗边的故事", 219);
        entry(c, "prologue", "重读序章", "回到初见的雨天，听莱雯婷问「今天，我们研究什么？」", 249, true);

        section(c, "02", "研究管理", 362);
        entry(c, "resources", "研究状态", s.progress.isEmpty()
                ? "查看研究任务和本机的资源用量。" : "查看正在进行的请求和本机的资源用量。", 392, false);
        entry(c, "accounts", "账号管理", "选择 ChatGPT 账号，核对授权和用量。", 471, false);

        section(c, "03", "使用帮助", 590);
        entry(c, "guide", "操作手册", "查找快捷键、存档位置和使用 ChatGPT 方案的说明。", 620, false);
    }

    static void guide(StudioCanvas c) {
        c.title("操作手册", 78, 159, 36, INK);
        c.button("more", "返回菜单", 686, 122, 154, 45, false, false);

        section(c, "01", "常用快捷键", 212);
        shortcut(c, "F1 至 F4  或  Alt + 1 至 4", "依次打开研究室、思维池、论文书架和研究设置。", 255);
        shortcut(c, "Tab", "在思维池和垃圾桶之间切换。", 291);
        shortcut(c, "Ctrl + V", "打开题卡或草稿编辑框，再按一次粘贴。", 327);
        shortcut(c, "方向键和滚轮", "放大阅读时，左右翻页，上下键或滚轮滚动书页。", 363);
        shortcut(c, "Esc  或  鼠标右键", "退出放大阅读，或从研究桌返回书架。", 399);

        section(c, "02", "本地存档", 452);
        c.text("题卡和设置默认保存在用户主目录的 .laevateinn 文件夹。", 83, 493, 18, INK);
        c.text("论文默认放在游戏目录的 researches 文件夹。切换目录不会搬动旧稿。", 83, 526, 18, INK);

        section(c, "03", "ChatGPT 方案", 579);
        c.text("手录题目、写草稿和阅读都可离线完成。联网抽题或讨论需先登录并授权。", 83, 620, 18, INK);
        c.text("发送前请核对资料。获准的请求会使用 ChatGPT 方案或额度。", 83, 653, 18, INK);
        c.text("在「账号管理」中点「管理用量」，可查看当前账号的用量。", 83, 686, 18, INK);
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

    private static void shortcut(StudioCanvas c, String keys, String action, int y) {
        c.text(keys, 83, y, 18, GOLD);
        c.text(action, 321, y, 18, INK);
    }
}
