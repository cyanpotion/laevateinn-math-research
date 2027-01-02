package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.StudioExtensions.Tab;

import java.awt.Color;
import java.awt.GradientPaint;

import static com.xenoamess.cyan_potion.laevateinn.StudioExtensions.name;

/** Paged lists and complete local previews. No account, source, thread or message in a control ID. */
final class StudioExtensionPage {
    private static final Color INK = new Color(0x143E37), GOLD = new Color(0x8A541B),
            MUTED = new Color(0x51645B), RULE = new Color(0xCCB487), PAPER = new Color(0xFFFCF2),
            ACTIVE = new Color(0xDAEBDD), ALERT = new Color(0x963F2A);
    private static final int LEFT = 114, DETAIL = 550, RIGHT = 1326, LINES = 11;
    static final int ROWS = 6;
    private final StudioPreviewLayout layout = new StudioPreviewLayout();
    private int page, pages;

    void reset() {
        layout.cancel();
        page = 0;
        pages = 1;
    }

    void turn(int delta) { page = Math.clamp(page + delta, 0, pages - 1); }
    boolean ready() { return layout.ready(); }

    void paint(StudioCanvas c, ResearchSession s, StudioExtensions panel) {
        var g = c.g;
        g.setColor(new Color(5, 23, 19, 95));
        g.fillRect(0, 0, 1440, 900);
        g.setPaint(new GradientPaint(75, 53, new Color(0xFFFBEC), 1270, 840, new Color(0xF4E5C8)));
        g.fillRoundRect(75, 53, 1290, 794, 26, 26);
        g.setColor(RULE);
        g.drawRoundRect(82, 60, 1276, 780, 21, 21);
        c.boundedTitle(c.tr("ui.ext.title"), LEFT, 113, 34, 345, INK);
        c.boundedText(account(c, s), 466, 110, 18, 448, INK);
        boolean edit = !panel.busy() && !panel.confirming();
        button(c, "reset", 924, 82, 192, false, edit && panel.hasSession());
        button(c, "back", 1130, 82, 196, false, !panel.confirming());
        for (Tab tab : Tab.values()) {
            int x = LEFT + tab.ordinal() * 306;
            String label = c.tr("ui.ext." + name(tab));
            if (edit) c.button("ext_tab_" + name(tab), label, x, 152, 294, 48, tab == panel.tab(), true);
            else c.disabledButton(label, x, 152, 294, 48);
        }
        g.setColor(RULE);
        g.drawLine(LEFT, 218, RIGHT, 218);
        g.drawLine(LEFT, 753, RIGHT, 753);
        list(c, panel, edit);
        details(c, s, panel);
        String message = panel.confirming() ? "review" : panel.waiting() ? "waiting" : panel.busy() ? "busy"
                : !panel.notice().isEmpty() ? panel.notice() : !s.advisor.planEnabled() ? "account"
                : panel.capabilities().multiAgent() ? "allowed" : "scope";
        c.lines(c.tr("ui.ext." + message), LEFT, 785, RIGHT - LEFT, 18, 2, GOLD);
    }

    private static String account(StudioCanvas c, ResearchSession s) {
        var profiles = s.advisor.profiles();
        for (int i = 0; i < profiles.size(); i++) {
            var profile = profiles.get(i);
            if (!profile.selected()) continue;
            String alias = StudioAccounts.accountAlias(profile, c.metrics(18));
            return "#" + (i + 1) + "  " + alias + "  ·  " + c.caption(s.advisor.model()) + "  ·  " + s.advisor.effort();
        }
        return c.tr("ui.ext.offline");
    }

    private static void list(StudioCanvas c, StudioExtensions panel, boolean edit) {
        int size = panel.size();
        int start = panel.index() / ROWS * ROWS;
        String list = panel.tab() == Tab.PLUGINS && panel.loaded() ? panel.online() ? "online" : "local" : name(panel.tab());
        c.boundedTitle(c.tr("ui.ext." + list) + "  ·  " + size, LEFT, 256, 23, 408, GOLD);
        if (size == 0) {
            String key = !panel.loaded() ? panel.tab() == Tab.PLUGINS ? "choose" : "load"
                    : panel.tab() == Tab.AGENTS ? "noAgents" : "empty";
            c.lines(c.tr("ui.ext." + key), LEFT, 309, 395, 19, 6, MUTED);
            return;
        }
        for (int i = start; i < Math.min(size, start + ROWS); i++) {
            int y = 275 + (i - start) * 67;
            String id = "ext_row_" + i;
            if (edit) c.area(id, LEFT, y, 408, 60, true);
            boolean selected = i == panel.index();
            c.g.setColor(selected ? ACTIVE : PAPER);
            c.g.fillRoundRect(LEFT, y, 408, 60, 14, 14);
            c.g.setColor(selected || edit && c.hovered(id) ? INK : RULE);
            c.g.drawRoundRect(LEFT, y, 408, 60, 14, 14);
            c.boundedText(panel.title(c, i), LEFT + 14, y + 24, 19, 380, INK);
            c.boundedText(panel.state(c, i), LEFT + 14, y + 47, 16, 380, selected ? GOLD : MUTED);
        }
        button(c, "before", LEFT, 692, 135, false, edit && start > 0);
        button(c, "after", 387, 692, 135, false, edit && start + ROWS < size);
        c.boundedText((start / ROWS + 1) + " / " + Math.ceilDiv(size, ROWS), 277, 721, 18, 105, MUTED);
    }

    private void details(StudioCanvas c, ResearchSession s, StudioExtensions panel) {
        c.boundedTitle(panel.heading(c), DETAIL, 256, 23, RIGHT - DETAIL, panel.confirming() ? ALERT : INK);
        c.g.setColor(PAPER);
        c.g.fillRoundRect(DETAIL, 275, RIGHT - DETAIL, 309, 14, 14);
        c.g.setColor(panel.confirming() ? ALERT : RULE);
        c.g.drawRoundRect(DETAIL, 275, RIGHT - DETAIL, 309, 14, 14);
        if (!layout.ready()) layout.prepare(c.metrics(18), "", panel.body(c, s), s::accountUpdate);
        if (!layout.ready()) {
            c.lines(c.tr(layout.failed() ? "ui.ext.error" : "ui.ext.busy"), DETAIL + 20, 306, 734, 18, 3, MUTED);
        }
        var rows = layout.rows();
        pages = Math.max(1, Math.ceilDiv(rows.size(), LINES));
        for (int i = 0; i < LINES && page * LINES + i < rows.size(); i++) {
            c.text(rows.get(page * LINES + i), DETAIL + 20, 306 + i * 25, 18, INK);
        }
        if (pages > 1) {
            button(c, "prev", DETAIL, 590, 155, false, page > 0);
            c.boundedText((page + 1) + " / " + pages, DETAIL + 350, 619, 18, 230, MUTED);
            button(c, "next", RIGHT - 155, 590, 155, false, page + 1 < pages);
        }
        if (panel.confirming()) {
            button(c, "cancel", DETAIL, 692, 250, false, true);
            button(c, "confirm", RIGHT - 250, 692, 250, true, layout.ready());
        } else if (panel.waiting()) {
            button(c, "stop_wait", DETAIL, 692, 250, false, true);
        } else {
            var actions = panel.actions();
            for (int i = 0; i < actions.size(); i++) {
                int y = actions.size() > 3 && i < 3 ? 641 : 692;
                button(c, name(actions.get(i)), DETAIL + (i % 3) * 263, y, 250, i == 0, !panel.busy());
            }
        }
    }

    private static void button(StudioCanvas c, String id, int x, int y, int w, boolean primary, boolean enabled) {
        String label = c.tr("ui.ext." + id);
        if (enabled) c.button("ext_" + id, label, x, y, w, 44, primary, true);
        else c.disabledButton(label, x, y, w, 44);
    }
}
