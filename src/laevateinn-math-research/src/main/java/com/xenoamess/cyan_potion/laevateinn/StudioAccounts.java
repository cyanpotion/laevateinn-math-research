package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.accounts.ChatGptAccounts.Profile;
import com.xenoamess.cyan_potion.laevateinn.accounts.UsageWindows;
import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor;
import com.xenoamess.cyan_potion.laevateinn.auth.ChatGptAuth.Account;

import java.awt.Color;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.text.Normalizer;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;

/** Native account picker. Control suffixes are absolute zero-based indices in the displayed snapshot. */
final class StudioAccounts {
    static final int PAGE_SIZE = 4;
    static final String LOGIN_REMINDER = "别名仅作标记。请核对本机浏览器里的账号和工作区。";
    static final String LOGIN_POLICY = "「退出登录」清除已记住的登录。重开游戏需重新选用。";
    private static final int LEFT = 78, RIGHT = 844, TOP = 218, STEP = 97, HEIGHT = 89;
    private static final int BUTTON_HEIGHT = 40, GAP = 8, BUTTON_WIDTH = 102, ACTION_WIDTH = 84;
    private static final int ACTION_LEFT = RIGHT - 5 * (ACTION_WIDTH + GAP);
    private static final Color INK = new Color(0x143E37), GOLD = new Color(0x97601E),
            MUTED = new Color(0x51645B), RULE = new Color(0xCFB985), ALERT = new Color(0x963F2A);
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm")
            .withZone(ZoneId.systemDefault());
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm")
            .withZone(ZoneId.systemDefault());

    private StudioAccounts() { }

    static int pageCount(int count) {
        return count == 0 ? 1 : 1 + (count - 1) / PAGE_SIZE;
    }

    /**
     * On native press of account_drag_i retain that profile's UUID. On release, use the original
     * page and count for this hit test and move the UUID to the returned position only if the order is unchanged.
     * A release off a visible row cancels the drag. Up/down also work across page boundaries.
     */
    static int dropIndex(int x, int y, int count, int page) {
        if (x < LEFT || x >= RIGHT || y < TOP || y >= TOP + PAGE_SIZE * STEP || (y - TOP) % STEP >= HEIGHT) {
            return -1;
        }
        int index = Math.clamp(page, 0, pageCount(count) - 1) * PAGE_SIZE + (y - TOP) / STEP;
        return index < count ? index : -1;
    }

    static void paint(StudioCanvas c, List<Profile> accounts, int page) {
        paint(c, accounts, page, ignored -> false);
    }

    static void paint(StudioCanvas c, List<Profile> accounts, int page, Predicate<UUID> remembered) {
        int count = accounts.size();
        int pages = pageCount(count);
        page = Math.clamp(page, 0, pages - 1);
        int start = page * PAGE_SIZE;
        Instant now = Instant.now();
        c.title("ChatGPT 账号", 79, 159, 34, INK);
        if (accounts.stream().anyMatch(Profile::selected)) {
            panelButton(c, "account_limits", "用量详情", 0, 125, false);
        }
        panelButton(c, "account_usage", "管理用量", 1, 125, false);
        panelButton(c, "account_add", "添加账号", 2, 125, true);
        c.text(priorityHint(accounts), 81, 195, 17, MUTED);
        c.g.setColor(RULE);
        c.g.drawLine(LEFT, 207, RIGHT, 207);
        c.g.drawLine(LEFT, 612, RIGHT, 612);
        if (count == 0) {
            invitation(c);
        }
        var metrics = c.g.getFontMetrics(c.g.getFont().deriveFont(20f));
        var names = accounts.stream().map(p -> alias(p.alias(), metrics)).toList();
        var occurrences = new HashMap<String, Integer>();
        for (String name : names) occurrences.merge(display(name).toLowerCase(Locale.ROOT), 1, Integer::sum);
        if (count > 0) selection(c, accounts, names, occurrences);
        boolean ambiguous = false;
        for (int row = 0; row < PAGE_SIZE && start + row < count; row++) {
            int index = start + row;
            String name = names.get(index);
            boolean duplicate = occurrences.get(display(name).toLowerCase(Locale.ROOT)) > 1;
            ambiguous |= duplicate || name.isEmpty();
            Profile profile = accounts.get(index);
            entry(c, profile, index, TOP + row * STEP, count, name, duplicate, now,
                    profile.identity().isPresent() && remembered.test(profile.id()));
        }

        boolean paused = accounts.stream().anyMatch(Profile::usageLimited);
        boolean verifyLogin = count > 1 && accounts.stream().anyMatch(p -> p.identity().filter(Account::planEnabled).isEmpty());
        c.text(paused ? "有账号已暂停。请在「管理用量」核对原账号，再点「核对后恢复」。恢复不会重发请求。"
                : "刷新模型、聊天或研究时，服务可能附上 Codex 窗口读数。重置时间按本机时区显示。",
                81, 634, 17, INK);
        c.text(verifyLogin ? LOGIN_REMINDER : "到限后账号会暂停，手动恢复不会重发请求。",
                81, 658, 16, verifyLogin ? ALERT : MUTED);
        c.text(LOGIN_POLICY, 81, 681, pages > 1 ? 15 : 16, MUTED);
        if (count > 0) {
            c.text((ambiguous ? "别名相同或隐藏，请先改名。" : "") +
                            "换号需在「自动研究」逐篇重新授权。已绑定题卡仅限原账号「批量授权」。",
                    81, 705, 16, ambiguous ? ALERT : INK);
        }
        if (pages > 1) {
            if (page > 0) panelButton(c, "account_previous", "上一页", 0, 638, false);
            String pageLabel = (page + 1) + " / " + pages;
            int size = pages > 99 ? 15 : 17;
            c.text(pageLabel, RIGHT - BUTTON_WIDTH - GAP - (BUTTON_WIDTH + c.width(pageLabel, size)) / 2,
                    664, size, INK);
            if (page + 1 < pages) panelButton(c, "account_next", "下一页", 2, 638, false);
        }
    }

    private static void panelButton(StudioCanvas c, String id, String label, int column, int y, boolean gold) {
        c.button(id, label, RIGHT - BUTTON_WIDTH - (2 - column) * (BUTTON_WIDTH + GAP), y,
                BUTTON_WIDTH, BUTTON_HEIGHT, gold, true);
    }

    static String approvalBlock(Advisor advisor, boolean batch) {
        try {
            return advisor.refreshUsagePause() ? usagePauseHint(batch) : "";
        } catch (Advisor.Notice unavailable) {
            return unavailable.getMessage();
        }
    }

    // The dialogue bar has room for one line, including while another paper can be steered.
    static String usagePauseHint(boolean batch) {
        return "用量暂停。到「研究设置 → 账号管理」核对后恢复，"
                + (batch ? "原批次点「批量授权」。" : "点「自动研究」授权本篇。");
    }

    /** A higher rank alone never changes the identity used for a new conversation. */
    static int chatPosition(List<Profile> accounts) {
        for (int i = 0; i < accounts.size(); i++) {
            Profile profile = accounts.get(i);
            if (profile.selected() && profile.availableForNewTask()) return i + 1;
        }
        return 0;
    }

    static String priorityHint(List<Profile> accounts) {
        boolean stopped = accounts.stream().anyMatch(p -> p.selected() && p.usageLimited());
        for (int i = 0; i < accounts.size(); i++) {
            if (!accounts.get(i).availableForNewTask()) continue;
            if (stopped) return "当前账号已暂停。新任务可手动选用第 " + (i + 1) + " 位，须另行确认。原任务不会转发。";
            if (accounts.get(i).selected()) {
                return accounts.size() == 1 ? "当前账号已选用。发送论文资料前仍需逐次核对授权。"
                        : "第 " + (i + 1) + " 位已选中，新对话使用此账号。拖动序号调序，跨页点「上移」「下移」。";
            }
            if (accounts.size() == 1) return "已登录并授权，请点「选用账号」。已绑定的论文仍使用原账号。";
            int chat = chatPosition(accounts);
            if (chat != 0) return "第 " + chat + " 位已选中，新对话仍用此账号。新任务首选第 "
                    + (i + 1) + " 位，改用请点该行「选用账号」。";
            return "新任务首选第 " + (i + 1) + " 位，请点该行「选用账号」。拖动序号调序，跨页点「上移」「下移」。";
        }
        if (stopped) return "当前账号已暂停。请先在「管理用量」核对。恢复后不会自动重发原请求。";
        return accounts.size() < 2 ? "登录并授权方案后，请点「选用账号」。已绑定的论文仍使用原账号。"
                : "从上到下优先级递减。拖动左侧序号调整顺序，跨页可用「上移」「下移」。调序不切换账号。";
    }

    /** A saved login does not automatically select a sender. Only the local alias is displayed here. */
    static String settingsStatus(List<Profile> accounts, FontMetrics metrics) {
        int signedIn = 0;
        for (int i = 0; i < accounts.size(); i++) {
            Profile profile = accounts.get(i);
            if (profile.identity().isEmpty()) continue;
            signedIn++;
            if (profile.selected()) {
                String name = display(alias(profile.alias(), metrics));
                String state = profile.usageLimited() ? "用量暂停"
                        : profile.identity().get().planEnabled() ? "已授权" : "请在「账号管理」授权方案";
                return "当前选用   " + name + "   ·   第 " + (i + 1) + " 位   ·   " + state;
            }
        }
        if (signedIn == 0) return accounts.isEmpty()
                ? "本机模式   ·   在「账号管理」中添加账号即可登录"
                : "尚未登录   ·   请在「账号管理」中选择要登录的账号";
        if (accounts.stream().noneMatch(Profile::availableForNewTask)) {
            return "已登录 " + signedIn + " 个账号   ·   请在「账号管理」中核对授权和用量";
        }
        return "已登录 " + signedIn + " 个账号   ·   请在「账号管理」中点「选用账号」";
    }

    private static String display(String alias) {
        return alias.isEmpty() ? "别名已隐藏" : alias;
    }

    private static void selection(StudioCanvas c, List<Profile> accounts, List<String> names,
                                  Map<String, Integer> occurrences) {
        for (int i = 0; i < accounts.size(); i++) {
            Profile profile = accounts.get(i);
            if (!profile.selected()) continue;
            String page = accounts.size() > PAGE_SIZE ? " · 第 " + (i / PAGE_SIZE + 1) + " 页" : "";
            String status = profile.usageLimited() ? "暂停 · " : "";
            c.lines(status + "选中第 " + (i + 1) + " 位" + page, 301, 138, 211, 16, 1,
                    profile.usageLimited() ? ALERT : MUTED);
            String label = display(names.get(i));
            c.text(label, 301, 164, 18, INK);
            if (occurrences.get(label.toLowerCase(Locale.ROOT)) > 1) c.text("同名", 472, 164, 15, ALERT);
            return;
        }
        c.text("尚未选用账号", 376, 152, 17, INK);
    }

    // Preserve distinguishing suffixes when several workspaces share the same long prefix.
    static String alias(String value, FontMetrics metrics) {
        if (value == null) return "";
        String name = Normalizer.normalize(value, Normalizer.Form.NFKC).strip();
        if (name.contains("@") || name.codePoints().anyMatch(c ->
                Character.isISOControl(c) || Character.getType(c) == Character.FORMAT)) return "";
        if (name.length() < 128 && metrics.stringWidth(name) <= 158) return name;
        int left = 0, right = name.length();
        String shortened = "…";
        while (left < right && left + name.length() - right < 128) {
            if (left <= name.length() - right) left = name.offsetByCodePoints(left, 1);
            else right = name.offsetByCodePoints(right, -1);
            String next = name.substring(0, left) + "…" + name.substring(right);
            if (metrics.stringWidth(next) > 158) break;
            shortened = next;
        }
        return shortened;
    }

    static String state(Profile profile) {
        return state(profile, Instant.now());
    }

    static String state(Profile profile, Instant now) {
        boolean limited = profile.usageLimited();
        if (profile.identity().isEmpty()) {
            if (profile.lastVerifiedAt().isPresent()) {
                return limited ? "用量暂停 · 请用本机浏览器重新登录" : "未登录 · 请用本机浏览器重新登录";
            }
            return limited ? "未登录 · 用量暂停" : "未登录 · 请用本机浏览器登录";
        }
        if (!profile.identity().get().planEnabled()) return limited ? "待授权 · 用量暂停" : "已登录 · 请授权方案";
        if (limited) return profile.selected() ? "用量暂停 · 核对用量后恢复" : "用量暂停 · 选用后仍需核对";
        return UsageWindows.hint(profile.windows(), profile.selected(), now);
    }

    static String timestamp(Profile profile) {
        if (profile.usageLimited()) {
            return profile.usageStoppedAt().map(t -> "本机暂停  " + STAMP.format(t)).orElse("未记录暂停时间");
        }
        return profile.lastVerifiedAt().map(t -> "上次验证  " + STAMP.format(t))
                .orElse(profile.identity().isPresent() ? "未记录验证时间" : "尚未验证");
    }

    static String usageReport(Profile profile, Instant now) {
        boolean authorized = profile.identity().filter(Account::planEnabled).isPresent();
        var details = profile.windows().filter(w -> authorized).map(w -> w.details(now)).orElseGet(List::of);
        String reading = !details.isEmpty() ? String.join("\n\n", details)
                : authorized ? UsageWindows.hint(profile.windows(), profile.selected(), now) : state(profile, now);
        return "Codex 窗口参考    ·    本机时间    ·    打开时的读数\n\n"
                + (profile.usageLimited() ? "此账号已暂停。确认额度可用后，请到账号管理手动恢复。\n" : "")
                + reading
                + "\n\n刷新模型、聊天或研究时，服务可能随回复提供窗口读数。"
                + "\n读数最多有效 5 分钟，窗口重置时提前失效。重新打开可更新显示。"
                + "\n\nChatGPT 方案与本游戏的额度"
                + "\n上述窗口仅计量 Codex。游戏尚未收到方案和应用的剩余额度。"
                + "\n「管理用量」可打开官方设置，核对方案用量和应用上限。";
    }

    static String loginNote(Profile profile, boolean remembered) {
        if (profile.identity().isEmpty()) return profile.lastVerifiedAt().isPresent()
                ? "上次验证仅供参考，当前未登录。" : "";
        if (!remembered) return "仅本次登录 · 关闭游戏后需重新登录";
        if (!profile.identity().orElseThrow().planEnabled()) return "已记住登录 · 仍需授权方案";
        if (profile.usageLimited()) return "已记住登录 · 仍需核对用量后恢复";
        return "已记住登录 · 下次可直接选用";
    }

    private static void entry(StudioCanvas c, Profile profile, int index, int y, int count, String alias,
                              boolean duplicate, Instant now, boolean remembered) {
        Graphics2D g = c.g;
        boolean active = profile.selected();
        boolean signedIn = profile.identity().isPresent();
        boolean plan = profile.identity().map(Account::planEnabled).orElse(false);
        boolean limited = profile.usageLimited();
        g.setColor(active ? new Color(0xE2EBD9) : new Color(0xFFF9E9));
        g.fillRoundRect(LEFT, y, RIGHT - LEFT, HEIGHT, 13, 13);
        g.setColor(active ? INK : RULE);
        g.drawRoundRect(LEFT, y, RIGHT - LEFT, HEIGHT, 13, 13);
        if (count > 1 && !(index == count - 1 && index % PAGE_SIZE == 0)) {
            c.area("account_drag_" + index, LEFT + 2, y + 4, 60, HEIGHT - 8, true);
            g.setColor(active ? INK : GOLD);
            for (int dx : new int[]{90, 96}) {
                for (int dy : new int[]{36, 43, 50}) g.fillOval(dx, y + dy, 4, 4);
            }
        }
        c.title(Integer.toString(index + 1), 109, y + 52, index < 99 ? 21 : 15, GOLD);
        c.text(display(alias), 147, y + 27, 20, INK);
        if (duplicate) c.text(active ? "选中·同名" : "同名", 312, y + 26, 15, ALERT);
        else if (active) c.text("已选中", 319, y + 26, 15, INK);
        var readings = profile.windows().filter(w -> plan && !limited).map(w -> w.rows(now)).orElseGet(List::of);
        rowText(c, readings.isEmpty() ? state(profile, now) : readings.getFirst(), y + 53, limited ? ALERT : INK);
        rowText(c, readings.size() == 2 ? readings.getLast() : timestamp(profile), y + 77,
                readings.size() == 2 ? INK : MUTED);
        String note = loginNote(profile, remembered);
        if (!note.isEmpty()) c.text(note, 389, y + 21, 16, remembered ? INK : GOLD);
        if (!readings.isEmpty()) {
            String source = "Codex 参考 · " + TIME.format(profile.windows().orElseThrow().observedAt()) + " 收到";
            c.text(source, RIGHT - GAP - c.width(source, 15), y + 21, 15, MUTED);
        }

        int top = y + 34;
        if (!signedIn) {
            c.button("account_login_" + index, "Continue with ChatGPT", ACTION_LEFT, top,
                    2 * ACTION_WIDTH + GAP, BUTTON_HEIGHT, false, true);
        } else {
            if (!plan) {
                action(c, "account_login_" + index, "授权方案", 0, top, true);
            } else if (!active) {
                action(c, "account_select_" + index, "选用账号", 0, top, true);
            } else if (limited) {
                action(c, "account_resume_" + index, "核对后恢复", 0, top, true);
            }
            action(c, "account_logout_" + index, "退出登录", 1, top, false);
        }
        action(c, "account_rename_" + index, "改名", 2, top, duplicate || alias.isEmpty());
        if (index > 0) action(c, "account_up_" + index, "上移", 3, top, false);
        if (index + 1 < count) action(c, "account_down_" + index, "下移", index > 0 ? 4 : 3, top, false);
    }

    private static void rowText(StudioCanvas c, String text, int y, Color color) {
        int size = 16;
        while (size > 12 && c.width(text, size) > ACTION_LEFT - 147 - GAP) size--;
        c.text(text, 147, y, size, color);
    }

    private static void action(StudioCanvas c, String id, String label, int column, int y, boolean gold) {
        c.button(id, label, ACTION_LEFT + column * (ACTION_WIDTH + GAP), y, ACTION_WIDTH, BUTTON_HEIGHT, gold, true);
    }

    private static void invitation(StudioCanvas c) {
        Graphics2D g = c.g;
        g.setColor(new Color(0xE4CF9F));
        g.fillRoundRect(128, 328, 160, 141, 16, 16);
        g.setColor(INK);
        g.fillRoundRect(123, 322, 160, 141, 16, 16);
        g.setColor(new Color(0xF5D799));
        g.drawRoundRect(131, 330, 144, 125, 10, 10);
        g.fillOval(185, 351, 36, 36);
        g.fillArc(165, 395, 76, 62, 0, 180);
        c.title("先给账号取个别名", 332, 334, 29, INK);
        c.lines("点「添加账号」，用别名区分个人和实验室工作区。在本机浏览器中登录并授权，再回到游戏点「选用账号」。",
                333, 385, 466, 19, 3, MUTED);
        c.text("暂时跳过，也可以在本机阅读和整理论文。", 333, 492, 17, GOLD);
    }
}
