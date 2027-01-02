package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.accounts.ChatGptAccounts.Profile;
import com.xenoamess.cyan_potion.laevateinn.auth.ChatGptAuth;

import java.awt.Color;
import java.io.IOException;
import java.util.UUID;
import java.util.function.Supplier;

/** Desktop-only login. Merely displaying this form creates no OAuth request or clipboard entry. */
final class StudioLoginChoice {
    private static final Color INK = new Color(0x143e37), GOLD = new Color(0x89531e),
            MUTED = new Color(0x51645b), RULE = new Color(0xcfb985);
    private int index;
    private Profile row;
    Supplier<StudioLoginLink> newLink = StudioLoginLink::new;
    private StudioLoginLink link;
    private boolean adding, waiting, copied;
    private String status = "";

    boolean active() { return adding || row != null; }

    void showNew() {
        if (active()) throw new IllegalStateException();
        adding = true;
    }

    void show(int index, Profile row) {
        if (active()) throw new IllegalStateException();
        this.index = index;
        this.row = row;
    }

    void retireLink() {
        if (link != null) link.close();
    }

    void close() {
        retireLink();
        link = null;
        row = null;
        adding = waiting = copied = false;
        status = "";
    }

    boolean update(ResearchSession s) {
        if (!waiting) return false;
        if (s.progress.isEmpty()) {
            close();
            return true;
        }
        if (!copied && link != null && link.available()) {
            copied = true;
            return true;
        }
        return false;
    }

    void press(ResearchSession s, String id) {
        if (!active()) throw new IllegalStateException();
        if (waiting) {
            if (!id.equals("account_login_again") || link == null || !copied) throw new IllegalStateException();
            try {
                link.copy();
                status = "已重新复制。如有多个链接，请使用最新的一条。";
            } catch (IOException unavailable) {
                status = "复制未完成，请检查剪贴板或重新登录。";
            }
            return;
        }
        if (id.equals("account_login_cancel")) {
            close();
            return;
        }
        boolean copy = id.equals("account_login_copy");
        if (!copy && !id.equals("account_login_default")) throw new IllegalArgumentException();
        if (!s.progress.isEmpty() || s.researchInProgress() || s.drawing()
                || !adding && !StudioAccountActions.matches(s.advisor.profiles(), index, s.accounts.page(), row)) {
            close();
            s.message = "研究状态或账号已变化，请重新核对后登录。";
            return;
        }

        var existing = row;
        var attempt = copy ? newLink.get() : null;
        ChatGptAuth.Browser destination = copy ? attempt : ChatGptAuth.Browser.system();
        waiting = true;
        link = attempt;
        s.async(s.language.texts().get("ui.accountActions.checkBrowser"), () -> {
            UUID owner;
            try (attempt) {
                if (existing == null) owner = s.advisor.loginNewAccount(destination);
                else {
                    owner = existing.id();
                    s.advisor.login(owner, destination);
                }
            }
            return () -> {
                var profiles = s.advisor.profiles();
                for (int i = 0; i < profiles.size(); i++) {
                    Profile profile = profiles.get(i);
                    if (!profile.id().equals(owner)) continue;
                    s.accounts.showAccount(i);
                    s.message = loginStatus(profile, s.advisor.remembered(owner), s.language);
                    return;
                }
                s.message = "账号已变化，请重新核对。";
            };
        });
    }

    static String loginStatus(Profile profile, boolean remembered) {
        return loginStatus(profile, remembered, new StudioLanguage());
    }

    private static String loginStatus(Profile profile, boolean remembered, StudioLanguage language) {
        if (profile.identity().isEmpty()) return language.caption("登录状态已变化，请重新核对。");
        String login = language.caption(remembered ? "已记住登录。" : "仅本次登录有效，重开后需重新登录。");
        String status = !profile.identity().orElseThrow().planEnabled() ? "请授权使用 ChatGPT 方案。"
                : profile.usageLimited() ? "此账号已暂停，请核对用量后恢复。"
                : !profile.enabled() ? "此账号已禁用，需要时可点「启用」。"
                : "已授权。新任务按优先级自动使用已启用账号。";
        return login + (language.english() ? " " : "") + language.caption(status);
    }

    void paint(StudioCanvas c, String progress) {
        c.accountPanel();
        c.text(c.tr("ui.accountInput.chatgptAccountManagement"), 96, 233, 19, GOLD);
        c.g.setColor(RULE);
        c.g.drawLine(114 + c.width(c.tr("ui.accountInput.chatgptAccountManagement"), 19), 226, 826, 226);
        c.boundedTitle(waiting ? copied ? c.tr("ui.loginChoice.theSignInLinkHas")
                        : link == null ? c.tr("ui.accountActions.authorize") : c.tr("ui.loginChoice.preparingTheLoginLink")
                : c.tr("ui.loginChoice.chooseTheLoginMethod"), 94, 302, 38, 730, INK);
        String label = adding ? c.tr("ui.accountActions.automatic") : StudioAccounts.accountLabel(c, index, row);
        c.boundedText(label, 96, 347, 21, 730, GOLD);
        c.boundedText(c.tr("ui.accountActions.checkBrowser"), 96, 390, 20, 730, INK);
        if (!waiting) {
            c.button("account_login_copy", c.tr("ui.loginChoice.copyTheSignInLink"), 96, 426, 352, 54, true, true);
            c.button("account_login_default", c.tr("ui.loginChoice.openItUsingTheDefault"), 474, 426, 352, 54, false, true);
            c.lines(c.tr("ui.accountActions.copyHelp"), 96, 517, 352, 17, 2, MUTED);
            c.lines(c.tr("ui.accountActions.browserHelp"), 474, 517, 352, 17, 2, MUTED);
        } else {
            c.lines(link == null ? c.tr("ui.accountActions.finishBrowser")
                    : copied ? c.tr("ui.accountActions.finishCopy")
                    : c.tr("ui.loginChoice.pleaseWaitItWillBe"), 96, 443, 730, 20, 2, INK);
            c.lines(c.caption(progress.contains("取消") ? progress : status), 96, 517, 730, 18, 2, MUTED);
            if (copied && !progress.contains("取消")) {
                c.button("account_login_again", c.tr("ui.loginChoice.replicateAgain"), 474, 616, 166, 54, true, true);
            }
        }
        c.g.setColor(RULE);
        c.g.drawLine(96, 575, 826, 575);
        c.lines(c.tr("ui.accountActions.linkHelp"), 96, 629, 365, 17, 2, GOLD);
        c.button(waiting ? "cancel" : "account_login_cancel", c.tr("ui.accountInput.cancel"), 660, 616, 166, 54, false, true);
    }
}
