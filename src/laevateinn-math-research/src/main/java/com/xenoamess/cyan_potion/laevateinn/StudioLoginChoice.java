package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.accounts.ChatGptAccounts.Profile;
import com.xenoamess.cyan_potion.laevateinn.auth.ChatGptAuth;

import java.awt.Color;
import java.io.IOException;
import java.util.function.Supplier;

/** Desktop-only login. Merely displaying this form creates no OAuth request or clipboard entry. */
final class StudioLoginChoice {
    private static final Color INK = new Color(0x143e37), GOLD = new Color(0x89531e),
            MUTED = new Color(0x51645b), RULE = new Color(0xcfb985);
    private int index;
    private Profile row;
    Supplier<StudioLoginLink> newLink = StudioLoginLink::new;
    private StudioLoginLink link;
    private boolean waiting, copied;
    private String status = "";

    boolean active() { return row != null; }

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
        waiting = copied = false;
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
        if (!s.progress.isEmpty() || s.researchInProgress()
                || !StudioAccountActions.matches(s.advisor.profiles(), index, s.accounts.page(), row)) {
            close();
            s.message = "研究状态或账号已变化，请重新核对后登录。";
            return;
        }

        var owner = row.id();
        var attempt = copy ? newLink.get() : null;
        ChatGptAuth.Browser destination = copy ? attempt : ChatGptAuth.Browser.system();
        waiting = true;
        link = attempt;
        s.async(StudioAccounts.LOGIN_REMINDER, () -> {
            try (attempt) {
                s.advisor.login(owner, destination);
            }
            return () -> {
                s.message = s.advisor.profiles().stream().filter(p -> p.id().equals(owner))
                        .map(p -> loginStatus(p, s.advisor.remembered(owner))).findFirst()
                        .orElse("账号已变化，请重新核对。");
            };
        });
    }

    static String loginStatus(Profile profile, boolean remembered) {
        if (profile.identity().isEmpty()) return "登录状态已变化，请重新核对。";
        String login = remembered ? "已记住登录。" : "仅本次登录有效，重开后需重新登录。";
        if (!profile.identity().orElseThrow().planEnabled()) return login + "请授权使用 ChatGPT 方案。";
        if (profile.usageLimited()) return login + "此账号已暂停，请核对用量后恢复。";
        if (!profile.enabled()) return login + "此账号已禁用，需要时可点「启用」。";
        return login + "已授权。新任务按优先级自动使用已启用账号。";
    }

    void paint(StudioCanvas c, String progress) {
        c.accountPanel();
        c.text("ChatGPT  账号管理", 96, 233, 19, GOLD);
        c.g.setColor(RULE);
        c.g.drawLine(290, 226, 826, 226);
        c.title(waiting ? copied ? "登录链接已复制" : link == null ? "请在浏览器中授权" : "正在准备登录链接"
                : "选择登录方式", 94, 302, 38, INK);
        String label = StudioAccounts.accountAlias(row, c.metrics(21));
        c.lines("第 " + (index + 1) + " 位账号" + (label.isBlank() ? "" : "    /    " + label), 96, 347, 720, 21, 1, GOLD);
        c.text(StudioAccounts.LOGIN_REMINDER, 96, 390, 20, INK);
        if (!waiting) {
            c.button("account_login_copy", "复制登录链接", 96, 426, 352, 54, true, true);
            c.button("account_login_default", "用默认浏览器打开", 474, 426, 352, 54, false, true);
            c.text("可在本机任意浏览器或用户档案中粘贴。", 96, 517, 17, MUTED);
            c.text("直接在本机默认浏览器中完成授权。", 474, 517, 17, MUTED);
        } else {
            c.text(link == null ? "请在本机默认浏览器中完成登录，授权后回到游戏。"
                    : copied ? "请在已登录目标账号的本机浏览器中粘贴链接，授权后回到游戏。"
                    : "请稍候，生成后会自动复制到剪贴板。", 96, 459, 20, INK);
            c.text(progress.contains("取消") ? progress : status, 96, 517, 18, MUTED);
            if (copied && !progress.contains("取消")) {
                c.button("account_login_again", "重新复制", 474, 616, 166, 54, true, true);
            }
        }
        c.g.setColor(RULE);
        c.g.drawLine(96, 575, 826, 575);
        c.text("链接仅限本机本次登录，请勿转发。", 96, 649, 18, GOLD);
        c.button(waiting ? "cancel" : "account_login_cancel", "取消", 660, 616, 166, 54, false, true);
    }
}
