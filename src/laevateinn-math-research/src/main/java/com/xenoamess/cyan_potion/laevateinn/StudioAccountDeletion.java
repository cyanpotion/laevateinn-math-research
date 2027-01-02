package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.accounts.ChatGptAccounts.Profile;

import java.awt.Color;

/** One desktop-only confirmation, bound to the registration and login the player actually saw. */
record StudioAccountDeletion(int index, Profile row) {
    private static final Color INK = new Color(0x143e37), GOLD = new Color(0x89531e),
            MUTED = new Color(0x51645b), RULE = new Color(0xcfb985), ALERT = new Color(0x963f2a);

    void paint(StudioCanvas c) {
        c.accountPanel();
        c.text(c.tr("ui.accountInput.chatgptAccountManagement"), 96, 233, 19, GOLD);
        c.boundedTitle(c.tr("ui.accountActions.deleteTitle"), 94, 302, 38, 730, ALERT);
        c.boundedText(StudioAccounts.accountLabel(c, index, row), 96, 357, 21, 730, INK);
        c.g.setColor(RULE);
        c.g.drawLine(96, 385, 826, 385);
        c.lines(c.tr("ui.accountActions.deleteEffect"), 96, 431, 730, 20, 2, INK);
        c.lines(c.tr("ui.accountActions.deleteRetained"), 96, 510, 730, 20, 2, MUTED);
        c.g.setColor(RULE);
        c.g.drawLine(96, 575, 826, 575);
        c.text(c.tr("ui.accountActions.cancelHint"), 96, 650, 18, GOLD);
        c.button("account_delete_cancel", c.tr("ui.accountInput.cancel"), 382, 616, 166, 54, false, true);
        // Below every row button so a double-click on Delete can never confirm.
        c.dangerButton("account_delete_confirm", c.tr("ui.accountActions.deleteConfirm"), 568, 616, 258, 54);
    }
}
