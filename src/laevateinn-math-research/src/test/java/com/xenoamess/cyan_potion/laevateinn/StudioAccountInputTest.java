package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.base.GameManager;
import com.xenoamess.cyan_potion.base.GameWindow;
import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.glfw.GLFW.*;

/** Real engine input processing without a native window, OS clipboard or account service. */
final class StudioAccountInputTest {
    private final GameManager manager = new GameManager();
    private final List<String> saved = new ArrayList<>();
    private String clipboard = "";
    private final StudioAccountInput input = new StudioAccountInput(() -> clipboard);

    @BeforeEach void bind() { input.bind(new GameWindow(manager)); }
    @AfterEach void close() { manager.close(); }

    private String save(String value) {
        saved.add(value);
        return "";
    }

    @Test void blankHiddenDuplicateAndPrivateNamesKeepTheDraftOpen(@TempDir Path home) throws IOException {
        var accounts = SyntheticAccounts.open(home);
        accounts.add("Lab");
        input.open("", value -> {
            accounts.add(value);
            return "";
        });
        for (String invalid : List.of("", " 　", "\u00a0", "昵称＠旧", "secret@example.test",
                "password=example", "  Ｌａｂ  ")) {
            input.key(GLFW_KEY_A, GLFW_MOD_CONTROL);
            input.type(invalid);
            input.key(GLFW_KEY_ENTER, 0);
            assertTrue(input.active());
            assertEquals(invalid, input.text());
            assertEquals(1, accounts.profiles().size());
        }
        input.key(GLFW_KEY_A, GLFW_MOD_CONTROL);
        input.type("　实验室　");
        input.key(GLFW_KEY_KP_ENTER, GLFW_MOD_NUM_LOCK);
        assertFalse(input.active());
        assertEquals("实验室", accounts.profiles().getLast().alias());
        assertTrue(accounts.profiles().stream().allMatch(p -> p.identity().isEmpty() && !p.selected()));
    }

    @Test void oneImeCommitReplacesTheSelectionAndUndoRestoresIt() {
        input.open("原名", this::save);
        input.type("张𠀀甲");
        assertEquals("张𠀀甲", input.text());
        input.key(GLFW_KEY_Z, GLFW_MOD_CONTROL);
        assertEquals("原名", input.text());
        input.key(GLFW_KEY_Y, GLFW_MOD_CONTROL);
        input.key(GLFW_KEY_LEFT, 0);
        input.key(GLFW_KEY_LEFT, GLFW_MOD_SHIFT);
        input.type("新");
        assertEquals("张新甲", input.text());
        input.key(GLFW_KEY_Z, GLFW_MOD_CONTROL);
        input.key(GLFW_KEY_BACKSPACE, 0);
        assertEquals("张甲", input.text());
        input.key(GLFW_KEY_HOME, 0);
        input.key(GLFW_KEY_DELETE, 0);
        input.key(GLFW_KEY_ENTER, GLFW_MOD_SHIFT);
        assertEquals("甲", input.text());
        assertTrue(saved.isEmpty());
        input.key(GLFW_KEY_ENTER, 0);
        input.key(GLFW_KEY_ENTER, 0);
        assertEquals(List.of("甲"), saved);
    }

    @Test void pasteNeverJoinsLinesOrConsumesASelectionOnInvalidText() {
        input.open("本机", this::save);
        for (String bad : List.of("", "上\r\n下", "上\u2028下", "上\u2029下", "上\t下", "\ud800", "字\u200b")) {
            clipboard = bad;
            input.key(GLFW_KEY_V, GLFW_MOD_CONTROL);
            assertEquals("本机", input.text());
        }
        clipboard = "备用";
        input.key(GLFW_KEY_V, GLFW_MOD_CONTROL | GLFW_MOD_ALT);
        assertEquals("本机", input.text());
        input.key(GLFW_KEY_V, GLFW_MOD_CONTROL | GLFW_MOD_CAPS_LOCK);
        assertEquals("备用", input.text());
        input.key(GLFW_KEY_Z, GLFW_MOD_CONTROL);
        input.type("新别名");
        assertEquals("新别名", input.text());
    }

    @Test void oversizedPasteCannotTruncateAnExistingSuffix() {
        String full = "甲" + "𠀀".repeat(4094) + "乙";
        input.open(full, this::save);
        input.key(GLFW_KEY_END, 0);
        input.key(GLFW_KEY_LEFT, 0);
        input.key(GLFW_KEY_LEFT, GLFW_MOD_SHIFT);
        clipboard = "x".repeat(100_000);
        input.key(GLFW_KEY_V, GLFW_MOD_CONTROL);
        assertEquals(full, input.text());
        input.type("新");
        assertEquals("甲" + "𠀀".repeat(4093) + "新乙", input.text());
        input.key(GLFW_KEY_ESCAPE, 0);
        input.open(full + "丙", this::save);
        assertEquals("", input.text());
        input.type("短名");
        input.key(GLFW_KEY_ENTER, 0);
        assertEquals(List.of("短名"), saved);
    }

    @Test void cancelAndLogoutUseDifferentScopesAndClearPrivateHistory() {
        input.open("旧邮箱＠example.test", this::save);
        assertEquals("", input.text());
        int previous = input.scope();
        assertTrue(previous < 0);
        input.type("新名称");
        input.key(GLFW_KEY_ESCAPE, 0);
        assertEquals(0, input.scope());
        assertEquals("", input.text());
        input.type("迟到的文字");
        input.openLogout("退出第 1 位账号", value -> value.equals("退出") ? save(value) : "请核对");
        assertNotEquals(previous, input.scope());
        input.key(GLFW_KEY_Z, GLFW_MOD_CONTROL);
        assertEquals("", input.text());
        clipboard = "退\n出";
        input.key(GLFW_KEY_V, GLFW_MOD_CONTROL);
        input.key(GLFW_KEY_ENTER, 0);
        assertTrue(saved.isEmpty());
        assertTrue(input.active());
        input.type("退出");
        input.press("account_alias_save", 740, 640);
        assertEquals(List.of("退出"), saved);
        assertFalse(input.active());
    }

    @Test void onlyTheFieldAndLocalButtonsReceiveClicksAndDraggingMovesTheSelection() throws IOException {
        var canvas = new StudioCanvas();
        canvas.area("account_add", 0, 0, 10, 10, true);
        input.open("实验室𠀀", this::save);
        paint(canvas);
        assertEquals(3, canvas.controls.size());
        assertTrue(canvas.controls.stream().allMatch(StudioCanvas.Control::nativeOnly));
        assertNull(canvas.find("account_add"));
        var field = canvas.find("account_alias_input");
        int left = field.x(), right = left + field.w() - 1, y = field.y() + field.h() / 2;
        input.press(canvas.hit(right, y), right, y);
        assertTrue(input.drag(left, y));
        input.cancelDrag();
        assertFalse(input.drag(right, y));
        input.type("甲");
        assertEquals("甲", input.text());
        input.type("乙".repeat(100));
        paint(canvas);
        input.press(canvas.hit(right, y), right, y);
        input.type("丙");
        assertTrue(input.text().endsWith("乙丙"));
        input.key(GLFW_KEY_HOME, 0);
        paint(canvas);
        input.press(canvas.hit(left, y), left, y);
        input.type("丁");
        assertTrue(input.text().startsWith("丁甲"));
        var cancel = canvas.find("account_alias_cancel");
        input.press(canvas.hit(cancel.x(), cancel.y()), cancel.x(), cancel.y());
        assertFalse(input.active());
        assertTrue(saved.isEmpty());
    }

    private void paint(StudioCanvas canvas) {
        canvas.g = canvas.frame.createGraphics();
        try { input.paint(canvas); }
        finally { canvas.g.dispose(); }
    }
}
