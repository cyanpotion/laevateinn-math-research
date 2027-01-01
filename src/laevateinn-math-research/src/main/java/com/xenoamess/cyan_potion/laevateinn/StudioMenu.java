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
        c.title(c.tr("caption.keymap.more"), 78, 159, 36, INK);
        c.text(c.tr("ui.menu.escStudy"), 706, 155, 18, GOLD);
        StudioClockwork.paint(c, s);

        StudioClockwork.panel(c, 81, 545, c.tr("ui.menu.activity"),
                s.progress.isEmpty() ? c.tr("ui.menu.progressAndSystemResources") : c.tr("ui.menu.requestsAndSystemResources"));
        activity(c);
        c.button("resources", c.tr("caption.keymap.researchStatus"), 102, 637, 320, 50, false, false);

        StudioClockwork.panel(c, 478, 545, c.tr("ui.menu.help"), c.tr("ui.menu.gettingStartedAndShortcuts"));
        handbook(c);
        c.button("guide", c.tr("caption.keymap.guide"), 499, 637, 320, 50, false, false);
    }

    static void guide(StudioCanvas c) {
        c.title(c.tr("caption.keymap.guide"), 78, 159, 36, INK);
        c.button("keymap", c.tr("ui.menu.shortcuts"), 516, 122, 151, 45, true, true);
        c.text(c.tr("ui.room.escMore"), 706, 155, 18, GOLD);

        section(c, "01", c.tr("ui.menu.workflow"), 196);
        row(c, c.tr("ui.menu.chooseATopic"), c.tr("ui.menu.pickACardThenSelect"), 224);
        row(c, c.tr("ui.menu.startAPaper"), c.tr("ui.menu.signInForSearchDrafting"), 247);
        row(c, c.tr("ui.menu.sendANote"), c.tr("ui.menu.enterSendsShiftEnterStarts"), 270);
        row(c, c.tr("ui.menu.revisitPapers"), c.tr("ui.menu.openABookToSwitch"), 293);

        section(c, "02", c.tr("ui.menu.shortcuts2"), 324);
        row(c, c.tr("ui.menu.f1F4Alt14"), c.tr("ui.menu.studyIdeaPoolBookshelfSettings"), 352);
        row(c, "Tab", c.tr("ui.menu.openTheIdeaPoolThen"), 375);
        row(c, "Ctrl + V", c.tr("ui.menu.addATopicInThe"), 398);
        row(c, c.tr("ui.menu.enterOrSpace"), c.tr("ui.menu.startATopicSpaceOr"), 421);
        row(c, c.tr("ui.menu.arrowsAndWheel"), c.tr("ui.menu.leftRightTurnPagesUp"), 444);
        row(c, c.tr("ui.menu.escOrRightClick"), c.tr("ui.menu.goBackFromTheDesk"), 467);
        row(c, c.tr("caption.keymap.more"), c.tr("ui.menu.escReturnsToMoreThen"), 490);

        section(c, "03", c.tr("ui.menu.localSaves"), 522);
        c.text(c.tr("ui.menu.defaultsLaevateinnForProfilesResearches"), 83, 550, 18, INK);
        c.text(c.tr("ui.menu.addTopicsAndReadOffline"), 83, 573, 18, INK);
        c.text(c.tr("ui.menu.hidesOrMinimizesTheWindow"), 83, 596, 18, INK);

        section(c, "04", c.tr("ui.menu.chatgptPlan"), 628);
        c.text(c.tr("ui.menu.signInUnderSettingsAccounts"), 83, 656, 18, INK);
        c.text(c.tr("ui.menu.newTasksUseTheFirst"), 83, 679, 18, INK);
        c.text(c.tr("ui.menu.whenIdleUseSettingsTest"), 83, 702, 18, INK);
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

    private static void activity(StudioCanvas c) {
        c.g.setColor(INK);
        c.g.fillRoundRect(107, 565, 64, 50, 9, 9);
        c.g.setColor(FOIL);
        c.g.fillRoundRect(117, 589, 9, 16, 3, 3);
        c.g.fillRoundRect(134, 582, 9, 23, 3, 3);
        c.g.fillRoundRect(151, 574, 9, 31, 3, 3);
        c.g.setColor(GOLD);
        c.g.fillRoundRect(121, 619, 36, 4, 4, 4);
    }

    private static void handbook(StudioCanvas c) {
        c.g.setColor(INK);
        c.g.fillRoundRect(501, 570, 70, 49, 7, 7);
        c.g.setColor(FOIL);
        for (int x : new int[]{505, 538}) {
            c.g.fillRoundRect(x, 565, 29, 49, 5, 5);
        }
        c.g.setColor(GOLD);
        for (int y = 578; y <= 598; y += 10) {
            c.g.drawLine(511, y, 527, y);
            c.g.drawLine(544, y, 560, y);
        }
    }

    private static void row(StudioCanvas c, String label, String action, int y) {
        c.text(label, 83, y, 18, GOLD);
        c.text(action, 295, y, 18, INK);
    }
}
