package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.accounts.ChatGptAccounts.Profile;
import com.xenoamess.cyan_potion.laevateinn.auth.ChatGptAuth.Account;
import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.awt.Rectangle;
import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

class StudioAccountsTest {
    private static final Rectangle PANEL = new Rectangle(58, 115, 807, 598);
    private static final Account AUTHORIZED = new Account("private@example.test", true);

    @Test
    void emptyPickerOffersNativeSetupAndUsageControls() throws IOException {
        var canvas = new StudioCanvas();
        assertEquals(1, StudioAccounts.pageCount(0));
        assertEquals(Set.of("account_add", "account_usage"), paint(canvas, List.of(), 0));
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
                "account_select_2", "account_logout_2", "account_resume_3", "account_logout_3")));
        for (int i = 0; i < rows.size(); i++) {
            assertTrue(controls.contains("account_rename_" + i));
            assertEquals(i > 0, controls.contains("account_up_" + i));
            assertEquals(i < rows.size() - 1, controls.contains("account_down_" + i));
            assertEquals(i == 2, controls.contains("account_select_" + i));
            assertEquals(i == 3, controls.contains("account_resume_" + i));
        }
        assertFalse(controls.contains("account_logout_0"));
        assertFalse(controls.contains("account_login_2"));
        assertFalse(controls.contains("account_next"));
        var active = paint(canvas, List.of(profile("当前", AUTHORIZED, true, false)), 0);
        assertEquals(Set.of("account_add", "account_usage", "account_logout_0", "account_rename_0"), active);
    }

    @Test
    void clampsStalePagesAndReturnsAbsoluteDropTargetsOnlyInsideRows() throws IOException {
        var canvas = new StudioCanvas();
        var rows = IntStream.range(0, 9).mapToObj(i -> profile("研究组 " + i, AUTHORIZED, false, false)).toList();
        assertEquals(3, StudioAccounts.pageCount(rows.size()));
        var first = paint(canvas, rows, Integer.MIN_VALUE);
        assertTrue(first.contains("account_next"));
        assertFalse(first.contains("account_previous"));
        var middle = paint(canvas, rows, 1);
        assertTrue(middle.containsAll(List.of("account_previous", "account_next", "account_up_4", "account_down_7")));
        for (int i = 4; i <= 7; i++) {
            var grip = canvas.find("account_drag_" + i);
            assertEquals(i, StudioAccounts.dropIndex(grip.x() + 6, grip.y() + 10, rows.size(), 1));
        }
        var last = paint(canvas, rows, Integer.MAX_VALUE);
        assertTrue(last.containsAll(List.of("account_previous", "account_up_8", "account_select_8")));
        assertFalse(last.contains("account_down_8"));
        assertFalse(last.contains("account_next"));
        assertEquals(8, StudioAccounts.dropIndex(500, 250, 9, Integer.MAX_VALUE));
        assertEquals(-1, StudioAccounts.dropIndex(500, 350, 9, 2));
        assertEquals(-1, StudioAccounts.dropIndex(500, 309, 9, 1));
        assertEquals(-1, StudioAccounts.dropIndex(31, 250, 9, 1));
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

    private static Profile profile(String alias, Account account, boolean active, boolean limited) {
        return new Profile(UUID.randomUUID(), alias, Optional.ofNullable(account),
                account == null ? Optional.empty() : Optional.of(Instant.EPOCH), active, limited);
    }

    private static int[] pixels(StudioCanvas canvas, Profile profile) {
        paint(canvas, List.of(profile), 0);
        return canvas.frame.getRGB(PANEL.x, PANEL.y, PANEL.width, PANEL.height, null, 0, PANEL.width);
    }

    private static Set<String> paint(StudioCanvas canvas, List<Profile> rows, int page) {
        canvas.controls.clear();
        canvas.g = canvas.frame.createGraphics();
        try {
            canvas.g.setColor(new Color(0xFFFBEC));
            canvas.g.fill(PANEL);
            StudioAccounts.paint(canvas, rows, page);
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
