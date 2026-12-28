package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.StudioExecution.Feature;
import com.xenoamess.cyan_potion.laevateinn.StudioExecution.Mode;

import java.awt.Color;
import java.io.IOException;
import java.util.List;
import java.util.Locale;

/** Local inference preferences. Existing papers keep the channel recorded when they were opened. */
final class StudioExecutionPage {
    private static final Color INK = new Color(0x143E37), GOLD = new Color(0x8A541B),
            MUTED = new Color(0x51645B), RULE = new Color(0xCCB487), FOIL = new Color(0xFFDD95);
    private static final int LEFT = 78, RIGHT = 844, WIDTH = 181, HEIGHT = 46;
    private static final String INSTALL = "未安装 Codex。请核对发行包是否完整，再点「检查 Codex」。";
    private static final String DAMAGED = "无法读取推理通道设置，已保留原文件。请检查本机档案后重新打开游戏。";
    private record Row(Feature feature, String title, String hint) { }
    private static final List<Row> ROWS = List.of(
            new Row(Feature.CHAT, "和博士聊聊", "研究室里的日常对话"),
            new Row(Feature.DRAW, "选题抽卡", "在思维池生成研究选题"),
            new Row(Feature.RESEARCH, "新论文", "问博士、论文讨论和自动研究"),
            new Row(Feature.TEST, "测试方案连接", "检查当前账号的模型连接"));

    private StudioExecutionPage() { }

    static void paint(StudioCanvas c, ResearchSession s) {
        c.accountPanel();
        boolean damaged = s.execution.damaged();
        c.title("推理通道", LEFT, 225, 36, INK);
        if (!damaged) c.text("默认使用 Codex  ·  金色为当前选择", LEFT + 175, 222, 17, GOLD);
        c.button("execution_back", "返回设置", RIGHT - WIDTH, 191, WIDTH, 42, false, true);
        c.text("发行包自带原版 Codex。直连由游戏发送请求。通道不可用时不会自动切换。", LEFT, 263, 18, MUTED);
        for (int i = 0; i < ROWS.size(); i++) {
            Row row = ROWS.get(i);
            int y = 296 + i * 70;
            rule(c, y - 14);
            c.g.setColor(INK);
            c.g.fillRoundRect(LEFT, y + 8, 42, 28, 9, 9);
            c.text("0" + (i + 1), LEFT + 11, y + 28, 17, FOIL);
            c.title(row.title, LEFT + 56, y + 16, 23, INK);
            c.text(row.hint, LEFT + 56, y + 45, 17, MUTED);
            choices(c, y, row.feature.name(), s.execution.mode(row.feature), damaged);
        }
        rule(c, 562);
        c.title("统一设置", LEFT, 608, 23, GOLD);
        choices(c, 578, "all", null, damaged);
        c.text("已开题论文沿用原通道。盲核、抽卡和聊天均不使用本机工具。", LEFT, 661, 19, INK);
        c.lines(damaged ? DAMAGED : s.message, LEFT, 698, RIGHT - LEFT, 17, 1, GOLD);
    }

    private static void rule(StudioCanvas c, int y) {
        c.g.setColor(RULE);
        c.g.drawLine(LEFT, y, RIGHT, y);
    }

    private static void choices(StudioCanvas c, int y, String key, Mode selected, boolean damaged) {
        for (Mode mode : Mode.values()) {
            int x = mode == Mode.DIRECT ? RIGHT - 2 * WIDTH - 14 : RIGHT - WIDTH;
            String label = selected != null ? mode.label() : mode == Mode.DIRECT ? "全部直连" : "全部 Codex";
            if (damaged) c.disabledButton(label, x, y, WIDTH, HEIGHT);
            else c.button(buttonId(key, mode), label, x, y, WIDTH, HEIGHT, selected == mode, true);
        }
    }

    private static String buttonId(String key, Mode mode) {
        return ("execution_" + key + "_" + mode.name()).toLowerCase(Locale.ROOT);
    }

    static boolean handle(ResearchSession s, String id) throws IOException {
        if (id.equals("execution_settings")) {
            s.executionOpen = true;
            if (s.execution.damaged()) s.message = DAMAGED;
            else if (ROWS.stream().anyMatch(row -> s.execution.codex(row.feature)) && !s.codex.installed())
                s.message = INSTALL;
            else s.message = "推理通道的选择会自动保存在本机。";
            return true;
        }
        if (id.equals("execution_back")) {
            s.executionOpen = false;
            return true;
        }
        if (!s.executionOpen || s.execution.damaged()) return false;
        for (Mode mode : Mode.values()) {
            if (id.equals(buttonId("all", mode))) {
                s.execution.saveAll(mode);
                saved(s, "全部四项", mode);
                return true;
            }
            for (Row row : ROWS) {
                if (id.equals(buttonId(row.feature.name(), mode))) {
                    s.execution.save(row.feature, mode);
                    saved(s, row.title, mode);
                    return true;
                }
            }
        }
        return false;
    }

    private static void saved(ResearchSession s, String title, Mode mode) {
        s.message = title + (mode == Mode.CODEX ? "已选择 Codex。" : "已选择直连。")
                + (mode == Mode.CODEX && !s.codex.installed() ? INSTALL : "");
    }
}
