package com.xenoamess.cyan_potion.laevateinn;

import java.awt.Color;

/** The same canvas supplies all labels, hit targets and the local editor. */
final class StudioMcpPage {
    static final int SERVERS = 8, TOOLS = 6;
    private static final Color INK = new Color(0x143e37), GOLD = new Color(0x8a541b),
            MUTED = new Color(0x50655c), PAPER = new Color(0xfffaec), RULE = new Color(0xccb487),
            HIGHLIGHT = new Color(0xffe4a9), STRIPE = new Color(0xf3ead4), WARNING = new Color(0x963f2a);
    private final StudioCanvas c;
    private final StudioMcpSettings s;

    private StudioMcpPage(StudioCanvas canvas, StudioMcpSettings settings) {
        c = canvas;
        s = settings;
    }

    static void paint(StudioCanvas canvas, StudioMcpSettings settings) {
        new StudioMcpPage(canvas, settings).draw();
    }

    private String tr(String key) { return c.tr("ui.mcp." + key); }

    private void button(String id, String key, int x, int y, int width, boolean gold) {
        c.button("mcp_" + id, tr(key), x, y, width, 42, gold, true);
    }

    private void pager(String id, int page, int pages, int x, int y) {
        if (pages <= 1) return;
        if (page > 0) c.button("mcp_" + id + "_prev", "‹", x, y, 44, 36, false, true);
        c.boundedText((page + 1) + " / " + pages, x + 62, y + 25, 18, 78, INK);
        if (page + 1 < pages) c.button("mcp_" + id + "_next", "›", x + 150, y, 44, 36, false, true);
    }

    private void draw() {
        c.controls.clear();
        c.g.setColor(new Color(5, 23, 19, 69));
        c.g.fillRect(0, 0, 1440, 900);
        c.g.setColor(PAPER);
        c.g.fillRoundRect(85, 51, 1270, 798, 30, 30);
        c.g.setColor(RULE);
        c.g.drawRoundRect(93, 59, 1254, 782, 22, 22);
        c.title(tr("title"), 135, 116, 34, INK);
        c.boundedText(tr("scope"), 422, 113, 19, 684, GOLD);
        button("back", "back", 1140, 80, 158, false);
        c.g.setColor(RULE);
        c.g.drawLine(135, 140, 1298, 140);
        if (s.needsAccount) {
            c.lines(tr("account"), 170, 234, 1050, 24, 4, INK);
            return;
        }
        if (s.confirmation != null || s.busy()) {
            review();
            return;
        }
        c.g.drawLine(473, 168, 473, 749);
        servers();
        if (s.selected != null) details();
        else {
            c.title(tr("empty"), 541, 295, 27, INK);
            c.lines(tr("setup"), 541, 347, 672, 22, 6, MUTED);
        }
        c.g.setColor(RULE);
        c.g.drawLine(135, 762, 1298, 762);
        String notice = s.notice.isEmpty() ? "privacy" : s.notice;
        c.boundedText(tr(notice), 135, 804, 19, 1163, notice.endsWith("Failed") ? WARNING : GOLD);
    }

    private void servers() {
        c.boundedTitle(tr("servers") + "  ·  " + s.entries.size(), 135, 199, 23, 183, INK);
        button("reload", "reload", 327, 168, 118, false);
        for (int row = 0; row < SERVERS; row++) {
            int index = s.serverPage * SERVERS + row;
            if (index >= s.entries.size()) break;
            var entry = s.entries.get(index);
            int y = 226 + row * 49;
            String id = "mcp_select_" + index;
            c.g.setColor(entry == s.selected ? HIGHLIGHT : c.hovered(id) ? Color.WHITE : STRIPE);
            c.g.fillRoundRect(135, y, 310, 43, 10, 10);
            c.area(id, 135, y, 310, 43, true);
            c.boundedText(entry.name(), 148, y + 28, 19, 196, INK);
            c.boundedText(tr(entry.enabled() ? "on" : "off"), 358, y + 28, 16, 80, entry.enabled() ? GOLD : MUTED);
        }
        pager("server", s.serverPage, Math.ceilDiv(s.entries.size(), SERVERS), 187, 636);
        button("add_http", "addHttp", 135, 693, 149, true);
        button("add_stdio", "addStdio", 296, 693, 149, true);
    }

    private void details() {
        var entry = s.selected;
        boolean http = !entry.url().isEmpty();
        c.boundedTitle(entry.name(), 506, 194, 27, 324, INK);
        button("edit", "edit", 856, 163, 130, false);
        button("toggle", entry.enabled() ? "disable" : "enable", 999, 163, 146, true);
        button("remove", "remove", 1158, 163, 140, false);
        c.boundedText(http ? entry.url() : "stdio  ·  " + entry.command(), 506, 238, 19, 792, MUTED);
        String state = entry.enabled() ? "unverified" : "disabled";
        String auth = "unknown";
        if (s.status != null) {
            state = switch (s.status.runtimeStatus()) {
                case "notStarted", "starting", "connected", "authenticationRequired", "failed", "cancelled", "disabled"
                        -> s.status.runtimeStatus();
                default -> "unverified";
            };
            auth = switch (s.status.authStatus()) {
                case "unsupported", "notLoggedIn", "bearerToken", "oAuth" -> s.status.authStatus();
                default -> "unknown";
            };
        }
        c.boundedText(tr("state." + state) + (http ? "   ·   " + tr("auth." + auth) : ""),
                506, 278, 20, 792, GOLD);
        if (entry.enabled()) {
            button("refresh", "refresh", 506, 298, 268, true);
            if (http) button("login", "login", 791, 298, 213, false);
        } else c.boundedText(tr("enableFirst"), 506, 327, 18, 482, MUTED);
        if (http) button("logout", "logout", 1021, 298, 277, false);
        c.g.setColor(RULE);
        c.g.drawLine(506, 360, 1298, 360);
        c.boundedTitle(tr("tools") + "  ·  " + entry.tools().size(), 506, 401, 23, 554, INK);
        pager("tool", s.toolPage, Math.ceilDiv(s.tools.size(), TOOLS), 1104, 371);
        if (s.tools.isEmpty()) c.lines(tr(s.status == null ? "discover" : "noTools"), 506, 466, 755, 20, 5, MUTED);
        for (int row = 0; row < TOOLS; row++) {
            int index = s.toolPage * TOOLS + row;
            if (index >= s.tools.size()) break;
            String tool = s.tools.get(index);
            boolean allowed = entry.tools().contains(tool);
            boolean listed = s.status != null && s.status.tools().contains(tool);
            int y = 420 + row * 46;
            c.g.setColor(allowed ? HIGHLIGHT : STRIPE);
            c.g.fillRoundRect(506, y, 792, 41, 9, 9);
            c.boundedText(tool, 521, y + 28, 19, 374, INK);
            c.boundedText(tr(allowed ? "allowed" : "blocked"), 907, y + 27, 16, 97, GOLD);
            if (allowed || entry.enabled()) {
                c.button("mcp_allow_" + index, tr(allowed ? "revoke" : "allow"), 1008, y, 139, 40, false, true);
                if (entry.enabled() && allowed && listed)
                    c.button("mcp_trial_" + index, tr("trial"), 1159, y, 139, 40, false, true);
            }
        }
        c.boundedText(tr("toolHint"), 506, 731, 18, 792, MUTED);
    }

    private void review() {
        var request = s.confirmation;
        boolean login = !s.origin().isEmpty();
        String heading = request != null ? request.action() : login ? "login" : s.notice;
        c.boundedTitle(tr(heading), 171, 219, 30, 1050, INK);
        if (s.selected != null) c.boundedText(s.selected.name(), 171, 268, 23, 1050, GOLD);
        String body = request != null ? request.subject() : s.origin();
        if (!body.isEmpty()) {
            var rows = c.wrap(body, 1038, 21, Integer.MAX_VALUE);
            s.reviewPages = Math.ceilDiv(rows.size(), 7);
            int start = s.reviewPage * 7;
            c.g.setColor(STRIPE);
            c.g.fillRoundRect(171, 294, 1098, 243, 15, 15);
            for (int i = start; i < Math.min(rows.size(), start + 7); i++)
                c.text(rows.get(i), 195, 331 + (i - start) * 30, 21, INK);
            pager("review", s.reviewPage, s.reviewPages, 1075, 548);
        }
        if (login || request != null) c.lines(tr(login ? s.notice : request.caution()), 171, 620, 1080, 21, 4, WARNING);
        if (request != null) {
            button("cancel", "cancel", 795, 750, 181, false);
            button("confirm", request.action(), 997, 750, 272, true);
        } else {
            if (login && !s.browsing) button("open_browser", "openBrowser", 997, 750, 272, true);
            if (!s.cancelling && !"loading".equals(s.notice) && !"saving".equals(s.notice))
                button("stop", "stop", 795, 750, 181, false);
        }
    }
}
