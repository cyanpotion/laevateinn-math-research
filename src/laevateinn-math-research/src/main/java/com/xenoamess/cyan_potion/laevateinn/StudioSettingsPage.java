package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.accounts.ChatGptAccounts.Profile;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexAppServer;

import java.awt.Color;
import java.awt.FontMetrics;
import java.time.Instant;

/** Four fixed columns keep unavailable settings in place while a task is running. */
final class StudioSettingsPage {
    private static final int LEFT = 78, WIDTH = 181, GAP = 14, HEIGHT = 42;
    private static final int HALF = WIDTH * 2 + GAP, FULL = HALF * 2 + GAP;
    private static final Color INK = new Color(0x143E37), GOLD = new Color(0x8A541B),
            MUTED = new Color(0x51645B), RULE = new Color(0xCCB487), FOIL = new Color(0xFFDD95);

    private StudioSettingsPage() { }

    static void draw(StudioCanvas c, ResearchSession s) {
        boolean ready = s.progress.isEmpty() && !s.accounts.saving();
        boolean idle = ready && !s.researchInProgress();
        boolean drawSettings = ready && !s.drawing();
        c.title(c.tr("caption.keymap.settings"), LEFT, 155, 36, INK);
        c.languageButton(LEFT + WIDTH + GAP, 120, WIDTH, HEIGHT);
        if (s.execution.debugEnabled()) navigation(c, 2, 120, "literature_watch", c.tr("ui.paperTools.literatureWatch"), false);
        action(c, 3, 120, "zenodo_settings", c.tr("ui.settingsPage.zenodoToken"), false, ready);

        section(c, "01", c.tr("ui.identityEditor.localProfile"), 195);
        wideAction(c, 209, "identity", c.tr("ui.identityEditor.myProfile"), true, ready);
        action(c, 2, 209, "collection", c.tr("ui.settingsPage.changeFolder"), false, drawSettings);
        action(c, 3, 209, "copy_collection", c.tr("ui.settingsPage.copyLibrary"), false, idle);
        c.text(fit(c.metrics(17), s.collection.toString(), FULL, true), LEFT, 278, 17, INK);

        section(c, "02", c.tr("ui.settingsPage.researchTools"), 319);
        wideAction(c, 333, "lean", c.tr("ui.settingsPage.chooseLeanVersion"), false, ready);
        action(c, 2, 333, "schedule", c.tr("ui.resources.scheduling"), false, drawSettings);
        action(c, 3, 333, "proof_settings", c.tr("ui.settingsPage.proofTools"), false, idle);
        String version = s.lean.version().equals("stable")
                ? s.leanRefresh.description(c, s.releases)
                : s.lean.version() + (s.lean.prerelease() ? c.tr("ui.settingsPage.preRelease") : "");
        c.lines(c.tr("ui.settingsPage.leanForNewPapers") + version, LEFT, 402, FULL, 18, 1, INK);

        section(c, "03", c.tr("ui.menu.chatgptPlan"), 443);
        var models = s.accounts.modelDisplay(s);
        account(c, s, models, drawSettings);
        c.lines(s.drawing() ? c.tr("ui.settingsPage.drawingCardsYouCanChange")
                        : c.tr("ui.settingsPage.testsSendOneSampleProblem"),
                LEFT, 639, FULL, 17, 1, MUTED);
        c.g.setColor(RULE);
        c.g.drawLine(LEFT, 654, LEFT + FULL, 654);
        int footer = 666;
        String codex = c.tr("ui.settingsPage.codex") + CodexAppServer.REQUIRED_VERSION;
        int size = c.width(codex, 18) <= WIDTH ? 18 : 16;
        c.text(codex, LEFT, footer + HEIGHT / 2 + size * 3 / 8, size, GOLD);
        if (s.execution.debugEnabled()) action(c, 1, footer, "execution_settings", c.tr("ui.executionPage.backend"), false, idle);
        action(c, 2, footer, "account_test", c.tr("ui.settingsPage.testConnection"), false, idle && models.canTest());
        action(c, 3, footer, "verify_codex", c.tr("ui.settingsPage.checkCodex"), false, ready);
    }

    private static void account(StudioCanvas c, ResearchSession s, StudioAccountActions.ModelDisplay models,
                                boolean ready) {
        var profiles = s.advisor.profiles();
        boolean enabled = s.advisor.planEnabled();
        // Disabling new tasks does not withdraw the selected account's ongoing delegation.
        boolean available = enabled && !s.advisor.usageLimited();
        boolean selectable = ready && available && models.selectable();
        navigation(c, 0, 457, "accounts", c.tr("ui.chatPage.accounts"), !available);
        navigation(c, 1, 457, "network", c.tr("ui.network.proxy"), false);
        action(c, 2, 457, "step_models", c.tr("ui.settingsPage.modelsByStep"), false, selectable);
        action(c, 3, 457, "usage", c.tr("ui.planCheck.usage"), false, true);
        String status = StudioAccounts.settingsStatus(c, profiles, c.metrics(19));
        c.lines(status, LEFT, enabled ? 526 : 538, FULL, 19, 1, INK);
        if (enabled) c.lines(c.caption(usageHint(s, Instant.now())), LEFT, 551, FULL, 17, 1, MUTED);
        var metrics = c.metrics(17);
        wideAction(c, 564, "model", preference(metrics, c.tr("ui.chatPage.model"), c.caption(models.model()), HALF), true, selectable);
        action(c, 2, 564, "effort", preference(metrics, c.tr("ui.chatPage.effort"), c.caption(models.effort()), WIDTH), false, selectable);
        action(c, 3, 564, "models", s.accounts.refreshingModels() ? c.tr("ui.settingsPage.refreshing") : c.tr("ui.queueView.refresh"), false, ready && available);
    }

    static String usageHint(ResearchSession s, Instant now) {
        var owner = s.advisor.profiles().stream().filter(Profile::selected).findFirst().orElse(null);
        if (owner == null || owner.usageLimited()) return s.advisor.usageHint();
        var reading = owner.windows().flatMap(w -> w.summary(now));
        if (reading.isPresent()) return reading.get();
        if (!owner.availableForNewTask()) return StudioAccounts.state(owner, now);
        String status = s.accounts.refreshingModels() ? "正在刷新模型…" : s.accounts.refresh.status(owner.id());
        if (status.isBlank()) return StudioAccounts.state(owner, now);
        return owner.windows().isEmpty() ? status : status + " · " + StudioAccounts.state(owner, now);
    }

    static String preference(FontMetrics metrics, String label, String value, int width) {
        String name = fit(metrics, value, width - 18 - metrics.stringWidth(label + "    ▾"), false);
        return label + "  " + name + "  ▾";
    }

    // Keep the directory name at the end of a long path and the leading part of a model choice.
    private static String fit(FontMetrics metrics, String value, int width, boolean tail) {
        if (metrics.stringWidth(value) <= width) return value;
        int index = tail ? value.length() : 0;
        String result = "…";
        while (tail ? index > 0 : index < value.length()) {
            index = value.offsetByCodePoints(index, tail ? -1 : 1);
            String next = tail ? "…" + value.substring(index) : value.substring(0, index) + "…";
            if (metrics.stringWidth(next) > width) break;
            result = next;
        }
        return result;
    }

    private static void navigation(StudioCanvas c, int column, int y, String id, String label, boolean gold) {
        c.button(id, label, LEFT + column * (WIDTH + GAP), y, WIDTH, HEIGHT, gold, false);
    }

    private static void action(StudioCanvas c, int column, int y, String id, String label, boolean gold, boolean ready) {
        int x = LEFT + column * (WIDTH + GAP);
        if (ready) c.button(id, label, x, y, WIDTH, HEIGHT, gold, true);
        else c.disabledButton(label, x, y, WIDTH, HEIGHT);
    }

    private static void wideAction(StudioCanvas c, int y, String id, String label, boolean gold, boolean ready) {
        if (ready) c.button(id, label, LEFT, y, HALF, HEIGHT, gold, true);
        else c.disabledButton(label, LEFT, y, HALF, HEIGHT);
    }

    private static void section(StudioCanvas c, String number, String title, int y) {
        c.g.setColor(INK);
        c.g.fillRoundRect(LEFT, y - 21, 42, 28, 9, 9);
        c.text(number, LEFT + 11, y - 1, 17, FOIL);
        c.title(title, LEFT + 55, y, 22, GOLD);
        int end = LEFT + FULL;
        c.g.setColor(RULE);
        c.g.drawLine(LEFT + 72 + c.g.getFontMetrics().stringWidth(title), y - 8, end - 5, y - 8);
        c.g.fillPolygon(new int[]{end - 10, end - 5, end, end - 5}, new int[]{y - 8, y - 13, y - 8, y - 3}, 4);
    }
}
