package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.accounts.ChatGptAccounts.Profile;
import com.xenoamess.cyan_potion.laevateinn.accounts.UsageWindows;
import com.xenoamess.cyan_potion.laevateinn.auth.ChatGptAuth.Account;
import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.awt.Rectangle;
import java.io.IOException;
import java.net.http.HttpHeaders;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

class StudioAccountsTest {
    private static final Rectangle PANEL = new Rectangle(58, 115, 807, 598);
    private static final Account AUTHORIZED = new Account("private@example.test", true);

    @Test
    void emptyPickerOffersNativeSetupBelowTheSharedHeader() throws IOException {
        var canvas = new StudioCanvas();
        assertEquals(1, StudioAccounts.pageCount(0));
        assertEquals(Set.of("account_add"), paint(canvas, List.of(), 0));
        assertEquals(-1, StudioAccounts.dropIndex(111, 250, 0, 0));
    }

    @Test
    void exposesOnlyApplicableActionsForEachRegistration() throws IOException {
        var canvas = new StudioCanvas();
        var rows = List.of(profile("本机", null, false, false),
                profile("未授权", new Account("private@example.test", false), false, false),
                profile("已授权", AUTHORIZED, false, false),
                profile("用量暂停", AUTHORIZED, true, true));
        var controls = paint(canvas, rows, 0);
        assertTrue(controls.containsAll(List.of("account_login_0", "account_login_1", "account_logout_1",
                "account_limits", "account_logout_2", "account_resume_3", "account_logout_3")));
        for (int i = 0; i < rows.size(); i++) {
            assertTrue(controls.contains("account_rename_" + i));
            assertTrue(controls.contains("account_delete_" + i));
            assertEquals(i > 0, controls.contains("account_up_" + i));
            assertEquals(i < rows.size() - 1, controls.contains("account_down_" + i));
            assertFalse(controls.contains("account_select_" + i));
            assertEquals(i > 0, controls.contains("account_toggle_" + i));
            assertEquals(i == 3, controls.contains("account_resume_" + i));
        }
        assertFalse(controls.contains("account_logout_0"));
        assertFalse(controls.contains("account_login_2"));
        assertFalse(controls.contains("account_next"));
        var active = paint(canvas, List.of(profile("当前", AUTHORIZED, true, false)), 0);
        assertEquals(Set.of("account_add", "account_limits", "account_toggle_0",
                "account_logout_0", "account_rename_0", "account_delete_0"), active);
    }

    @Test
    void clampsStalePagesAndReturnsAbsoluteDropTargetsOnlyInsideRows() throws IOException {
        var canvas = new StudioCanvas();
        var rows = IntStream.range(0, 9).mapToObj(i -> profile("研究组 " + i, AUTHORIZED, false, false)).toList();
        assertEquals(3, StudioAccounts.pageCount(rows.size()));
        var first = paint(canvas, rows, Integer.MIN_VALUE);
        assertTrue(first.contains("account_next"));
        assertTrue(first.contains("account_limits"));
        assertFalse(first.contains("account_previous"));
        var middle = paint(canvas, rows, 1);
        assertTrue(middle.containsAll(List.of("account_previous", "account_next", "account_up_4", "account_down_7")));
        for (int i = 4; i <= 7; i++) {
            var grip = canvas.find("account_drag_" + i);
            assertEquals(i, StudioAccounts.dropIndex(grip.x() + 6, grip.y() + 10, rows.size(), 1));
        }
        var last = paint(canvas, rows, Integer.MAX_VALUE);
        assertTrue(last.containsAll(List.of("account_previous", "account_up_8", "account_toggle_8")));
        assertFalse(last.contains("account_down_8"));
        assertFalse(last.contains("account_next"));
        assertEquals(8, StudioAccounts.dropIndex(500, 250, 9, Integer.MAX_VALUE));
        assertEquals(-1, StudioAccounts.dropIndex(500, 350, 9, 2));
        assertEquals(-1, StudioAccounts.dropIndex(500, 309, 9, 1));
        assertEquals(-1, StudioAccounts.dropIndex(31, 250, 9, 1));
        assertFalse(last.contains("account_drag_8"));
    }

    @Test void accountButtonsShareHeightAndSpacingAcrossRowsAndPages() throws IOException {
        var canvas = new StudioCanvas();
        var rows = IntStream.range(0, 9).mapToObj(i ->
                profile("账号 " + i, i == 4 ? null : AUTHORIZED, i == 6, i == 6)).toList();
        paint(canvas, rows, 1);
        var resume = canvas.find("account_resume_6");
        var login = canvas.find("account_login_4");
        for (var button : canvas.controls) {
            if (!button.id().startsWith("account_drag_")) assertEquals(resume.h(), button.h(), button.id());
        }
        assertEquals(canvas.find("account_logout_6").x(), login.x());
        assertEquals(canvas.find("account_logout_6").w(), login.w());
        assertEquals(login.x() + login.w() + 6, canvas.find("account_rename_4").x());
        int x = resume.x() + resume.w() + 6;
        for (String name : List.of("toggle", "logout", "rename", "up", "down")) {
            var button = canvas.find("account_" + name + "_6");
            var above = canvas.find("account_" + name + "_5");
            assertEquals(above.w(), button.w());
            assertEquals(above.x(), button.x());
            assertEquals(resume.y(), button.y());
            assertEquals(x, button.x());
            x += button.w() + 6;
        }
        var deletion = canvas.find("account_delete_6");
        assertEquals(x, deletion.x());
        assertEquals(canvas.find("account_rename_6").w(), deletion.w());
        assertEquals(canvas.find("account_logout_6").w(), deletion.w());
        assertEquals(deletion.x(), canvas.find("account_delete_4").x());
        assertEquals(StudioAccounts.RIGHT, deletion.x() + deletion.w() + 8);
        var details = canvas.find("account_limits");
        assertEquals(canvas.find("account_previous").x() + details.w() + 8, details.x());
        var add = canvas.find("account_add");
        assertEquals(details.x() + details.w() + 8, add.x());
        assertEquals(StudioAccounts.RIGHT, add.x() + add.w());
    }

    @Test
    void pixelsDependOnAliasAndStateButNeverOnEmailOrRegistrationId() throws IOException {
        var canvas = new StudioCanvas();
        var another = new Account("different@example.test", true);
        var original = pixels(canvas, profile("实验室", AUTHORIZED, false, false));
        assertArrayEquals(original, pixels(canvas, profile("实验室", another, false, false)));
        assertFalse(Arrays.equals(original, pixels(canvas, profile("个人研究", AUTHORIZED, false, false))));
        assertFalse(Arrays.equals(original, pixels(canvas, profile("实验室", AUTHORIZED, false, true))));
        assertArrayEquals(pixels(canvas, profile("private@example.test", AUTHORIZED, false, false)),
                pixels(canvas, profile("someone＠example.test", another, false, false)));
    }

    @Test void automaticNamesKeepBothEndsAndExplicitLocalAliasesStillHideLegacyEmails() throws IOException {
        var canvas = new StudioCanvas();
        String address = "researcher-" + "example".repeat(50) + "@mail.test (2)";
        var automatic = new Profile(UUID.randomUUID(), "ChatGPT 1234", Optional.of(AUTHORIZED),
                Optional.empty(), true, false, Optional.empty(), Optional.empty(), true, false, address);
        canvas.g = canvas.frame.createGraphics();
        try {
            var metrics = canvas.metrics(20);
            String name = StudioAccounts.accountAlias(automatic, metrics);
            assertTrue(name.contains("…") && name.endsWith("(2)"));
            assertTrue(StudioAccounts.aliasWidth(name, metrics) <= 158);
            assertTrue(StudioAccounts.settingsStatus(canvas, List.of(automatic), metrics).contains(name));
            assertTrue(StudioAccounts.accountLabel(canvas, 0, automatic).endsWith("@mail.test (2)"));
            assertEquals("", StudioAccounts.accountAlias(profile(address, AUTHORIZED, true, false), metrics));
        } finally {
            canvas.g.dispose();
        }
    }

    @Test void shortActionLabelsShareTheButtonSizeAndDeletionAlwaysHasASeparateConfirmation() throws IOException {
        var c = new StudioCanvas();
        var one = profile("工作室", AUTHORIZED, true, false);
        for (String language : List.of("zh-CN", "en")) {
            c.language.texts().setLanguage(language);
            boolean chinese = language.equals("zh-CN");
            assertEquals(chinese ? "登录" : "Login", c.tr("ui.accountActions.login"));
            assertEquals(chinese ? "退出" : "Sign out", c.tr("ui.accountActions.logout"));
            assertEquals(chinese ? "删除" : "Remove", c.tr("ui.accountActions.delete"));
            assertTrue(c.tr("ui.accountActions.policy").contains(c.tr("ui.accountActions.logout")));
            for (var rows : List.of(List.of(one), List.of(one, profile("备用", null, false, false)))) {
                paint(c, rows, 0);
                var delete = c.find("account_delete_0");
                c.g = c.frame.createGraphics();
                try {
                    for (String action : List.of("toggle", "logout", "rename")) {
                        var button = c.find("account_" + action + "_0");
                        assertEquals(button.y(), delete.y());
                        assertEquals(button.w(), delete.w());
                        assertEquals(button.h(), delete.h());
                    }
                    for (String label : List.of("login", "logout", "delete", "disable")) {
                        int size = chinese ? 20 : 12;
                        assertTrue(c.width(c.tr("ui.accountActions." + label), size) <= delete.w() - (chinese ? 18 : 8));
                    }
                    new StudioAccountDeletion(0, one).paint(c);
                    assertEquals(2, c.controls.size());
                    assertTrue(c.controls.stream().allMatch(StudioCanvas.Control::nativeOnly));
                    assertNotNull(c.find("account_delete_cancel"));
                    assertTrue(c.find("account_delete_confirm").y() > StudioAccounts.TOP
                            + (StudioAccounts.PAGE_SIZE - 1) * StudioAccounts.STEP + StudioAccounts.HEIGHT);
                    for (String label : List.of("deleteEffect", "deleteRetained"))
                        assertTrue(c.wrap(c.tr("ui.accountActions." + label), 730, 20, 3).size() <= 2);
                } finally {
                    c.g.dispose();
                }
            }
        }
    }

    @Test
    void preferredWorkspaceAndLossOfAvailabilityStayVisibleWhenPagingAway() throws IOException {
        var canvas = new StudioCanvas();
        var rows = new ArrayList<>(IntStream.range(0, 4)
                .mapToObj(i -> profile("研究组 " + i, null, false, false)).toList());
        rows.add(profile("实验室", AUTHORIZED, true, false));
        var original = header(canvas, rows);
        var another = new Account("different@example.test", true);
        rows.set(4, profile("实验室", another, false, false));
        assertArrayEquals(original, header(canvas, rows));
        rows.set(4, profile("个人研究", another, true, false));
        assertFalse(Arrays.equals(original, header(canvas, rows)));
        rows.set(4, profile("实验室", another, true, true));
        assertFalse(Arrays.equals(original, header(canvas, rows)));
        rows.set(4, profile("someone＠example.test", another, true, false));
        var hidden = header(canvas, rows);
        rows.set(4, profile("private@example.test", AUTHORIZED, true, false));
        assertArrayEquals(hidden, header(canvas, rows));
        var controls = paint(canvas, rows, 0);
        assertFalse(controls.contains("account_logout_4"));
        assertTrue(controls.contains("account_limits"));
    }

    private static int[] header(StudioCanvas canvas, List<Profile> rows) {
        paint(canvas, rows, 0);
        return canvas.frame.getRGB(303, 115, 269, 58, null, 0, 269);
    }

    @Test
    void previousVerificationAloneCannotRestoreALogin() {
        var row = new Profile(UUID.randomUUID(), "实验室", Optional.empty(), Optional.of(Instant.EPOCH),
                false, false);
        assertTrue(StudioAccounts.state(row).contains("本机浏览器重新登录"));
        assertEquals("未登录", StudioAccounts.priorityLabel(row, false));
        assertTrue(StudioAccounts.loginNote(row, true).contains("上次验证仅供参考"));
        assertFalse(StudioAccounts.loginNote(row, true).contains("已记住"));
        var paused = new Profile(row.id(), row.alias(), row.identity(), row.lastVerifiedAt(), false, true);
        assertTrue(StudioAccounts.state(paused).contains("重新登录"));
        assertTrue(StudioAccounts.state(paused).contains("暂停"));
    }

    @Test
    void restoreConflictReplacesOnlyThatRowsLoginAndExplainsHowToReleaseIt() throws IOException {
        var canvas = new StudioCanvas();
        var expired = new Profile(UUID.randomUUID(), "个人", Optional.empty(), Optional.of(Instant.EPOCH),
                false, false);
        var busy = new Profile(expired.id(), expired.alias(), expired.identity(), expired.lastVerifiedAt(),
                false, false, Optional.empty(), Optional.empty(), true, true);
        var paused = new Profile(UUID.randomUUID(), "暂停", Optional.empty(), Optional.of(Instant.EPOCH),
                false, true, Optional.of(Instant.EPOCH), Optional.empty(), false, true);
        var fresh = profile("新账号", null, false, false);
        var backup = profile("备用", AUTHORIZED, true, false);
        paint(canvas, List.of(expired, fresh, backup), 0);
        var old = canvas.find("account_login_0");
        var rows = List.of(busy, fresh, backup, paused);
        var controls = paint(canvas, rows, 0);
        assertEquals("", canvas.hit(old.x() + old.w() / 2, old.y() + old.h() / 2));
        assertFalse(controls.contains("account_login_0") || controls.contains("account_login_3")
                || controls.contains("account_resume_3"));
        assertTrue(controls.containsAll(List.of("account_rename_0", "account_login_1", "account_logout_2")));
        assertEquals("已占用", StudioAccounts.priorityLabel(busy, false));
        assertEquals("已禁用 · 已暂停", StudioAccounts.priorityLabel(paused, false));
        assertEquals(3, StudioAccounts.chatPosition(rows));
        assertTrue(StudioAccounts.priorityHint(List.of(busy)).contains("完全退出其他窗口后重开"));
        canvas.g = canvas.frame.createGraphics();
        try {
            var metrics = canvas.metrics(19);
            assertTrue(StudioAccounts.settingsStatus(rows, metrics).contains("第 3 位"));
            for (String line : List.of(StudioAccounts.state(busy), StudioAccounts.state(paused),
                    StudioAccounts.settingsStatus(List.of(busy), metrics))) {
                assertTrue(line.contains("另一窗口正在使用") && line.contains("完全退出其他窗口后重开"));
                assertFalse(line.contains("登录"));
                assertTrue(metrics.stringWidth(line) < 740);
            }
            assertTrue(canvas.width("请完全退出其他窗口后重开游戏", 16) <= old.x() - 147 - 8);
        } finally {
            canvas.g.dispose();
        }
        assertTrue(paint(canvas, List.of(expired), 0).contains("account_login_0"));
        assertTrue(StudioAccounts.state(expired).contains("重新登录"));
    }

    @Test
    void rememberedSignInDoesNotPromiseUsageOrHideARequiredAuthorization() {
        var active = profile("个人", AUTHORIZED, true, false);
        assertTrue(StudioAccounts.loginNote(active, true).contains("已记住"));
        assertTrue(StudioAccounts.loginNote(active, false).contains("仅限本次"));
        var restored = profile("恢复", AUTHORIZED, false, false);
        assertTrue(StudioAccounts.priorityHint(List.of(restored)).contains("首选第 1 位"));
        var paused = profile("个人", AUTHORIZED, true, true);
        assertEquals(StudioAccounts.loginNote(active, true), StudioAccounts.loginNote(paused, true));
        assertEquals("已暂停", StudioAccounts.priorityLabel(paused, false));
        var denied = profile("未授权", new Account("synthetic@example.test", false), false, false);
        assertTrue(StudioAccounts.loginNote(denied, true).contains("待授权"));
        assertFalse(StudioAccounts.loginNote(denied, true).contains("已授权"));
        assertTrue(StudioAccounts.loginNote(profile("新账号", null, false, false), false).isEmpty());
    }

    @Test
    void savingALoginChangesOnlyTheNoteAboveItsOwnButtons() throws IOException {
        var canvas = new StudioCanvas();
        var active = metered(Instant.now(), false);
        var paused = profile("暂停账号", AUTHORIZED, false, true);
        var previous = new Profile(UUID.randomUUID(), "以前", Optional.empty(), Optional.of(Instant.EPOCH), false, false);
        var rows = List.of(active, paused, previous);
        var before = paint(canvas, rows, 0);
        var original = canvas.frame.getRGB(0, 0, 900, 716, null, 0, 900);
        Set<UUID> checked = new HashSet<>();
        var after = paint(canvas, rows, 0, id -> {
            checked.add(id);
            return id.equals(active.id());
        });
        assertEquals(Set.of(active.id(), paused.id()), checked);
        assertEquals(before, after);
        var updated = canvas.frame.getRGB(0, 0, 900, 716, null, 0, 900);
        assertFalse(Arrays.equals(original, updated));
        Rectangle note = new Rectangle(470, 219, 200, 30);
        for (int i = 0; i < updated.length; i++) {
            if (original[i] != updated[i]) assertTrue(note.contains(i % 900, i / 900));
        }
        canvas.g = canvas.frame.createGraphics();
        try {
            assertTrue(canvas.width(canvas.tr("ui.accountActions.policy"), 15) < 547 - 81);
        } finally {
            canvas.g.dispose();
        }
    }

    @Test
    void longAliasesKeepSuffixesWithoutIntrudingOnPriorityOrLogin() throws IOException {
        var canvas = new StudioCanvas();
        String prefix = "实验室的数论研究工作区".repeat(4);
        var g = canvas.frame.createGraphics();
        try {
            var metrics = g.getFontMetrics(g.getFont().deriveFont(20f));
            String shortName = StudioAccounts.alias(prefix + "🔴甲", metrics);
            assertTrue(shortName.endsWith("🔴甲"));
            assertTrue(shortName.contains("…"));
            assertTrue(metrics.stringWidth(shortName) <= 158);
            assertEquals("", StudioAccounts.alias("anna＠example.org", metrics));
            assertEquals("", StudioAccounts.alias("隐藏\u202e姓名", metrics));
        } finally {
            g.dispose();
        }
        assertFalse(Arrays.equals(pixels(canvas, profile(prefix + "A", AUTHORIZED, true, false)),
                pixels(canvas, profile(prefix + "B", AUTHORIZED, true, false))));
    }

    @Test
    void detectsIndistinguishableLabelsEvenAcrossPagesAndKeepsPriorityControls() throws IOException {
        var canvas = new StudioCanvas();
        var rows = new ArrayList<>(IntStream.range(0, 5)
                .mapToObj(i -> profile("实验室 " + i, AUTHORIZED, i == 0, false)).toList());
        paint(canvas, rows, 0);
        var rename = canvas.find("account_rename_0");
        int before = canvas.frame.getRGB(rename.x() + 8, rename.y() + 8);
        rows.set(4, profile("实验室 ０", AUTHORIZED, false, false));
        var controls = paint(canvas, rows, 0);
        assertNotEquals(before, canvas.frame.getRGB(rename.x() + 8, rename.y() + 8));
        assertTrue(controls.contains("account_down_0"));
        assertFalse(controls.contains("account_select_0"));
        assertTrue(paint(canvas, rows, 1).contains("account_up_4"));
    }

    @Test
    void hiddenAndLiteralAliasesCollidingOnAnotherPageWarnInBothHeaderAndRow() throws IOException {
        var canvas = new StudioCanvas();
        var rows = new ArrayList<>(IntStream.range(0, 5)
                .mapToObj(i -> profile("研究组 " + i, null, false, false)).toList());
        rows.set(4, profile("private@example.test", AUTHORIZED, true, false));
        var unique = header(canvas, rows);
        var rename = canvas.find("account_rename_0");
        int before = canvas.frame.getRGB(rename.x() + 8, rename.y() + 8);
        rows.set(0, profile("别名已隐藏", null, false, false));
        var collision = header(canvas, rows);
        assertFalse(Arrays.equals(unique, collision));
        assertNotEquals(before, canvas.frame.getRGB(rename.x() + 8, rename.y() + 8));
        rows.set(4, profile("another@example.test", AUTHORIZED, true, false));
        assertArrayEquals(collision, header(canvas, rows));
        rows.set(0, profile("已改名", null, false, false));
        assertArrayEquals(unique, header(canvas, rows));
    }

    @Test
    void pausedRowShowsWhenTheStopWasReceivedInsteadOfTheLastLogin() throws IOException {
        var canvas = new StudioCanvas();
        var known = new Profile(UUID.randomUUID(), "实验室", Optional.of(AUTHORIZED),
                Optional.of(Instant.parse("2026-07-08T00:00:00Z")), true, true,
                Optional.of(Instant.parse("2025-05-07T08:10:00Z")));
        assertTrue(StudioAccounts.timestamp(known).startsWith("本机暂停  2025-05-"));
        assertTrue(StudioAccounts.state(known).contains("暂停"));
        assertFalse(StudioAccounts.state(known).contains("已到限"));
        assertTrue(paint(canvas, List.of(known), 0).contains("account_resume_0"));

        var legacy = new Profile(known.id(), known.alias(), known.identity(), known.lastVerifiedAt(), true, true);
        assertEquals("未记录暂停时间", StudioAccounts.timestamp(legacy));
        assertFalse(Arrays.equals(pixels(canvas, known), pixels(canvas, legacy)));
        var available = new Profile(known.id(), known.alias(), known.identity(), known.lastVerifiedAt(), true, false);
        assertTrue(StudioAccounts.timestamp(available).startsWith("上次验证  2026-07-"));
        assertFalse(paint(canvas, List.of(available), 0).contains("account_resume_0"));
    }

    @Test
    void priorityForNewTasksSkipsUnavailableRegistrationsAndNeverMovesTheStoppedPaper() {
        var first = profile("第一位", null, false, false);
        var denied = profile("未授权", new Account("private@example.test", false), false, false);
        var stopped = profile("原账号", AUTHORIZED, true, true);
        var paused = profile("已暂停", AUTHORIZED, false, true);
        var available = profile("可用", AUTHORIZED, false, false);
        var other = profile("可用二", AUTHORIZED, false, false);
        var order = List.of(first, denied, stopped, paused, available, other);
        var hint = StudioAccounts.priorityHint(order);
        assertTrue(hint.contains("新任务按顺序使用已启用账号") && hint.contains("首选第 5 位"));
        assertTrue(hint.contains("调整顺序不影响正在进行的任务"));
        assertFalse(hint.contains("example.test") || hint.contains(stopped.alias()));
        assertTrue(StudioAccounts.priorityHint(List.of(first, denied, stopped, paused)).contains("暂无可用账号"));
        assertTrue(StudioAccounts.priorityHint(List.of(first, denied, paused, available, other)).contains("首选第 4 位"));
        assertTrue(StudioAccounts.priorityHint(List.of(other, first, available, paused)).contains("首选第 1 位"));
    }

    @Test
    void priorityIsIndependentOfEarlierSelectionAndAccountsCanBeDisabledAcrossPages() throws IOException {
        var first = profile("实验室", AUTHORIZED, false, false);
        var other = profile("个人", AUTHORIZED, true, false);
        var order = List.of(first, other);
        assertEquals(1, StudioAccounts.chatPosition(order));
        assertEquals("首选", StudioAccounts.priorityLabel(first, true));
        assertEquals("顺序后备", StudioAccounts.priorityLabel(other, false));
        var canvas = new StudioCanvas();
        var actions = paint(canvas, order, 0);
        assertTrue(actions.containsAll(Set.of("account_toggle_0", "account_toggle_1")));
        assertTrue(actions.stream().noneMatch(id -> id.startsWith("account_select_")));
        var original = canvas.frame.getRGB(PANEL.x, PANEL.y, PANEL.width, PANEL.height, null, 0, PANEL.width);
        var flipped = List.of(profile("实验室", AUTHORIZED, true, false), profile("个人", AUTHORIZED, false, false));
        paint(canvas, flipped, 0);
        assertArrayEquals(original, canvas.frame.getRGB(PANEL.x, PANEL.y, PANEL.width, PANEL.height, null, 0, PANEL.width));

        var paused = profile("已暂停", AUTHORIZED, false, true);
        var unavailable = List.of(disabled(first), paused, disabled(other), disabled(paused));
        assertEquals(0, StudioAccounts.chatPosition(unavailable));
        assertEquals("已禁用", StudioAccounts.priorityLabel(unavailable.getFirst(), false));
        assertEquals("已禁用 · 已暂停", StudioAccounts.priorityLabel(unavailable.getLast(), false));
        var rows = new ArrayList<>(unavailable);
        rows.add(profile("首选", AUTHORIZED, false, false));
        rows.add(disabled(profile("临时停用", AUTHORIZED, false, false)));
        assertEquals(5, StudioAccounts.chatPosition(rows));
        var page1 = paint(canvas, rows, 0);
        assertTrue(page1.containsAll(Set.of("account_toggle_0", "account_resume_1", "account_toggle_1",
                "account_resume_3", "account_toggle_3", "account_next")));
        var page2 = paint(canvas, rows, 1);
        assertTrue(page2.containsAll(Set.of("account_toggle_4", "account_toggle_5", "account_previous")));
        assertFalse(page2.contains("account_toggle_0"));
        var enable = canvas.find("account_toggle_5");
        var disable = canvas.find("account_toggle_4");
        assertNotEquals(canvas.frame.getRGB(enable.x() + 8, enable.y() + 8),
                canvas.frame.getRGB(disable.x() + 8, disable.y() + 8));
        canvas.g = canvas.frame.createGraphics();
        try {
            for (var list : List.of(order, unavailable, rows)) {
                String line = StudioAccounts.priorityHint(list);
                assertTrue(canvas.width(line, 17) <= 844 - 81, line);
            }
        } finally {
            canvas.g.dispose();
        }
    }

    private static Profile disabled(Profile original) {
        return new Profile(original.id(), original.alias(), original.identity(), original.lastVerifiedAt(),
                original.selected(), original.usageLimited(), original.usageStoppedAt(), original.windows(), false);
    }

    @Test
    void multipleRegistrationsShowTheBrowserCheckBeforeLoginWithoutCoveringPageButtons() throws IOException {
        var canvas = new StudioCanvas();
        var rows = new ArrayList<>(IntStream.range(0, 5)
                .mapToObj(i -> profile("研究组 " + i, AUTHORIZED, i == 0, false)).toList());
        paint(canvas, rows, 1);
        int[] signedIn = canvas.frame.getRGB(81, 639, 463, 25, null, 0, 463);
        rows.set(4, profile("待登录", null, false, false));
        var controls = paint(canvas, rows, 1);
        assertTrue(controls.contains("account_login_4") && controls.contains("account_previous"));
        assertFalse(Arrays.equals(signedIn, canvas.frame.getRGB(81, 639, 463, 25, null, 0, 463)));
        canvas.g = canvas.frame.createGraphics();
        try {
            assertTrue(canvas.width(canvas.tr("ui.accountActions.checkBrowser"), 16) < canvas.find("account_previous").x() - 81);
        } finally {
            canvas.g.dispose();
        }
    }

    @Test
    void usagePauseShowsTheRightNextButtonInTheSingleDialogueLine() {
        var single = StudioAccounts.usagePauseHint(false);
        var batch = StudioAccounts.usagePauseHint(true);
        for (String hint : List.of(single, batch)) {
            assertTrue(hint.contains("用量暂停") && hint.contains("研究设置 → 账号管理") && hint.contains("核对后恢复"));
            assertFalse(hint.contains("授权"));
            assertTrue(hint.length() * 21 <= 794 - 6);
        }
        assertTrue(single.contains("本篇") && single.contains("继续研究"));
        assertTrue(batch.contains("队列") && batch.contains("「开始研究」"));
    }

    @Test
    void missingReadingAndExplicitLimitHaveDifferentNextActions() {
        var enabled = profile("实验室", AUTHORIZED, false, false);
        assertTrue(StudioAccounts.loginNote(enabled, true).contains("已登录"));
        assertEquals("暂无 Codex 窗口读数", StudioAccounts.state(enabled));
        assertEquals(StudioAccounts.state(enabled), StudioAccounts.state(profile("当前", AUTHORIZED, true, false)));
        assertFalse(StudioAccounts.state(enabled).contains("%"));
        assertTrue(StudioAccounts.state(profile("实验室", AUTHORIZED, true, true)).contains("恢复"));
        assertTrue(StudioAccounts.state(profile("实验室", AUTHORIZED, false, true)).contains("恢复"));
        assertTrue(StudioAccounts.state(profile("实验室", null, false, true)).contains("暂停"));
        assertTrue(StudioAccounts.state(profile("实验室", null, false, false)).contains("本机浏览器"));
        assertTrue(StudioAccounts.state(profile("实验室", new Account("x", false), false, false)).contains("授权"));
    }

    static Profile metered(Instant now, boolean limited) {
        var headers = HttpHeaders.of(Map.of(
                "x-codex-primary-used-percent", List.of("37"),
                "x-codex-primary-window-minutes", List.of("300"),
                "x-codex-primary-reset-at", List.of(Long.toString(now.plusSeconds(3600).getEpochSecond()))),
                (name, value) -> true);
        return new Profile(UUID.randomUUID(), "实验室", Optional.of(AUTHORIZED), Optional.of(Instant.EPOCH),
                true, limited, Optional.empty(), UsageWindows.fromHeaders(headers, now));
    }

    @Test void eachWindowUpdatesOnlyItsOwnLineAndLeavesNeighbouringControlsUntouched() throws IOException {
        var canvas = new StudioCanvas();
        var now = Instant.now();
        var first = metered(now, false);
        var last = profile("备用", null, false, false);
        var row = twoWindows(now, "15", 1);
        paint(canvas, List.of(first, row, last), 0);
        int y = canvas.find("account_toggle_1").y();
        int x = canvas.find("account_toggle_1").x();
        int[] firstLine = canvas.frame.getRGB(147, y, x - 147, 24, null, 0, x - 147);
        int[] secondLine = canvas.frame.getRGB(147, y + 24, x - 147, 24, null, 0, x - 147);
        int[] controls = canvas.frame.getRGB(x, y, 844 - x, 48, null, 0, 844 - x);
        paint(canvas, List.of(first, twoWindows(now, "90", 1), last), 0);
        assertFalse(Arrays.equals(firstLine, canvas.frame.getRGB(147, y, x - 147, 24, null, 0, x - 147)));
        assertArrayEquals(secondLine, canvas.frame.getRGB(147, y + 24, x - 147, 24, null, 0, x - 147));
        paint(canvas, List.of(first, twoWindows(now, "15", 5), last), 0);
        assertArrayEquals(firstLine, canvas.frame.getRGB(147, y, x - 147, 24, null, 0, x - 147));
        assertFalse(Arrays.equals(secondLine, canvas.frame.getRGB(147, y + 24, x - 147, 24, null, 0, x - 147)));
        assertArrayEquals(controls, canvas.frame.getRGB(x, y, 844 - x, 48, null, 0, 844 - x));
    }

    private static Profile twoWindows(Instant now, String used, int resetDays) {
        var headers = HttpHeaders.of(Map.of(
                "x-codex-primary-used-percent", List.of(used),
                "x-codex-primary-window-minutes", List.of("300"),
                "x-codex-secondary-used-percent", List.of("0"),
                "x-codex-secondary-window-minutes", List.of("10080"),
                "x-codex-secondary-reset-at", List.of(Long.toString(now.getEpochSecond() + resetDays * 86400L))),
                (key, value) -> true);
        return new Profile(UUID.randomUUID(), "第二个账号", Optional.of(AUTHORIZED), Optional.of(Instant.EPOCH),
                false, false, Optional.empty(), UsageWindows.fromHeaders(headers, now));
    }

    @Test
    void allSignedInAccountsKeepTheirOwnReadingsAndAbsolutePositionsInTheReport() {
        var now = Instant.now();
        var current = metered(now, true);
        var pending = new Profile(UUID.randomUUID(), "待授权", Optional.of(new Account("private@example.test", false)),
                Optional.empty(), false, false, Optional.empty(), twoWindows(now, "46", 1).windows());
        var hidden = profile("somebody＠example.test", AUTHORIZED, false, false);
        var rows = List.of(profile("未登录的人", null, false, false), current, pending, hidden,
                disabled(twoWindows(now, "73", 2)), profile("Bearer test-hidden-alias", AUTHORIZED, false, false));
        String report = StudioAccounts.usageReport(rows, now);
        assertFalse(report.contains("未登录的人") || report.contains("第 1 位"));
        assertTrue(report.contains("第 2 位  ·  实验室  ·  已暂停"));
        assertTrue(report.contains("第 3 位  ·  待授权"));
        assertTrue(report.contains("第 4 位  ·  别名已隐藏  ·  首选"));
        assertTrue(report.contains("第 5 位  ·  第二个账号  ·  已禁用"));
        assertTrue(report.contains("5小时余约63%") && report.contains("5小时余约54%")
                && report.contains("5小时余约27%") && report.contains("暂无 Codex 窗口读数"));
        assertTrue(report.contains("第 6 位  ·  别名已隐藏"));
        assertFalse(report.contains("example.test") || report.contains("test-hidden-alias"));
        for (var row : rows) assertFalse(report.contains(row.id().toString()));
        String stale = StudioAccounts.usageReport(rows, now.plusSeconds(300));
        assertTrue(stale.contains("已过期") && stale.contains("暂无 Codex 窗口读数"));
        assertFalse(stale.contains("%"));
    }

    @Test
    void missingWindowsShowEachLoginsRefreshStatusEvenForLongSimilarAliases() throws IOException {
        String prefix = "实验室的数论研究工作区".repeat(4);
        var waiting = profile(prefix + "🔴甲", AUTHORIZED, false, false);
        var retry = profile(prefix + "🔴乙", AUTHORIZED, false, false);
        var now = Instant.now();
        var rows = List.of(waiting, retry);
        var status = Map.of(waiting.id(), "等待刷新", retry.id(), "刷新失败，稍后重试");
        String report = StudioAccounts.usageReport(rows, now, status::get);
        assertTrue(report.contains("🔴甲  ·  首选\n等待刷新") && report.contains("🔴乙  ·  顺序后备\n刷新失败，稍后重试"));
        assertFalse(report.contains(prefix) || report.contains("服务未返回用量") || report.contains("%"));
        assertFalse(report.contains("打开时") || report.contains("重新打开"));
        assertEquals(1, report.lines().filter(line -> line.contains("模型目录不提供 ChatGPT 方案余额")).count());
        assertTrue(report.contains("「管理用量」"));
        var updated = Map.of(waiting.id(), "刷新模型中…", retry.id(), "模型已更新 · 无窗口读数");
        String reordered = StudioAccounts.usageReport(rows.reversed(), now, updated::get);
        assertTrue(reordered.contains("🔴乙  ·  首选\n模型已更新 · 无窗口读数"));
        assertTrue(reordered.contains("🔴甲  ·  顺序后备\n刷新模型中…"));
        assertFitsReportPage(reordered);
    }

    @Test
    void twoAccountsWithBothWindowsAndTheManagementHintFitOnePage() throws IOException {
        var now = Instant.now();
        var rows = List.of(twoWindows(now, "0", 1), twoWindows(now, "88", 2));
        String report = StudioAccounts.usageReport(rows, now);
        assertTrue(report.contains("5小时余约100%") && report.contains("5小时余约12%"));
        assertEquals(2, report.lines().filter(line -> line.contains("副窗口")).count());
        assertTrue(report.contains("无法提供客户端证明或代管外部令牌"));
        var language = new StudioLanguage();
        language.texts().setLanguage("en");
        String english = ReportText.display(language, () -> StudioAccounts.usageReport(rows, now));
        assertTrue(english.contains("Client attestation and external token hosting are unavailable."));
        assertFitsReportPage(report);
    }

    private static void assertFitsReportPage(String report) throws IOException {
        assertTrue(report.contains("「管理用量」"));
        assertTrue(report.lines().count() <= 16);
        var canvas = new StudioCanvas();
        canvas.g = canvas.frame.createGraphics();
        try {
            for (String line : report.lines().toList()) assertTrue(canvas.width(line, 19) <= 746, line);
        } finally {
            canvas.g.dispose();
        }
    }

    @Test
    void refreshAppliesOnlyToEligibleMissingOrExpiredWindowsInBothViews() throws IOException {
        var now = Instant.now();
        var rows = List.of(disabled(profile("甲", AUTHORIZED, false, false)),
                profile("乙", new Account("test", false), false, false),
                profile("丙", AUTHORIZED, false, true), metered(now, false));
        Function<UUID, String> unexpected = id -> fail("Account needs no refresh status");
        paint(new StudioCanvas(), rows, 0, ignored -> false, unexpected);
        String report = StudioAccounts.usageReport(rows, now, unexpected);
        assertTrue(report.contains("甲  ·  已禁用\n启用后自动刷新模型"));
        assertTrue(report.contains("乙  ·  待授权\n请先点「授权方案」"));
        assertTrue(report.contains("丙  ·  已暂停\n核对用量后再恢复"));
        assertTrue(report.contains("5小时余约63%") && report.contains("来源与接收时间    OpenAI 响应头"));
        assertFalse(report.contains("服务未返回用量"));
        String stale = StudioAccounts.usageReport(rows, now.plusSeconds(300), id -> {
            assertEquals(rows.getLast().id(), id);
            return "刷新失败，稍后重试";
        });
        assertTrue(stale.contains("刷新失败，稍后重试  ·  用量读数已过期"));
        assertFalse(stale.contains("%"));
    }

    @Test
    void refreshStatusOnlyReplacesMissingReadingsOnEnabledRowsAndLeavesTheLoginAndButtonsIntact() throws IOException {
        var canvas = new StudioCanvas();
        var missing = profile("待查询", AUTHORIZED, false, false);
        var now = Instant.now();
        var rows = List.of(twoWindows(now, "20", 1), disabled(profile("禁用", AUTHORIZED, false, false)),
                profile("暂停", AUTHORIZED, false, true), missing);
        var before = paint(canvas, rows, 0);
        int[] original = canvas.frame.getRGB(0, 0, 900, 716, null, 0, 900);
        var checked = new ArrayList<UUID>();
        assertEquals(before, paint(canvas, rows, 0, ignored -> false, id -> {
            checked.add(id);
            return "正在向服务请求最新的用量读数";
        }));
        assertEquals(List.of(missing.id()), checked);
        int[] updated = canvas.frame.getRGB(0, 0, 900, 716, null, 0, 900);
        assertFalse(Arrays.equals(original, updated));
        var line = new Rectangle(147, canvas.find("account_toggle_3").y(), 384 - 147, 25);
        for (int i = 0; i < updated.length; i++) {
            if (original[i] != updated[i]) assertTrue(line.contains(i % 900, i / 900));
        }
        var expired = twoWindows(now.minusSeconds(301), "71", 1);
        paint(canvas, List.of(expired, profile("未登录", null, false, false)), 0, ignored -> false, id -> {
            assertEquals(expired.id(), id);
            return "正在刷新用量";
        });
        int y = canvas.find("account_toggle_0").y();
        var staleNote = canvas.frame.getRGB(147, y + 24, 229, 24, null, 0, 229);
        paint(canvas, List.of(expired), 0);
        assertArrayEquals(staleNote, canvas.frame.getRGB(147, y, 229, 24, null, 0, 229));
    }

    @Test
    void onlyFreshReadingsAppearAndAStopCannotBeOverruledByAPercentage() throws IOException {
        var now = Instant.now();
        var live = metered(now, false);
        assertEquals("Codex 5小时余约63%", StudioAccounts.state(live, now));
        assertTrue(StudioAccounts.state(live, now.plusSeconds(3600)).contains("已过期"));
        assertFalse(StudioAccounts.state(live, now.minusSeconds(1)).contains("%"));
        var stopped = metered(now, true);
        assertTrue(StudioAccounts.state(stopped, now).contains("暂停"));
        assertFalse(StudioAccounts.state(stopped, now).contains("%"));
        var signedOut = new Profile(live.id(), live.alias(), Optional.empty(), live.lastVerifiedAt(),
                false, false, Optional.empty(), live.windows());
        assertFalse(StudioAccounts.state(signedOut, now).contains("%"));
        assertFalse(StudioAccounts.usageReport(signedOut, now).contains("%"));
        assertFalse(StudioAccounts.usageReport(live, now.plusSeconds(300)).contains("%"));
        assertTrue(StudioAccounts.usageReport(live, now.plusSeconds(300)).contains("已过期"));

        var canvas = new StudioCanvas();
        var plain = profile("实验室", AUTHORIZED, true, false);
        paint(canvas, List.of(plain), 0);
        int[] initial = canvas.frame.getRGB(147, 251, 237, 28, null, 0, 237);
        int[] buttons = canvas.frame.getRGB(384, 252, 460, 55, null, 0, 460);
        assertTrue(paint(canvas, List.of(live), 0).contains("account_limits"));
        assertFalse(Arrays.equals(initial, canvas.frame.getRGB(147, 251, 237, 28, null, 0, 237)));
        assertArrayEquals(buttons, canvas.frame.getRGB(384, 252, 460, 55, null, 0, 460));
        assertFalse(Arrays.equals(pixels(canvas, plain), pixels(canvas, metered(now.minusSeconds(3601), false))));
        assertTrue(paint(canvas, List.of(stopped), 0).containsAll(Set.of("account_limits", "account_resume_0")));
    }

    @Test void combinedUsageKeepsTheLoginNoteAndCodexWindowsClearEvenWhenTotalsNeedTheReport()
            throws IOException {
        var now = Instant.now();
        var rows = List.of(profile("甲", AUTHORIZED, false, false), twoWindows(now, "20", 1));
        var canvas = new StudioCanvas();
        var controls = paint(canvas, rows, 0);
        int[] before = canvas.frame.getRGB(0, 0, 900, 612, null, 0, 900);
        var usage = new StudioChatUsage();
        for (var row : rows) {
            usage.completed(row, rows, 8, 4);
            usage.drawCompleted(row, () -> rows, Long.MAX_VALUE, -1);
        }
        assertEquals(controls, paint(canvas, rows, 0, ignored -> false, ignored -> "", usage));
        var changes = List.of(new Rectangle(655, StudioAccounts.TOP, 181, 34),
                new Rectangle(384, StudioAccounts.TOP + StudioAccounts.STEP + 34, 100, 50));
        var after = canvas.frame.getRGB(0, 0, 900, 612, null, 0, 900);
        var touched = new HashSet<Rectangle>();
        for (int i = 0; i < before.length; i++) {
            if (before[i] == after[i]) continue;
            int x = i % 900, y = i / 900;
            touched.add(changes.stream().filter(rect -> rect.contains(x, y)).findFirst().orElseThrow());
        }
        assertEquals(Set.copyOf(changes), touched);
        var report = StudioAccounts.usageReport(rows, now, ignored -> "", null, usage);
        assertTrue(report.contains("当前登录的聊天和抽卡用量"));
        assertTrue(report.contains("只计服务已报数量") && report.contains("不能据此推算订阅余额"));
        assertEquals(2, report.lines().filter(line -> line.contains("输入 token  8  ·  输出 token  4")).count());
        assertEquals(2, report.lines().filter(line -> line.contains("输入 token  " + Long.MAX_VALUE
                + "  ·  输出 token  1 次未知")).count());
    }

    @Test void settingsShowTheFirstEligibleAliasAndNeverUseTheBrowserLabel() throws IOException {
        var c = new StudioCanvas();
        var g = c.frame.createGraphics();
        try {
            var metrics = g.getFontMetrics(g.getFont().deriveFont(19f));
            var none = profile("备用", null, false, false);
            var saved = profile("实验室", AUTHORIZED, false, false);
            var current = profile("个人", AUTHORIZED, true, false);
            var restricted = profile("暂停", AUTHORIZED, true, true);
            assertTrue(StudioAccounts.settingsStatus(List.of(), metrics).contains("点「登录」"));
            assertTrue(StudioAccounts.settingsStatus(List.of(none), metrics).contains("尚未登录"));
            assertTrue(StudioAccounts.settingsStatus(List.of(none, saved), metrics).contains("第 2 位"));
            var line = StudioAccounts.settingsStatus(List.of(saved, current), metrics);
            assertTrue(line.contains("新任务首选") && line.contains("实验室") && line.contains("第 1 位"));
            assertFalse(line.contains("个人") || line.contains(AUTHORIZED.label()));
            assertTrue(StudioAccounts.settingsStatus(List.of(disabled(saved), current), metrics).contains("第 2 位"));
            assertTrue(StudioAccounts.settingsStatus(List.of(disabled(saved)), metrics).contains("均已禁用"));
            assertTrue(StudioAccounts.settingsStatus(List.of(restricted), metrics).contains("用量暂停"));
            var hidden = StudioAccounts.settingsStatus(List.of(profile(AUTHORIZED.label(), AUTHORIZED, true, false)), metrics);
            assertFalse(hidden.contains("@"));
            assertTrue(hidden.contains("别名已隐藏"));
        } finally {
            g.dispose();
        }
    }

    private static Profile profile(String alias, Account account, boolean active, boolean limited) {
        return new Profile(UUID.randomUUID(), alias, Optional.ofNullable(account),
                account == null ? Optional.empty() : Optional.of(Instant.EPOCH), active, limited);
    }

    private static int[] pixels(StudioCanvas canvas, Profile profile) {
        paint(canvas, List.of(profile), 0);
        return canvas.frame.getRGB(PANEL.x, PANEL.y, PANEL.width, PANEL.height, null, 0, PANEL.width);
    }

    private static Set<String> paint(StudioCanvas canvas, List<Profile> rows, int page) {
        return paint(canvas, rows, page, ignored -> false);
    }

    private static Set<String> paint(StudioCanvas canvas, List<Profile> rows, int page, Predicate<UUID> remembered) {
        return paint(canvas, rows, page, remembered, ignored -> "");
    }

    private static Set<String> paint(StudioCanvas canvas, List<Profile> rows, int page, Predicate<UUID> remembered,
                                     Function<UUID, String> refreshStatus) {
        return paint(canvas, rows, page, remembered, refreshStatus, null);
    }

    private static Set<String> paint(StudioCanvas canvas, List<Profile> rows, int page, Predicate<UUID> remembered,
                                     Function<UUID, String> refreshStatus, StudioChatUsage usage) {
        canvas.controls.clear();
        canvas.g = canvas.frame.createGraphics();
        try {
            canvas.g.setColor(new Color(0xFFFBEC));
            canvas.g.fill(PANEL);
            StudioAccounts.paint(canvas, rows, page, remembered, refreshStatus, false, usage);
        } finally {
            canvas.g.dispose();
        }
        var seen = new HashSet<String>();
        var bounds = new ArrayList<Rectangle>();
        for (var control : canvas.controls) {
            assertTrue(control.nativeOnly());
            assertTrue(seen.add(control.id()));
            var rect = new Rectangle(control.x(), control.y(), control.w(), control.h());
            assertTrue(PANEL.contains(rect));
            assertTrue(bounds.stream().noneMatch(rect::intersects));
            bounds.add(rect);
            assertEquals(control.id(), canvas.hit(rect.x + rect.width / 2, rect.y + rect.height / 2));
        }
        return seen;
    }
}
