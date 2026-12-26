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
    private record Drag(UUID id, List<UUID> order, int page) { }

    private int page;
    private Drag drag;

    int page() { return page; }

    void cancelDrag() { drag = null; }

    void press(ResearchSession s, String id) throws IOException {
        cancelDrag();
        var profiles = s.advisor.profiles();
        switch (id) {
            case "account_usage" -> {
                Desktop.getDesktop().browse(URI.create("https://chatgpt.com/settings/usage"));
                return;
            }
            case "account_previous", "account_next" -> {
                int shift = id.equals("account_next") ? 1 : -1;
                page = Math.clamp(page + shift, 0, StudioAccounts.pageCount(profiles.size()) - 1);
                return;
            }
            default -> { }
        }
        if (busy(s)) return;
        if (id.equals("account_add")) {
            s.edit("添加本机账号别名  ·  请勿填写邮箱、密码或令牌", "", alias -> saveAlias(s, null, alias));
            return;
        }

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
                drag = new Drag(owner, order(profiles), page);
                s.message = "把手柄拖到目标位置，松开即可调整优先级。";
            }
            case "up", "down" -> {
                int target = index + (parts[1].equals("up") ? -1 : 1);
                if (target >= 0 && target < profiles.size()) move(s, owner, target);
            }
            case "rename" -> s.edit("修改本机账号别名  ·  请勿填写邮箱、密码或令牌", row.alias(),
                    alias -> saveAlias(s, owner, alias));
            case "login" -> s.async("请在系统浏览器登录并授权", () -> {
                s.advisor.login(owner);
                return () -> {
                    boolean enabled = s.advisor.profiles().stream().filter(p -> p.id().equals(owner))
                            .anyMatch(p -> p.identity().isPresent() && p.identity().get().planEnabled());
                    s.message = enabled ? "已登录并授权。点击「选用账号」启用本次登录。"
                            : "已登录，尚未授权使用 ChatGPT 方案。";
                };
            });
            case "select", "resume" -> {
                boolean resume = parts[1].equals("resume");
                if (row.identity().isEmpty() || !row.identity().get().planEnabled()
                        || resume && (!row.selected() || !row.usageLimited())) {
                    throw new IllegalStateException();
                }
                if (!row.selected()) clearReply(s);
                s.async("正在核对所选账号及模型目录", () -> {
                    if (resume) s.advisor.resumeAfterUsageCheck(owner);
                    else s.advisor.selectAccount(owner);
                    return () -> s.message = s.advisor.usageLimited() ? s.advisor.usageHint()
                            : "已选定账号。请在研究设置中确认模型与推理强度。";
                });
            }
            case "logout" -> {
                if (row.selected()) clearReply(s);
                s.async("正在退出此账号", () -> {
                    boolean revoked = s.advisor.logout(owner);
                    return () -> s.message = revoked ? "此账号已退出。" : "本机已退出，远程撤销尚未确认。";
                });
            }
            default -> throw new IllegalArgumentException();
        }
    }

    void saveAlias(ResearchSession s, UUID owner, String alias) throws IOException {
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
        int to = StudioAccounts.dropIndex(x, y, pending.order().size(), pending.page());
        if (to < 0 || page != pending.page() || pending.order().get(to).equals(pending.id())
                || !order(s.advisor.profiles()).equals(pending.order())) {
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

    private static List<UUID> order(List<Profile> profiles) {
        return profiles.stream().map(Profile::id).toList();
    }

    private void move(ResearchSession s, UUID owner, int target) throws IOException {
        s.advisor.moveAccount(owner, target);
        page = target / StudioAccounts.PAGE_SIZE;
        s.message = "优先级已保存。已选账号和进行中的任务保持不变。";
    }

    private static void clearReply(ResearchSession s) {
        s.reply = "";
        s.replyPage = 0;
        s.replyPages = 0;
    }
}
