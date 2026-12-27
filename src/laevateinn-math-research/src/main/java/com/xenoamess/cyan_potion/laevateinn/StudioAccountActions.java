package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.accounts.ChatGptAccounts.Profile;
import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor;

import java.awt.Desktop;
import java.io.IOException;
import java.net.URI;
import java.util.List;
import java.util.UUID;

/** Native-only account controls. Never keep a row number as the identity of an asynchronous action. */
final class StudioAccountActions {
    private record Drag(UUID id, List<Profile> rows, int page) { }

    private int page;
    private Drag drag;

    int page() { return page; }

    void cancelDrag() { drag = null; }

    void press(ResearchSession s, String id) throws IOException {
        cancelDrag();
        switch (id) {
            case "account_usage" -> {
                Desktop.getDesktop().browse(URI.create("https://chatgpt.com/settings/usage"));
                return;
            }
            case "account_previous", "account_next" -> {
                int shift = id.equals("account_next") ? 1 : -1;
                page = Math.clamp(page + shift, 0, StudioAccounts.pageCount(s.advisor.profiles().size()) - 1);
                return;
            }
            default -> { }
        }
        if (busy(s)) return;
        if (id.equals("models")) {
            if (!s.models.allowRefresh(s)) return;
            s.async("正在获取模型", () -> {
                int size = s.advisor.refreshModels().size();
                return () -> s.message = "已取得 " + size + " 项模型信息。";
            });
            return;
        }
        // Settings shortcuts can replace the selected login or cancel outstanding requests.
        if (id.equals("login") || id.equals("logout")) {
            if (researchBusy(s)) return;
            if (id.equals("login")) {
                s.async("请在浏览器内完成登录和授权", () -> {
                    s.advisor.login();
                    return () -> {
                        boolean saved = s.advisor.selectedAccount().filter(s.advisor::remembered).isPresent();
                        s.message = s.advisor.planEnabled()
                                ? (saved ? "已授权并记住登录。" : "已授权，仅本次登录。") + "符合条件的请求会使用 ChatGPT 方案或额度。"
                                : "已登录，尚未启用 ChatGPT 方案。";
                    };
                });
            } else {
                s.async("正在断开连接", () -> {
                    if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                    boolean revoked = s.advisor.logout();
                    return () -> {
                        clearReply(s);
                        s.message = revoked ? "已退出。" : "本地已退出，远程撤销尚未确认。";
                    };
                });
            }
            return;
        }
        if (id.equals("account_add")) {
            s.edit("添加本机账号别名  ·  请勿填写邮箱、密码或令牌", "", alias -> saveAlias(s, null, alias));
            return;
        }

        // Do not even resolve the row of a second click while login or another request is in flight.
        var profiles = s.advisor.profiles();
        String[] parts = id.split("_", 3);
        if (parts.length != 3 || !parts[0].equals("account")) throw new IllegalArgumentException();
        int index = Integer.parseInt(parts[2]);
        if (index < 0 || index >= profiles.size() || index / StudioAccounts.PAGE_SIZE != page) {
            throw new IllegalArgumentException();
        }
        Profile row = profiles.get(index);
        UUID owner = row.id();
        switch (parts[1]) {
            case "drag" -> {
                drag = new Drag(owner, profiles, page);
                s.message = "把手柄拖到目标位置，松开即可调整优先级。";
            }
            case "up", "down" -> {
                int target = index + (parts[1].equals("up") ? -1 : 1);
                if (target >= 0 && target < profiles.size()) move(s, owner, target);
            }
            case "rename" -> s.edit("修改本机账号别名  ·  请勿填写邮箱、密码或令牌", row.alias(), alias -> {
                if (stillCurrent(s, index, row)) saveAlias(s, owner, alias);
            });
            case "login" -> {
                // Advisor blocks dispatch during a browser login, even for another registration.
                if (researchBusy(s)) return;
                s.async(profiles.size() > 1 ? StudioAccounts.LOGIN_REMINDER : "请在系统浏览器登录并授权", () -> {
                    s.advisor.login(owner);
                    return () -> {
                        boolean enabled = s.advisor.profiles().stream().filter(p -> p.id().equals(owner))
                                .anyMatch(p -> p.identity().isPresent() && p.identity().get().planEnabled());
                        String login = s.advisor.remembered(owner) ? "已记住登录。" : "仅本次登录有效，重开后需重新登录。";
                        s.message = login + (enabled ? "已授权，请点「选用账号」。" : "请授权使用 ChatGPT 方案。");
                    };
                });
            }
            case "select", "resume" -> {
                boolean resume = parts[1].equals("resume");
                if (row.identity().isEmpty() || !row.identity().get().planEnabled()
                        || resume && (!row.selected() || !row.usageLimited())) {
                    throw new IllegalStateException();
                }
                if (researchBusy(s)) return;
                if (!row.selected()) clearReply(s);
                s.async("正在核对所选账号及模型目录", () -> {
                    if (resume) s.advisor.resumeAfterUsageCheck(owner);
                    else s.advisor.selectAccount(owner);
                    return () -> s.message = s.advisor.usageLimited() ? s.advisor.usageHint()
                            : "已选定账号。请在研究设置中确认模型与推理强度。";
                });
            }
            case "logout" -> {
                if (row.identity().isEmpty()) throw new IllegalStateException();
                if (row.selected() && researchBusy(s)) return;
                String label = row.selected() ? "当前选中的" : "";
                s.edit("退出" + label + "第 " + (index + 1) + " 位账号  ·  输入「退出」清除登录，保留本机别名", "", value -> {
                    if (!stillCurrent(s, index, row)) return;
                    if (!"退出".equals(value.strip())) {
                        s.message = "未确认退出，登录状态不变。";
                        return;
                    }
                    if (row.selected()) {
                        if (researchBusy(s)) return;
                        clearReply(s);
                    }
                    s.async("正在退出此账号", () -> {
                        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                        boolean revoked = s.advisor.logout(owner);
                        return () -> s.message = revoked ? "此账号已退出。" : "本机已退出，远程撤销尚未确认。";
                    });
                });
            }
            default -> throw new IllegalArgumentException();
        }
    }

    void saveAlias(ResearchSession s, UUID owner, String alias) throws IOException {
        // An editor confirmation can arrive after another pointer-down without changing the UUID order.
        cancelDrag();
        if (busy(s)) return;
        try {
            if (owner == null) {
                s.advisor.addAccount(alias);
                page = StudioAccounts.pageCount(s.advisor.profiles().size()) - 1;
                s.message = "已添加本机别名。请登录对应账号，授权后再选择使用。";
            } else {
                s.advisor.renameAccount(owner, alias);
                s.message = "已更新本机别名。";
            }
        } catch (Advisor.Notice failure) {
            s.message = failure.getMessage();
        }
    }

    void release(ResearchSession s, int x, int y) throws IOException {
        Drag pending = drag;
        cancelDrag();
        if (pending == null || busy(s)) return;
        int to = StudioAccounts.dropIndex(x, y, pending.rows().size(), pending.page());
        if (to < 0 || page != pending.page() || pending.rows().get(to).id().equals(pending.id())
                || !sameRows(s.advisor.profiles(), pending.rows())) {
            s.message = "未更改账号优先级。";
            return;
        }
        move(s, pending.id(), to);
    }

    private static boolean busy(ResearchSession s) {
        if (s.progress.isEmpty()) return false;
        s.message = "请等待当前请求结束或先取消，再操作账号。";
        return true;
    }

    // Queued grants and background turns can outlive the foreground worker and its progress line.
    private static boolean researchBusy(ResearchSession s) {
        if (!s.researchInProgress()) return false;
        s.message = pauseHint(s.queue.active(), "操作当前账号");
        return true;
    }

    static String pauseHint(boolean queued, String action) {
        return (queued ? "请先在「研究队列」暂停递补，等已委托的研究结束或暂停后再"
                : "请先暂停自动研究，等本轮结束后再") + action + "。";
    }

    private boolean stillCurrent(ResearchSession s, int index, Profile shown) {
        cancelDrag();
        if (busy(s)) return false;
        if (matches(s.advisor.profiles(), index, page, shown)) return true;
        s.message = "账号或所在位置已变化，请重新核对。";
        return false;
    }

    // Recheck the UUID, alias, verification and current selection after the native editor closes.
    static boolean matches(List<Profile> current, int index, int page, Profile shown) {
        return index >= 0 && index < current.size() && index / StudioAccounts.PAGE_SIZE == page
                && sameProfile(current.get(index), shown);
    }

    static boolean sameRows(List<Profile> current, List<Profile> shown) {
        if (current.size() != shown.size()) return false;
        for (int i = 0; i < current.size(); i++) {
            if (!sameProfile(current.get(i), shown.get(i))) return false;
        }
        return true;
    }

    // Distinct browser grants can share a label and verification timestamp.
    private static boolean sameProfile(Profile current, Profile shown) {
        return current.equals(shown) && current.identity().orElse(null) == shown.identity().orElse(null);
    }

    private void move(ResearchSession s, UUID owner, int target) throws IOException {
        s.advisor.moveAccount(owner, target);
        page = target / StudioAccounts.PAGE_SIZE;
        int chat = StudioAccounts.chatPosition(s.advisor.profiles());
        s.message = chat == 0 ? "优先级已保存。已选账号和进行中的任务保持不变。"
                : "优先级已保存。新对话仍用第 " + chat + " 位，论文绑定和授权不变。";
    }

    private static void clearReply(ResearchSession s) {
        s.reply = "";
        s.replyPage = 0;
        s.replyPages = 0;
    }
}
