package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.codex.CodexAppServer;
import java.awt.Color;

/** One place to inspect optional tools before choosing an account or starting a turn. */
final class StudioCapabilitiesPage {
    private static final Color INK = new Color(0x143e37), GOLD = new Color(0x875124), RULE = new Color(0xd9c397);
    private StudioCapabilitiesPage() { }

    static void paint(StudioCanvas c, ResearchSession s) {
        c.accountPanel();
        c.title(c.tr("ui.tools.title"), 77, 232, 34, INK);
        c.boundedText(c.tr("ui.settingsPage.codex") + CodexAppServer.REQUIRED_VERSION, 425, 229, 18, 192, GOLD);
        c.button("capabilities_back", c.tr("ui.executionPage.settings"), 645, 196, 198, 46, false, true);
        boolean enabled = s.questions.approvalsEnabled();
        row(c, 0, "tool_approvals", enabled ? "ui.tools.disable" : "ui.tools.enable",
                enabled ? "ui.tools.enabled" : "ui.tools.disabled", enabled || !s.researchInProgress(), enabled);
        row(c, 1, "mcp_settings", "ui.mcp.title", "ui.tools.mcp", true, false);
        row(c, 2, "ext_open", "ui.ext.title", "ui.tools.extensions", true, false);
        row(c, 3, "media_open", "ui.tools.media", "ui.tools.mediaInfo", true, false);
        row(c, 4, "realtime", "realtime.title", "ui.tools.voice", true, false);
    }

    private static void row(StudioCanvas c, int index, String id, String title, String detail,
                            boolean available, boolean active) {
        int y = 261 + 89 * index;
        c.g.setColor(RULE);
        c.g.drawLine(77, y, 843, y);
        if (available) c.button(id, c.tr(title), 77, y + 20, 216, 48, active, true);
        else c.disabledButton(c.tr(title), 77, y + 20, 216, 48);
        c.lines(c.tr(detail), 315, y + 25, 528, 17, 3, INK);
    }
}
