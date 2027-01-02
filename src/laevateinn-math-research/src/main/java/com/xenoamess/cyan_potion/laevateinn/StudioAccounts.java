package com.xenoamess.cyan_potion.laevateinn;

import static com.xenoamess.cyan_potion.laevateinn.ReportText.reportText;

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
import java.util.function.Function;
import java.util.function.Predicate;

/** Native account list. Control suffixes are absolute zero-based indices in the displayed snapshot. */
final class StudioAccounts {
    static final int PAGE_SIZE = 4;
    static final String LOGIN_REMINDER = "别名仅作标记。请核对本机浏览器里的账号和工作区。";
    static final String LOGIN_POLICY = "登录后默认启用。「退出登录」清除已记住的登录。";
    static final int LEFT = 78, RIGHT = 844, TOP = 218, STEP = 97, HEIGHT = 89;
    private static final String NO_READING = "暂无 Codex 窗口读数";
    private static final String IN_USE = "另一窗口正在使用";
    private static final String REOPEN = "请完全退出其他窗口后重开游戏";
    private static final int BUTTON_HEIGHT = 40, GAP = 8, BUTTON_WIDTH = 102;
    private static final int ACTION_WIDTH = 56, AUTH_WIDTH = 100, LOGOUT_WIDTH = 88;
    private static final int ACTION_LEFT = RIGHT - 4 * ACTION_WIDTH - AUTH_WIDTH - LOGOUT_WIDTH - 6 * GAP;
    private static final int TOGGLE_LEFT = ACTION_LEFT + AUTH_WIDTH + GAP;
    private static final int LOGOUT_LEFT = TOGGLE_LEFT + ACTION_WIDTH + GAP;
    private static final int RENAME_LEFT = LOGOUT_LEFT + LOGOUT_WIDTH + GAP;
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
        paint(c, accounts, page, remembered, ignored -> "");
    }

    static void paint(StudioCanvas c, List<Profile> accounts, int page, Predicate<UUID> remembered,
                      Function<UUID, String> refreshStatus) {
        paint(c, accounts, page, remembered, refreshStatus, false);
    }

    static void paint(StudioCanvas c, List<Profile> accounts, int page, Predicate<UUID> remembered,
                      Function<UUID, String> refreshStatus, boolean drawing) {
        paint(c, accounts, page, remembered, refreshStatus, drawing, null);
    }

    static void paint(StudioCanvas c, List<Profile> accounts, int page, Predicate<UUID> remembered,
                      Function<UUID, String> refreshStatus, boolean drawing, StudioChatUsage chatUsage) {
        int count = accounts.size();
        int pages = pageCount(count);
        page = Math.clamp(page, 0, pages - 1);
        int start = page * PAGE_SIZE;
        Instant now = Instant.now();
        c.title(c.tr("ui.accounts.chatgptAccount"), 79, 159, 34, INK);
        if (accounts.stream().anyMatch(p -> p.identity().isPresent())) {
            panelButton(c, "account_limits", c.tr("caption.researchSession.usageDetails"), 1, 125, false);
        }
        panelButton(c, "account_add", c.tr("caption.accountInput.addAccount"), 2, 125, true);
        c.text(c.caption(drawing ? drawHint(accounts) : priorityHint(accounts)), 81, 195, 17, MUTED);
        c.g.setColor(RULE);
        c.g.drawLine(LEFT, 207, RIGHT, 207);
        c.g.drawLine(LEFT, 612, RIGHT, 612);
        if (count == 0) {
            invitation(c);
        }
        var metrics = c.metrics(20);
        var names = accounts.stream().map(p -> accountAlias(p, metrics)).toList();
        var occurrences = new HashMap<String, Integer>();
        for (String name : names) occurrences.merge(display(name).toLowerCase(Locale.ROOT), 1, Integer::sum);
        int preferred = chatPosition(accounts);
        if (count > 0) preference(c, preferred, names, occurrences);
        boolean ambiguous = false, hasUsage = false;
        for (int row = 0; row < PAGE_SIZE && start + row < count; row++) {
            int index = start + row;
            String name = names.get(index);
            boolean duplicate = occurrences.get(display(name).toLowerCase(Locale.ROOT)) > 1;
            ambiguous |= duplicate || name.isEmpty();
            Profile profile = accounts.get(index);
            String tokens = chatUsage == null ? "" : chatUsage.card(profile);
            hasUsage |= !tokens.isEmpty();
            entry(c, profile, index, TOP + row * STEP, count, name, duplicate, index + 1 == preferred, now,
                    profile.identity().isPresent() && remembered.test(profile.id()), refreshStatus, drawing,
                    tokens);
        }

        boolean paused = accounts.stream().anyMatch(p -> p.usageLimited() && !p.restoreBusy());
        boolean verifyLogin = count > 1 && accounts.stream().anyMatch(p ->
                !p.restoreBusy() && p.identity().filter(Account::planEnabled).isEmpty());
        String hint = paused ? c.tr("ui.accounts.oneAccountHasBeenSuspended")
                : c.tr("ui.accounts.theAvailableAccountsWillPeriodically");
        if (hasUsage) {
            hint = (paused ? c.tr("ui.accounts.pleaseCheckTheUsageManagement") : c.tr("ui.accounts.theWindowResetTimeIs"))
                    + c.tr("ui.accounts.chatAndDrawCardsOnly");
        }
        c.text(hint, 81, 634, c.width(hint, 17) <= RIGHT - 81 ? 17 : 15, INK);
        c.text(drawing ? c.tr("ui.accounts.whetherToEnableOrDisable")
                        : verifyLogin ? LOGIN_REMINDER : count > 1 ? c.tr("ui.accounts.dragTheNumbersToAdjust")
                        : c.tr("ui.accounts.afterTheAccountLimitIs"),
                81, 658, 16, !drawing && verifyLogin ? ALERT : MUTED);
        c.text(c.caption(LOGIN_POLICY), 81, 681, pages > 1 ? 15 : 16, MUTED);
        if (count > 0) {
            c.text((ambiguous ? c.tr("ui.accounts.theAliasIsDuplicateOr") : "") +
                            c.tr("ui.accounts.theTopicCardThatHas"),
                    81, 705, 16, ambiguous ? ALERT : INK);
        }
        if (pages > 1) {
            if (page > 0) panelButton(c, "account_previous", c.tr("ui.accounts.prev"), 0, 638, false);
            String pageLabel = (page + 1) + " / " + pages;
            int size = pages > 99 ? 15 : 17;
            c.text(pageLabel, RIGHT - BUTTON_WIDTH - GAP - (BUTTON_WIDTH + c.width(pageLabel, size)) / 2,
                    664, size, INK);
            if (page + 1 < pages) panelButton(c, "account_next", c.tr("ui.accounts.next"), 2, 638, false);
        }
    }

    private static void panelButton(StudioCanvas c, String id, String label, int column, int y, boolean gold) {
        c.button(id, label, RIGHT - BUTTON_WIDTH - (2 - column) * (BUTTON_WIDTH + GAP), y,
                BUTTON_WIDTH, BUTTON_HEIGHT, gold, true);
    }

    static String approvalBlock(Advisor advisor, boolean batch) {
        return approvalBlock(advisor, usagePauseHint(batch));
    }

    static String approvalBlock(Advisor advisor, String pauseHint) {
        try {
            return advisor.refreshUsagePause() ? pauseHint : "";
        } catch (Advisor.Notice unavailable) {
            return unavailable.getMessage();
        }
    }

    // The dialogue bar has room for one line, including while another paper can be steered.
    static String usagePauseHint(boolean batch) {
        return "用量暂停。到「研究设置 → 账号管理」核对后恢复，"
                + (batch ? "回队列点「开始研究」。" : "回到本篇继续研究。");
    }

    /** The first eligible account in the list is preferred for new tasks only. */
    static int chatPosition(List<Profile> accounts) {
        for (int i = 0; i < accounts.size(); i++) {
            if (accounts.get(i).availableForNewTask()) return i + 1;
        }
        return 0;
    }

    static String priorityHint(List<Profile> accounts) {
        int preferred = chatPosition(accounts);
        if (accounts.isEmpty()) return "登录并授权 ChatGPT 方案后，新任务按顺序使用已启用账号。";
        if (preferred == 0 && accounts.stream().anyMatch(Profile::restoreBusy)) {
            return "暂无可用账号。" + REOPEN + "，以恢复被占用的账号。";
        }
        if (preferred == 0) return "暂无可用账号。请核对登录、授权、启用状态和用量。调整顺序不影响正在进行的任务。";
        return "新任务按顺序使用已启用账号，首选第 " + preferred + " 位。调整顺序不影响正在进行的任务。";
    }

    private static String drawHint(List<Profile> accounts) {
        for (int i = 0; i < accounts.size(); i++) {
            if (accounts.get(i).selected()) {
                return "第 " + (i + 1) + " 位账号正在后台抽卡。抽卡结束后可调整顺序、登录或退出该账号。";
            }
        }
        return "正在后台抽卡。抽卡结束后可调整账号顺序或登录。";
    }

    /** Only the local alias is displayed here. */
    static String settingsStatus(StudioCanvas c, List<Profile> accounts, FontMetrics metrics) {
        int preferred = chatPosition(accounts);
        if (preferred > 0) {
            String name = display(accountAlias(accounts.get(preferred - 1), metrics));
            return c.format("accounts.preferred", "alias", name, "number", preferred);
        }
        return c.caption(settingsStatus(accounts, metrics));
    }

    static String settingsStatus(List<Profile> accounts, FontMetrics metrics) {
        int preferred = chatPosition(accounts);
        if (preferred > 0) {
            String name = display(accountAlias(accounts.get(preferred - 1), metrics));
            return "新任务首选   " + name + "   ·   第 " + preferred + " 位   ·   已登录并授权";
        }
        var signedIn = accounts.stream().filter(p -> p.identity().isPresent()).toList();
        if (signedIn.isEmpty() && accounts.stream().anyMatch(Profile::restoreBusy)) {
            return IN_USE + "账号。" + REOPEN + "。";
        }
        if (signedIn.isEmpty()) return accounts.isEmpty()
                ? "本机模式   ·   在「账号管理」中添加账号即可登录"
                : "尚未登录   ·   请在「账号管理」中登录";
        String reason = signedIn.stream().noneMatch(Profile::enabled) ? "均已禁用"
                : signedIn.stream().allMatch(Profile::usageLimited) ? "用量暂停" : "暂无可用账号";
        return "已登录 " + signedIn.size() + " 个账号   ·   " + reason + "   ·   请在「账号管理」中核对";
    }

    private static String display(String alias) {
        return alias.isEmpty() ? "别名已隐藏" : alias;
    }

    static String accountAlias(Profile profile, FontMetrics metrics) {
        return profile.hasPrivateAlias() ? "" : alias(profile.alias(), metrics);
    }

    private static void preference(StudioCanvas c, int preferred, List<String> names, Map<String, Integer> occurrences) {
        if (preferred == 0) {
            c.text(c.tr("caption.accounts.noAvailableAccountCurrently"), 376, 152, 17, MUTED);
            return;
        }
        String page = names.size() > PAGE_SIZE ? c.tr("caption.deskEntries.chapter") + ((preferred - 1) / PAGE_SIZE + 1) + c.tr("caption.chat.pages") : "";
        c.lines(c.tr("caption.resources.firstChoiceIs") + preferred + c.tr("ui.accountDrag.bit") + page, 301, 138, 211, 16, 1, MUTED);
        String label = display(names.get(preferred - 1));
        c.text(label, 301, 164, 18, INK);
        if (occurrences.get(label.toLowerCase(Locale.ROOT)) > 1) c.text(c.tr("ui.accounts.sameName"), 472, 164, 15, ALERT);
    }

    private static String visibleAlias(String value) {
        if (value == null) return "";
        String name = Normalizer.normalize(value, Normalizer.Form.NFKC).strip();
        if (name.contains("@") || name.codePoints().anyMatch(c ->
                Character.isISOControl(c) || Character.getType(c) == Character.FORMAT
                        || c == '\u2028' || c == '\u2029')) return "";
        return name;
    }

    // Preserve distinguishing suffixes when several workspaces share the same long prefix.
    static String alias(String value, FontMetrics metrics) {
        return alias(value, metrics, 158);
    }

    static int aliasWidth(String name, FontMetrics metrics) {
        if (name.isEmpty() || metrics.getFont().canDisplayUpTo(name) < 0) return metrics.stringWidth(name);
        var styled = StudioCard.styled(metrics.getFont(), name);
        var layout = new java.awt.font.TextLayout(styled.getIterator(), metrics.getFontRenderContext());
        return (int) Math.ceil(Math.max(layout.getAdvance(), layout.getBounds().getMaxX()));
    }

    static String alias(String value, FontMetrics metrics, int width) {
        String name = visibleAlias(value);
        if (name.length() < 128 && aliasWidth(name, metrics) <= width) return name;
        int left = 0, right = name.length();
        String shortened = "…";
        while (left < right && left + name.length() - right < 128) {
            if (left <= name.length() - right) left = name.offsetByCodePoints(left, 1);
            else right = name.offsetByCodePoints(right, -1);
            String next = name.substring(0, left) + "…" + name.substring(right);
            if (aliasWidth(next, metrics) > width) break;
            shortened = next;
        }
        return shortened;
    }

    static String state(Profile profile) {
        return state(profile, Instant.now());
    }

    private static String loginInstruction(Profile profile) {
        if (profile.restoreBusy()) return REOPEN;
        return profile.lastVerifiedAt().isPresent() ? "请用本机浏览器重新登录" : "请用本机浏览器登录";
    }

    static String state(Profile profile, Instant now) {
        if (profile.restoreBusy()) return IN_USE + "此账号。" + REOPEN + "。";
        if (profile.identity().isEmpty()) {
            return (profile.usageLimited() ? "已暂停" : "未登录") + " · " + loginInstruction(profile);
        }
        if (profile.usageLimited()) return "已暂停 · 核对用量后恢复";
        if (!profile.enabled()) return "已禁用";
        if (!profile.identity().orElseThrow().planEnabled()) return "已登录 · 请授权方案";
        return profile.windows().isEmpty() ? NO_READING : UsageWindows.hint(profile.windows(), now);
    }

    static String priorityLabel(Profile profile, boolean preferred) {
        if (profile.usageLimited()) return profile.enabled() ? "已暂停" : "已禁用 · 已暂停";
        if (profile.restoreBusy()) return "已占用";
        if (profile.identity().isEmpty()) return "未登录";
        if (!profile.enabled()) return "已禁用";
        if (!profile.availableForNewTask()) return "待授权";
        return preferred ? "首选" : "顺序后备";
    }

    static String timestamp(Profile profile) {
        if (profile.usageLimited()) {
            return profile.usageStoppedAt().map(t -> "本机暂停  " + STAMP.format(t)).orElse("未记录暂停时间");
        }
        return profile.lastVerifiedAt().map(t -> "上次验证  " + STAMP.format(t))
                .orElse(profile.identity().isPresent() ? "未记录验证时间" : "尚未验证");
    }

    // Only eligible accounts refresh. Keep any reason for retiring the last reading alongside that status.
    private static List<String> missingReading(Profile profile, Instant now, Function<UUID, String> refreshStatus) {
        if (profile.identity().isEmpty()) return List.of(loginInstruction(profile));
        String status;
        if (!profile.identity().orElseThrow().planEnabled()) status = reportText("请先点「授权方案」");
        else if (profile.usageLimited()) status = reportText("核对用量后再恢复");
        else if (!profile.enabled()) status = reportText("启用后自动刷新模型");
        else status = refreshStatus.apply(profile.id());

        if (profile.windows().isEmpty()) return List.of(status.isBlank() ? NO_READING : status);
        String reason = UsageWindows.hint(profile.windows(), now);
        return status.isBlank() ? List.of(reason) : List.of(status, reason);
    }

    private static String usageEntry(Profile profile, Instant now, Function<UUID, String> refreshStatus) {
        var details = profile.windows().map(w -> w.details(now)).orElseGet(List::of);
        if (details.isEmpty()) return String.join("  ·  ", missingReading(profile, now, refreshStatus));
        return (profile.usageLimited() ? reportText("确认额度可用后，请在账号管理点「核对后恢复」。\n") : "")
                + String.join("\n", details);
    }

    static String usageReport(Profile profile, Instant now) {
        return usageReport(List.of(profile), now);
    }

    static String usageReport(List<Profile> accounts, Instant now) {
        return usageReport(accounts, now, ignored -> "");
    }

    static String usageReport(List<Profile> accounts, Instant now, Function<UUID, String> refreshStatus) {
        return usageReport(accounts, now, refreshStatus, null);
    }

    static String usageReport(List<Profile> accounts, Instant now, Function<UUID, String> refreshStatus,
                              Function<UUID, String> registrationUsage) {
        return usageReport(accounts, now, refreshStatus, registrationUsage, null);
    }

    static String usageReport(List<Profile> accounts, Instant now, Function<UUID, String> refreshStatus,
                              Function<UUID, String> registrationUsage, StudioChatUsage chatUsage) {
        int preferred = chatPosition(accounts);
        var entries = new StringBuilder();
        boolean hasUsage = false;
        for (int i = 0; i < accounts.size(); i++) {
            Profile profile = accounts.get(i);
            if (profile.identity().isEmpty()) continue;
            if (!entries.isEmpty()) entries.append('\n');
            String name = display(profile.hasPrivateAlias() ? "" : visibleAlias(profile.alias()));
            if (name.codePointCount(0, name.length()) > 17) {
                name = name.substring(0, name.offsetByCodePoints(0, 8)) + "…"
                        + name.substring(name.offsetByCodePoints(name.length(), -8));
            }
            entries.append(reportText("第 ")).append(i + 1).append(reportText(" 位  ·  ")).append(name).append("  ·  ")
                    .append(priorityLabel(profile, i + 1 == preferred)).append('\n')
                    .append(usageEntry(profile, now, refreshStatus));
            if (registrationUsage != null) entries.append('\n').append(registrationUsage.apply(profile.id()));
            if (chatUsage != null) {
                String detail = chatUsage.detail(profile);
                if (!detail.isEmpty()) {
                    hasUsage = true;
                    entries.append('\n').append(detail);
                }
            }
        }
        if (entries.isEmpty()) return reportText("尚未登录，暂无账号用量可查看。");
        String scope = registrationUsage == null ? ""
                : reportText("研究预算累计自动研究和中文伴读。同一登记位换号登录后仍合计历史记录。\n");
        if (hasUsage) scope += reportText("账号卡合计本次运行中当前登录的聊天和抽卡用量。\n");
        if (registrationUsage != null || hasUsage) {
            scope += reportText("token 只计服务已报数量，缺报标为未知。不能据此推算订阅余额。\n");
        }
        return scope + reportText("Codex 窗口参考    ·    本机时间    ·    最多有效 5 分钟，窗口重置时失效\n")
                + entries
                + reportText("\n模型目录不提供 ChatGPT 方案余额。请到「管理用量」核对账号及额度。")
                + reportText("\n游戏使用订阅授权，无法提供客户端证明或代管外部令牌。");
    }

    static String loginNote(Profile profile, boolean remembered) {
        if (profile.identity().isEmpty()) return profile.lastVerifiedAt().isPresent()
                ? "上次验证仅供参考。" : "";
        return "已登录 · " + (profile.identity().orElseThrow().planEnabled() ? "已授权" : "待授权")
                + (remembered ? " · 已记住" : " · 仅限本次");
    }

    private static void entry(StudioCanvas c, Profile profile, int index, int y, int count, String alias,
                              boolean duplicate, boolean preferred, Instant now, boolean remembered,
                              Function<UUID, String> refreshStatus, boolean drawing, String tokens) {
        Graphics2D g = c.g;
        boolean signedIn = profile.identity().isPresent();
        boolean plan = profile.identity().map(Account::planEnabled).orElse(false);
        boolean limited = profile.usageLimited();
        g.setColor(preferred ? new Color(0xE2EBD9) : new Color(0xFFF9E9));
        g.fillRoundRect(LEFT, y, RIGHT - LEFT, HEIGHT, 13, 13);
        g.setColor(preferred ? INK : RULE);
        g.drawRoundRect(LEFT, y, RIGHT - LEFT, HEIGHT, 13, 13);
        if (!drawing && count > 1 && !(index == count - 1 && index % PAGE_SIZE == 0)) {
            c.area("account_drag_" + index, LEFT + 2, y + 4, 60, HEIGHT - 8, true);
            g.setColor(preferred ? INK : GOLD);
            for (int dx : new int[]{90, 96}) {
                for (int dy : new int[]{36, 43, 50}) g.fillOval(dx, y + dy, 4, 4);
            }
        }
        c.title(Integer.toString(index + 1), 109, y + 52, index < 99 ? 21 : 15, GOLD);
        c.text(display(alias), 147, y + 25, 20, INK);
        if (duplicate) c.text(c.tr("ui.accounts.sameName"), 312, y + 24, 15, ALERT);
        c.text(c.caption(priorityLabel(profile, preferred)), 354, y + 24, 16, limited ? ALERT : preferred ? INK : GOLD);
        String note = loginNote(profile, remembered);
        if (!note.isEmpty()) c.text(note, 470, y + 24, 15, remembered ? INK : MUTED);

        var readings = profile.windows().filter(w -> signedIn).map(w -> w.rows(now)).orElseGet(List::of);
        if (readings.isEmpty()) {
            var lines = missingReading(profile, now, refreshStatus);
            rowText(c, lines.getFirst(), y + 53, MUTED);
            rowText(c, lines.size() == 2 ? lines.getLast() : timestamp(profile), y + 77, MUTED);
            if (!tokens.isEmpty()) {
                int available = RIGHT - GAP - (470 + c.width(note, 15) + GAP);
                String label = c.tr("ui.accounts.chattingAndDrawingCardsTokens") + tokens;
                int size = 15;
                while (size > 12 && c.width(label, size) > available) size--;
                if (c.width(label, size) > available) label = c.tr("ui.accounts.detailsAboutChattingAndDraw");
                c.text(label, RIGHT - GAP - c.width(label, size), y + 24, size, INK);
            }
        } else {
            rowText(c, readings.getFirst(), y + 53, INK);
            rowText(c, readings.size() == 2 ? readings.getLast() : timestamp(profile), y + 77,
                    readings.size() == 2 ? INK : MUTED);
            String source = c.tr("ui.accounts.codexReferences") + TIME.format(profile.windows().orElseThrow().observedAt()) + c.tr("ui.accounts.received");
            c.text(source, RIGHT - GAP - c.width(source, 15), y + 24, 15, MUTED);
            if (plan && !limited && !tokens.isEmpty()) {
                // Use only the vacant authorization slot. Keep both windows and their source visible.
                String label = c.tr("ui.accounts.chattingAndDrawingCards");
                String amount = "token " + tokens;
                int size = c.width(amount, 14) <= AUTH_WIDTH ? 14 : 12;
                if (c.width(amount, size) > AUTH_WIDTH) amount = c.tr("ui.accounts.seeUsageDetails");
                c.text(label, ACTION_LEFT + (AUTH_WIDTH - c.width(label, 13)) / 2, y + 50, 13, MUTED);
                c.text(amount, ACTION_LEFT + (AUTH_WIDTH - c.width(amount, size)) / 2, y + 71, size, INK);
            }
        }

        int top = y + 34;
        if (!signedIn) {
            int width = RENAME_LEFT - GAP - ACTION_LEFT;
            if (profile.restoreBusy()) c.disabledButton(IN_USE, ACTION_LEFT, top, width, BUTTON_HEIGHT);
            else if (drawing) c.disabledButton("Continue with ChatGPT", ACTION_LEFT, top, width, BUTTON_HEIGHT);
            else c.button("account_login_" + index, "Continue with ChatGPT", ACTION_LEFT, top, width, BUTTON_HEIGHT, false, true);
        } else {
            if (!plan) {
                if (drawing) c.disabledButton(c.tr("ui.accounts.authorizationPlan"), ACTION_LEFT, top, AUTH_WIDTH, BUTTON_HEIGHT);
                else c.button("account_login_" + index, c.tr("ui.accounts.authorizationPlan"), ACTION_LEFT, top, AUTH_WIDTH, BUTTON_HEIGHT, true, true);
            } else if (limited) {
                c.button("account_resume_" + index, c.tr("ui.accounts.afterVerificationRestoration"), ACTION_LEFT, top, AUTH_WIDTH, BUTTON_HEIGHT, true, true);
            }
            action(c, "account_toggle_" + index, profile.enabled() ? c.tr("ui.accounts.disabling") : c.tr("ui.accounts.enable"), TOGGLE_LEFT, top, !profile.enabled());
            if (drawing && profile.selected()) c.disabledButton(c.tr("ui.accounts.signOut"), LOGOUT_LEFT, top, LOGOUT_WIDTH, BUTTON_HEIGHT);
            else c.button("account_logout_" + index, c.tr("ui.accounts.signOut"), LOGOUT_LEFT, top, LOGOUT_WIDTH, BUTTON_HEIGHT, false, true);
        }
        action(c, "account_rename_" + index, c.tr("ui.accounts.rename"), RENAME_LEFT, top, duplicate || alias.isEmpty());
        if (!drawing && index > 0) action(c, "account_up_" + index, c.tr("ui.accounts.moveUp"), RENAME_LEFT + ACTION_WIDTH + GAP, top, false);
        if (!drawing && index + 1 < count) action(c, "account_down_" + index, c.tr("ui.accounts.moveDown"), RIGHT - ACTION_WIDTH - GAP, top, false);
    }

    private static void rowText(StudioCanvas c, String text, int y, Color color) {
        int size = 16;
        while (size > 12 && c.width(text, size) > ACTION_LEFT - 147 - GAP) size--;
        c.text(text, 147, y, size, color);
    }

    private static void action(StudioCanvas c, String id, String label, int x, int y, boolean gold) {
        c.button(id, label, x, y, ACTION_WIDTH, BUTTON_HEIGHT, gold, true);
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
        c.title(c.tr("ui.accounts.firstGiveTheAccountA"), 332, 334, 29, INK);
        c.lines(c.tr("ui.accounts.clickAddAccountToDistinguish"),
                333, 385, 466, 19, 3, MUTED);
        c.text(c.tr("ui.accounts.forNowYouCanSkip"), 333, 492, 17, GOLD);
    }
}
