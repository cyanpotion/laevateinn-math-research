package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.accounts.ChatGptAccounts.Profile;
import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;

import java.awt.Desktop;
import java.io.IOException;
import java.net.URI;
import java.util.List;
import java.util.UUID;

/** Native-only account controls. Never keep a row number as the identity of an asynchronous action. */
final class StudioAccountActions {
    final StudioAccountRefresh refresh = new StudioAccountRefresh();
    final StudioChatUsage chatUsage = new StudioChatUsage();
    final StudioAccountInput alias = new StudioAccountInput();
    final StudioLoginChoice login = new StudioLoginChoice();
    StudioAccountDeletion deletion;
    StudioPlanCheck test;
    private int page;
    private StudioAccountDrag drag;
    private Thread writer;
    private ModelDisplay refreshing;

    boolean saving() { return writer != null; }

    // Advisor invalidates the catalog as soon as refresh starts. Retain only the labels and layout.
    record ModelDisplay(String model, String effort, boolean selectable, boolean canTest) {}

    boolean refreshingModels() { return refreshing != null; }

    ModelDisplay modelDisplay(ResearchSession s) {
        if (refreshing != null) return refreshing;
        return new ModelDisplay(s.advisor.model(), s.advisor.effort(), !s.advisor.listModels().isEmpty(),
                StudioPlanCheck.available(s));
    }

    void close() {
        if (writer != null) writer.interrupt();
        refresh.close();
    }

    int page() { return page; }

    void showAccount(int index) { page = index / StudioAccounts.PAGE_SIZE; }

    boolean cancelDrag() {
        if (drag == null) return false;
        drag = null;
        return true;
    }

    boolean pointerMove(int x, int y) { return drag != null && drag.pointerMove(x, y); }

    void anchor(int x, int y) {
        if (drag != null) drag.anchor(x, y);
    }

    void paintDrag(StudioCanvas canvas) {
        if (drag != null) drag.paint(canvas);
    }

    private void runTest(ResearchSession s, StudioPlanCheck selected) {
        s.approval.usage(() -> {
            test = selected;
            selected.confirm(s);
        });
    }

    void press(ResearchSession s, String id) throws IOException {
        cancelDrag();
        if (deletion != null) {
            if (id.equals("account_delete_cancel")) deletion = null;
            else if (id.equals("account_delete_confirm")) confirmDeletion(s);
            else throw new IllegalArgumentException();
            return;
        }
        if (login.active()) {
            login.press(s, id);
            return;
        }
        if (saving()) {
            s.message = "正在保存账号设置，请稍候。";
            return;
        }
        switch (id) {
            case "account_test" -> {
                var selected = StudioPlanCheck.preview(s);
                if (selected == null) return;
                if (selected.needsPanel()) test = selected;
                else runTest(s, selected);
                return;
            }
            case "account_test_codex", "account_test_responses" -> {
                if (test == null) throw new IllegalArgumentException();
                test.chooseCodex(id.equals("account_test_codex"));
                return;
            }
            case "account_test_send" -> {
                runTest(s, test);
                return;
            }
            case "account_test_back" -> {
                test = null;
                return;
            }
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
        if (!id.startsWith("account_toggle_") && busy(s)) return;
        if (id.equals("models")) {
            if (drawBlocked(s)) return;
            if (!s.models.allowRefresh(s)) return;
            refreshModels(s);
            return;
        }
        if (id.equals("account_add")) {
            if (!researchBusy(s)) login.showNew();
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
                if (drawBlocked(s)) return;
                drag = new StudioAccountDrag(owner, profiles, page, index);
                s.message = "把手柄拖到目标位置，松开即可调整优先级。";
            }
            case "up", "down" -> {
                if (drawBlocked(s)) return;
                int target = index + (parts[1].equals("up") ? -1 : 1);
                if (target >= 0 && target < profiles.size()) move(s, owner, target);
            }
            case "rename" -> alias.open(row.hasPrivateAlias() || row.automaticName() ? "" : row.alias(), value -> {
                if (!stillCurrent(s, index, row)) return s.message;
                return saveAlias(s, owner, value) ? "" : s.message;
            });
            case "delete" -> {
                if (row.restoreBusy()) {
                    s.message = "另一个游戏窗口正在使用此登录。请从菜单退出该窗口，再重开游戏。";
                    return;
                }
                if (!row.selected() || !researchBusy(s)) deletion = new StudioAccountDeletion(index, row);
            }
            case "login" -> {
                if (row.restoreBusy()) {
                    s.message = "另一个游戏窗口正在使用此登录。请从菜单退出该窗口，再重开游戏。";
                    return;
                }
                if (!researchBusy(s)) login.show(index, row);
            }
            case "toggle" -> {
                if (row.identity().isEmpty()) throw new IllegalStateException();
                save(s, () -> s.advisor.enableAccount(owner, !row.enabled()), page,
                        row.enabled() ? "已禁用，登录已保留。" : "已启用。");
            }
            case "resume" -> {
                if (row.identity().isEmpty() || !row.identity().get().planEnabled() || !row.usageLimited())
                    throw new IllegalStateException();
                save(s, () -> s.advisor.resumeRegistration(owner), page, "已解除该账号的用量暂停。不会重发请求。");
            }
            case "logout" -> {
                if (row.identity().isEmpty()) throw new IllegalStateException();
                if (row.selected() && researchBusy(s)) return;
                String title = s.language.texts().format(row.selected()
                        ? "ui.accountActions.signOutSelected" : "ui.accountActions.signOut", "number", index + 1);
                alias.openLogout(title, value -> {
                    if (!stillCurrent(s, index, row)) return s.message;
                    if (!"退出".equals(value) && !"exit".equalsIgnoreCase(value))
                        return s.language.texts().get("ui.accountActions.signOutConfirm");
                    if (row.selected()) {
                        if (researchBusy(s)) return s.message;
                        clearReply(s);
                    }
                    s.async("正在退出此账号", () -> {
                        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                        boolean confirmed = s.advisor.logout(owner);
                        return () -> s.message = logoutNotice(confirmed);
                    });
                    return "";
                });
            }
            default -> throw new IllegalArgumentException();
        }
    }

    private void confirmDeletion(ResearchSession s) {
        var shown = deletion;
        deletion = null;
        Profile row = shown.row();
        if (!stillCurrent(s, shown.index(), row) || row.selected() && researchBusy(s)) return;
        int destination = Math.min(page, StudioAccounts.pageCount(s.advisor.profiles().size() - 1) - 1);
        save(s, () -> s.advisor.deleteAccount(row.id()), destination, () -> {
            if (row.selected()) clearReply(s);
            refresh.tick(s, System.nanoTime());
            s.message = s.language.texts().get("ui.accountActions.deleted");
        }, s.language.texts().get("ui.accountActions.deleteFailed"));
    }

    // A negative result cannot distinguish failed local cleanup from unconfirmed remote revocation.
    static String logoutNotice(boolean confirmed) {
        return confirmed ? "此账号已退出。" : "退出结果未确认，请核对本机登录记录和远程授权状态。";
    }

    private void refreshModels(ResearchSession s) {
        var owner = s.advisor.profiles().stream().filter(Profile::selected).findFirst().orElse(null);
        var before = modelDisplay(s);
        s.async("正在获取模型", () -> {
            List<Model> models = null;
            try {
                models = s.advisor.refreshModels();
                int size = models.size();
                return () -> s.message = "已取得 " + size + " 项模型信息。";
            } finally {
                var result = models;
                s.accountUpdate(() -> {
                    refreshing = null;
                    refresh.manualFinished(owner, result);
                });
            }
        });
        refreshing = before;
    }

    boolean saveAlias(ResearchSession s, UUID owner, String alias) throws IOException {
        // An editor confirmation can arrive after another pointer-down without changing the UUID order.
        cancelDrag();
        if (busy(s)) return false;
        try {
            s.advisor.renameAccount(owner, alias);
            s.message = "已更新本机别名。";
            return true;
        } catch (Advisor.Notice failure) {
            s.message = failure.getMessage();
            return false;
        }
    }

    void release(ResearchSession s, int x, int y) throws IOException {
        StudioAccountDrag pending = drag;
        cancelDrag();
        if (pending == null || busy(s) || drawBlocked(s)) return;
        pending.pointerMove(x, y);
        int to = pending.target();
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

    // A hidden draw keeps the same account and model through all retries and cancellation.
    private static boolean drawBlocked(ResearchSession s) {
        if (!s.drawing()) return false;
        s.message = "正在后台抽卡。抽卡结束后可调整顺序、登录、退出本轮账号或刷新模型。";
        return true;
    }

    // Queued grants and background turns can outlive the foreground worker and its progress line.
    private static boolean researchBusy(ResearchSession s) {
        if (drawBlocked(s)) return true;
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
    static boolean sameProfile(Profile current, Profile shown) {
        // A new usage sample is informational. Changing a grant or its dispatch permissions is not.
        return current.id().equals(shown.id()) && current.alias().equals(shown.alias())
                && current.automaticName() == shown.automaticName() && current.displayName().equals(shown.displayName())
                && current.identity().orElse(null) == shown.identity().orElse(null)
                && current.lastVerifiedAt().equals(shown.lastVerifiedAt())
                && current.selected() == shown.selected() && current.enabled() == shown.enabled()
                && current.restoreBusy() == shown.restoreBusy()
                && current.usageLimited() == shown.usageLimited()
                && current.usageStoppedAt().equals(shown.usageStoppedAt());
    }

    private void move(ResearchSession s, UUID owner, int target) {
        save(s, () -> s.advisor.moveAccount(owner, target), target / StudioAccounts.PAGE_SIZE, "优先级已保存。");
    }

    @FunctionalInterface private interface Edit { void apply() throws IOException; }

    // The profile lock can be held by another process. Do not wait on it in the frame loop,
    // and do not use the foreground research slot for an unrelated account edit.
    private void save(ResearchSession s, Edit edit, int destination, String confirmation) {
        save(s, edit, destination, () -> updated(s, confirmation), "未保存账号设置，请核对账号状态和档案写入权限。");
    }

    private void save(ResearchSession s, Edit edit, int destination, Runnable success, String failure) {
        if (saving()) return;
        s.message = "正在保存账号设置…";
        writer = Thread.ofVirtual().name("Save account preferences").start(() -> {
            try {
                edit.apply();
                s.accountUpdate(() -> {
                    writer = null;
                    page = destination;
                    success.run();
                });
            } catch (IOException | RuntimeException failed) {
                s.accountUpdate(() -> {
                    writer = null;
                    s.message = failure;
                });
            }
        });
    }

    private void updated(ResearchSession s, String confirmation) {
        refresh.tick(s, System.nanoTime());
        int chat = StudioAccounts.chatPosition(s.advisor.profiles());
        s.message = confirmation + (s.researchInProgress() ? "进行中的任务保持原账号。"
                : chat == 0 ? "当前没有可用账号。" : "新任务优先使用第 " + chat + " 位。");
    }

    private static void clearReply(ResearchSession s) {
        s.reply = "";
        s.replyPage = 0;
        s.replyPages = 0;
    }
}
