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
    private record Row(Feature feature, String title, String hint) { }
    private static final List<Row> ROWS = List.of(
            new Row(Feature.CHAT, "ui.executionPage.chat", "ui.executionPage.chatHint"),
            new Row(Feature.DRAW, "ui.executionPage.draw", "ui.executionPage.drawHint"),
            new Row(Feature.RESEARCH, "ui.executionPage.research", "ui.executionPage.researchHint"),
            new Row(Feature.TEST, "ui.executionPage.test", "ui.executionPage.testHint"));

    private StudioExecutionPage() { }

    static void paint(StudioCanvas c, ResearchSession s) {
        c.accountPanel();
        c.boundedTitle(c.tr("ui.executionPage.backend"), LEFT, 225, 34, 190, INK);
        c.boundedText(c.tr("ui.executionPage.byDefaultCodexGoldenIs"), LEFT + 202, 222, 17, 370, GOLD);
        c.button("execution_back", c.tr("ui.executionPage.settings"), RIGHT - WIDTH, 191, WIDTH, 42, false, true);
        c.boundedText(c.tr("ui.executionPage.theDistributionPackageComesWith"), LEFT, 259, 18, RIGHT - LEFT, MUTED);
        c.boundedText(c.tr("ui.executionPage.directLimits"), LEFT, 284, 17, RIGHT - LEFT, MUTED);
        boolean enabled = !s.execution.damaged();
        for (int i = 0; i < ROWS.size(); i++) {
            Row row = ROWS.get(i);
            int y = 310 + i * 64;
            rule(c, y - 10);
            c.g.setColor(INK);
            c.g.fillRoundRect(LEFT, y + 8, 42, 28, 9, 9);
            c.text("0" + (i + 1), LEFT + 11, y + 28, 17, FOIL);
            c.boundedTitle(c.tr(row.title), LEFT + 56, y + 17, 23, 320, INK);
            c.boundedText(c.tr(row.hint), LEFT + 56, y + 43, 17, 320, MUTED);
            choices(c, y, row.feature.name(), s.execution.mode(row.feature), enabled);
        }
        rule(c, 556);
        c.title(c.tr("ui.executionPage.setEverythingTogether"), LEFT, 596, 23, GOLD);
        choices(c, 566, "all", null, enabled);
        c.boundedText(c.tr("ui.executionPage.thePapersThatHaveAlready"), LEFT, 645, 18, RIGHT - LEFT, INK);
        c.boundedText(c.tr("ui.executionPage.failed"), LEFT, 671, 17, RIGHT - LEFT, MUTED);
        c.boundedText(s.message, LEFT, 703, 17, RIGHT - LEFT, GOLD);
    }

    private static void rule(StudioCanvas c, int y) {
        c.g.setColor(RULE);
        c.g.drawLine(LEFT, y, RIGHT, y);
    }

    private static void choices(StudioCanvas c, int y, String key, Mode selected, boolean enabled) {
        for (Mode mode : Mode.values()) {
            int x = mode == Mode.DIRECT ? RIGHT - 2 * WIDTH - 14 : RIGHT - WIDTH;
            String label = selected == null ? c.tr(mode == Mode.DIRECT
                    ? "ui.executionPage.allAreDirectlyConnected" : "ui.executionPage.allCodex")
                    : mode == Mode.DIRECT ? c.tr("caption.chat.responsesDirectConnection") : mode.label();
            if (enabled) c.button(buttonId(key, mode), label, x, y, WIDTH, HEIGHT, selected == mode, true);
            else c.disabledButton(label, x, y, WIDTH, HEIGHT);
        }
    }

    private static String buttonId(String key, Mode mode) {
        return ("execution_" + key + "_" + mode.name()).toLowerCase(Locale.ROOT);
    }

    static boolean handle(ResearchSession s, String id) throws IOException {
        if (s.screen != ResearchSession.Screen.SETTINGS) return false;
        if (id.equals("execution_settings")) {
            s.executionOpen = true;
            var texts = s.language.texts();
            if (!s.execution.current()) s.message = texts.get("ui.executionPage.changed");
            else if (ROWS.stream().anyMatch(row -> s.execution.codex(row.feature)) && !s.codex.installed())
                s.message = texts.get("ui.executionPage.install");
            else s.message = texts.get("caption.executionPage.theSelectedReasoningPathWill");
            return true;
        }
        if (id.equals("execution_back")) {
            s.executionOpen = false;
            return true;
        }
        if (!s.executionOpen || s.execution.damaged()) return false;
        if (!s.execution.current()) {
            s.message = s.language.texts().get("ui.executionPage.changed");
            return true;
        }
        for (Mode mode : Mode.values()) {
            if (id.equals(buttonId("all", mode))) {
                s.execution.saveAll(mode);
                saved(s, "ui.executionPage.setEverythingTogether", mode);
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
        var texts = s.language.texts();
        s.message = mode == Mode.CODEX && !s.codex.installed() ? texts.get("ui.executionPage.install")
                : texts.get(title) + " · " + texts.get(mode == Mode.CODEX
                ? "caption.executionPage.theCodexHasBeenSelected" : "caption.executionPage.directConnectionHasBeenSelected");
    }
}
