package com.xenoamess.cyan_potion.laevateinn;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.awt.datatransfer.Clipboard;
import java.awt.datatransfer.ClipboardOwner;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.StringSelection;
import java.awt.datatransfer.Transferable;
import java.io.IOException;
import java.nio.file.Path;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.glfw.GLFW.*;

final class StudioChatInputTest {
    private static final int CTRL = GLFW_MOD_CONTROL, SHIFT = GLFW_MOD_SHIFT;
    private static final int X = 192, Y = 640;
    private final Clipboard clipboard = new Clipboard("isolated");
    private final StudioChatInput input = new StudioChatInput(clipboard);

    @Test void charactersAndNativeSubmitShortcutsAreSeparate() {
        assertFalse(input.key(GLFW_KEY_ESCAPE, 0));
        assertFalse(input.key(GLFW_KEY_ENTER, 0));
        assertFalse(input.key(GLFW_KEY_KP_ENTER, 0));
        assertFalse(input.key(GLFW_KEY_A, 0));
        assertFalse(input.key(GLFW_KEY_V, CTRL | GLFW_MOD_ALT));
        assertFalse(input.key(GLFW_KEY_TAB, 0));
        for (int invalid : new int[]{-1, 0x110000, 0xd800, 0xdc00, '\n', '\r', '\t', 0}) input.type(invalid);
        input.type('博');
        assertTrue(input.key(GLFW_KEY_ENTER, SHIFT));
        input.type(0x1d6c2);
        assertTrue(input.key(GLFW_KEY_KP_ENTER, SHIFT));
        assertEquals("博\n𝛂\n", input.text());
        input.key(GLFW_KEY_LEFT, 0);
        input.key(GLFW_KEY_BACKSPACE, 0);
        assertEquals("博\n\n", input.text());
        input.key(GLFW_KEY_Z, CTRL);
        input.key(GLFW_KEY_LEFT, 0);
        input.key(GLFW_KEY_DELETE, 0);
        assertEquals("博\n\n", input.text());
    }

    @Test void localClipboardAndHistoryRespectSelectionIncludingReversedRanges() throws Exception {
        input.replace("a😀b");
        input.key(GLFW_KEY_LEFT, 0);
        input.key(GLFW_KEY_LEFT, SHIFT);
        assertTrue(input.key(GLFW_KEY_C, CTRL));
        assertEquals("😀", clipboard.getData(DataFlavor.stringFlavor));
        assertTrue(input.key(GLFW_KEY_X, CTRL));
        assertEquals("ab", input.text());
        assertTrue(input.key(GLFW_KEY_V, CTRL));
        assertEquals("a😀b", input.text());
        input.key(GLFW_KEY_Z, CTRL);
        assertEquals("ab", input.text());
        input.key(GLFW_KEY_Y, CTRL);
        assertEquals("a😀b", input.text());
        input.key(GLFW_KEY_A, CTRL);
        clipboard.setContents(new StringSelection("数\r\n学\rA\tB\0\uD800x\uDC00"), null);
        input.key(GLFW_KEY_V, CTRL);
        assertEquals("数\n学\nA Bx", input.text());
        input.key(GLFW_KEY_Z, CTRL);
        input.type('新');
        assertEquals("新", input.text(), "Undo restores the selection too");
        input.key(GLFW_KEY_Y, CTRL);
        assertEquals("新", input.text());
        input.replace("");
        input.key(GLFW_KEY_Z, CTRL);
        assertEquals("", input.text());
    }

    @Test void failedCutDoesNotLoseDraft() {
        var unavailable = new StudioChatInput(new Clipboard("busy") {
            @Override public void setContents(Transferable contents, ClipboardOwner owner) {
                throw new IllegalStateException("busy");
            }
        });
        unavailable.replace("draft");
        unavailable.key(GLFW_KEY_A, CTRL);
        unavailable.key(GLFW_KEY_X, CTRL);
        unavailable.key(GLFW_KEY_V, CTRL);
        assertEquals("draft", unavailable.text());
        unavailable.type('a');
        assertEquals("a", unavailable.text());
    }

    @Test void oneImeCommitCrossesTheOldBoundaryAndDoesNotInterpretControls() {
        String before = "字".repeat(4093);
        String committed = "甲𠀀乙丙".repeat(10_000);
        input.replace(before);
        for (String invalid : new String[]{"\n", "\r", "\t", "\ud800", "\u001b"}) input.type(invalid);
        assertEquals(before, input.text());
        input.type(committed);
        assertEquals(before + committed, input.text());
        assertFalse(input.overflowed());
        input.key(GLFW_KEY_Z, CTRL);
        assertEquals(before, input.text());
        input.key(GLFW_KEY_Y, CTRL);
        assertEquals(before + committed, input.text());
    }

    @Test void replacingAndPastingLongDraftsPreservesBothEndsAndUndo() {
        String full = "😀".repeat(40_000);
        String proof = "博𝛂" + "x".repeat(100_000) + "证毕";
        input.replace(full);
        input.type('x');
        assertEquals(full + "x", input.text());
        input.key(GLFW_KEY_LEFT, SHIFT);
        input.key(GLFW_KEY_LEFT, SHIFT);
        clipboard.setContents(new StringSelection(proof), null);
        input.key(GLFW_KEY_V, CTRL);
        assertEquals("😀".repeat(39_999) + proof, input.text());
        input.key(GLFW_KEY_Z, CTRL);
        assertEquals(full + "x", input.text());
        input.key(GLFW_KEY_Y, CTRL);
        assertEquals("😀".repeat(39_999) + proof, input.text());
        input.key(GLFW_KEY_A, CTRL);
        input.type('稿');
        assertEquals("稿", input.text());
    }

    @Test void explicitFormLimitStillRejectsTheEntireExcessEditAndCountsCodePoints() {
        assertThrows(IllegalArgumentException.class, () -> new StudioChatInput(clipboard, 0));
        var form = new StudioChatInput(clipboard, 3);
        form.type("甲𠀀乙");
        form.key(GLFW_KEY_LEFT, SHIFT);
        clipboard.setContents(new StringSelection("丙丁"), null);
        form.key(GLFW_KEY_V, CTRL);
        assertTrue(form.overflowed());
        assertEquals("甲𠀀乙", form.text());
        form.type("𝛂");
        assertFalse(form.overflowed());
        assertEquals("甲𠀀𝛂", form.text());
        form.key(GLFW_KEY_Z, CTRL);
        assertEquals("甲𠀀乙", form.text());
    }

    @Test void multilineProofCanBeEditedAtTheTailAndAcrossOldRows() throws IOException {
        var canvas = new StudioCanvas();
        String lemma = "由此可得 𝛂 ≥ 0。";
        String lines = (lemma + "\n").repeat(100_000);
        clipboard.setContents(new StringSelection((lemma + "\r\n").repeat(100_000) + "证毕"), null);
        input.key(GLFW_KEY_V, CTRL);
        paint(canvas, 675, true, true);
        assertEquals(lines + "证毕", input.text());
        assertEquals(100_001, input.rows());
        assertEquals(99_999, input.firstRow());
        input.key(GLFW_KEY_ENTER, SHIFT);
        input.type("补充");
        input.type(0x1d6c2);
        paint(canvas, 675, true, true);
        assertEquals(100_002, input.rows());
        assertEquals(lines + "证毕\n补充𝛂", input.text());
        input.key(GLFW_KEY_HOME, 0);
        input.key(GLFW_KEY_BACKSPACE, 0);
        paint(canvas, 675, true, true);
        assertEquals(100_001, input.rows());
        assertEquals(lines + "证毕补充𝛂", input.text());
        input.key(GLFW_KEY_Z, CTRL);
        assertTrue(input.jump(10_001));
        input.key(GLFW_KEY_END, SHIFT);
        input.type("新引理");
        paint(canvas, 675, true, true);
        assertEquals(10_001, input.lineNumber());
        assertEquals(100_002, input.lineCount());
        assertEquals("新引理", input.text().lines().skip(10_000).findFirst().orElseThrow());
        assertTrue(input.text().endsWith("证毕\n补充𝛂"));
    }

    @Test void verticalNavigationKeepsHorizontalPositionAcrossBlankAndShortLines() {
        input.replace("ABC\n\nABC");
        input.key(GLFW_KEY_LEFT, 0);
        input.key(GLFW_KEY_UP, SHIFT);
        input.key(GLFW_KEY_UP, SHIFT);
        input.type('!');
        assertEquals("AB!C", input.text());
        input.replace("first\r\nsecond\n");
        input.key(GLFW_KEY_UP, 0);
        input.key(GLFW_KEY_END, SHIFT);
        input.type('2');
        assertEquals("first\n2\n", input.text());
        input.key(GLFW_KEY_HOME, CTRL | SHIFT);
        input.key(GLFW_KEY_DELETE, 0);
        assertEquals("\n", input.text());
    }

    private void paint(StudioCanvas canvas, int width, boolean focused, boolean blink) {
        canvas.g = canvas.frame.createGraphics();
        try {
            input.paint(canvas, X, Y, width, 70, focused, blink);
        } finally {
            canvas.g.dispose();
        }
    }

    @Test void absoluteClicksUseVisibleRowsAfterScrollingAndResizing() throws IOException {
        var c = new StudioCanvas();
        input.replace("one\ntwo\nthree\nfour");
        paint(c, 675, true, true);
        input.click(X, Y + 10);
        input.type('!');
        assertEquals("one\ntwo\n!three\nfour", input.text());
        input.key(GLFW_KEY_HOME, CTRL);
        paint(c, 675, true, true);
        input.click(X + 674, Y + 41);
        input.click(X - 1, Y + 9);
        input.type('?');
        assertEquals("one\ntwo?\n!three\nfour", input.text());
        input.replace("😀😀😀😀");
        input.key(GLFW_KEY_HOME, CTRL);
        paint(c, 4, true, true);
        input.click(X, Y + 40);
        input.type('A');
        assertEquals("😀A😀😀😀", input.text());
        paint(c, 675, true, true);
        input.click(X, Y + 12);
        input.type('B');
        assertEquals("B😀A😀😀😀", input.text());
    }

    @Test void clickingInsideComposerPaddingClearsTheOldSelection(@TempDir Path home) throws IOException {
        try (var room = new ResearchSession(home, home.resolve("profile"), false)) {
            room.chat.open(room);
            room.chatCodePoint('甲');
            room.chatCodePoint('乙');
            assertInsertion(room, 80, 725, "丙甲乙");
            assertInsertion(room, 87, 706, "丙甲乙");
            assertInsertion(room, 685, 725, "甲乙丙");
            assertInsertion(room, 95, 804, "甲乙丙");
        }
    }

    private static void assertInsertion(ResearchSession room, int x, int y, String expected) {
        room.chatKey(GLFW_KEY_A, CTRL);
        var click = JSON.createObjectNode().put("x", x).put("y", y);
        assertTrue(room.input("ui_click", click).path("ok").asBoolean());
        room.chatCodePoint('丙');
        assertEquals(expected, room.chat.dialogue.draft(), click::toString);
        room.chatKey(GLFW_KEY_Z, CTRL);
        assertEquals("甲乙", room.chat.input.text());
    }

    private int measuredWidth(StudioCanvas c, String sample) {
        var graphics = c.frame.createGraphics();
        try {
            var font = new java.awt.Font(java.awt.Font.DIALOG, java.awt.Font.PLAIN, 20);
            return 2 + sample.codePoints().map(graphics.getFontMetrics(font)::charWidth).sum();
        } finally {
            graphics.dispose();
        }
    }

    @Test void closingPunctuationMovesWithItsWordAndDeletingItReflowsThePreviousRow() throws Exception {
        var c = new StudioCanvas();
        int width = measuredWidth(c, "预印本已准备好");
        input.replace("预印本已准备好。");
        input.start();
        paint(c, width, true, true);
        input.key(GLFW_KEY_END, SHIFT);
        input.key(GLFW_KEY_C, CTRL);
        assertEquals("预印本已准备", clipboard.getData(DataFlavor.stringFlavor));
        input.key(GLFW_KEY_END, CTRL);
        input.key(GLFW_KEY_BACKSPACE, 0);
        paint(c, width, true, true);
        assertEquals(1, input.rows());
        input.key(GLFW_KEY_Z, CTRL);
        paint(c, width, true, true);
        assertEquals(2, input.rows());
        assertEquals("预印本已准备好。", input.text());
    }

    @Test void shortEnglishWordsWrapAsAUnitWithoutAddingLineBreaksToTheDraft() throws Exception {
        var c = new StudioCanvas();
        input.replace("导出 Codex");
        input.start();
        paint(c, measuredWidth(c, "导出 Cod"), true, true);
        input.key(GLFW_KEY_END, SHIFT);
        input.key(GLFW_KEY_C, CTRL);
        assertEquals("导出 ", clipboard.getData(DataFlavor.stringFlavor));
        assertEquals("导出 Codex", input.text());
        assertEquals(2, input.rows());
    }

    @Test void visualEndAndHomeStayOnTheSelectedWrappedLine() throws IOException {
        var c = new StudioCanvas();
        input.replace("0123456789".repeat(6));
        input.key(GLFW_KEY_HOME, CTRL);
        paint(c, 80, true, true);
        input.key(GLFW_KEY_END, 0);
        input.key(GLFW_KEY_HOME, SHIFT);
        input.type('x');
        assertTrue(input.text().startsWith("x"));
        assertTrue(input.text().length() < 60 && input.text().length() > 45);
        input.replace("😀".repeat(4096));
        paint(c, 675, true, true);
        input.key(GLFW_KEY_UP, SHIFT);
        input.key(GLFW_KEY_DELETE, 0);
        assertTrue(input.text().length() < 8192);
        assertTrue(input.text().codePoints().allMatch(cp -> cp == 0x1f600));
    }

    @Test void textCaretAndSelectionRespectCanvasClipAndFocus() throws IOException {
        var c = new StudioCanvas();
        paint(c, 64, false, true);
        assertEquals(0, c.frame.getRGB(X, Y + 10));
        paint(c, 64, true, false);
        assertEquals(0, c.frame.getRGB(X, Y + 10));
        paint(c, 64, true, true);
        assertNotEquals(0, c.frame.getRGB(X, Y + 10));
        input.replace("a\n\nABCDEFGHIJK");
        input.key(GLFW_KEY_A, CTRL);
        paint(c, 64, true, false);
        assertNotEquals(0, c.frame.getRGB(X + 5, Y + 14));
        assertEquals(0, c.frame.getRGB(X - 1, Y + 10));
        assertEquals(0, c.frame.getRGB(X + 64, Y + 10));
        assertEquals(0, c.frame.getRGB(X + 5, Y + 70));
        input.replace("\n".repeat(4096));
        input.key(GLFW_KEY_A, CTRL);
        paint(c, 64, true, true);
    }
}
