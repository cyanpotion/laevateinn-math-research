package com.xenoamess.cyan_potion.laevateinn;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.awt.datatransfer.Clipboard;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.StringSelection;
import java.io.IOException;

import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.glfw.GLFW.*;

final class StudioLongInputTest {
    private static final int CTRL = GLFW_MOD_CONTROL;
    private final Clipboard clipboard = new Clipboard("isolated");
    private final StudioChatInput input = new StudioChatInput(clipboard, 5_000_000);

    @Test void oversizedEditsAreAtomicAndDoNotDiscardTheSelectionOrHistory() throws Exception {
        var field = new StudioChatInput(clipboard, 5);
        field.replace("📝abc");
        field.type('d');
        field.select(2, 5);
        clipboard.setContents(new StringSelection("数𝛂学x"), null);
        field.key(GLFW_KEY_V, CTRL);
        assertTrue(field.overflowed());
        assertEquals("📝abcd", field.text());
        field.key(GLFW_KEY_C, CTRL);
        assertEquals("abc", clipboard.getData(DataFlavor.stringFlavor));
        field.type("数𝛂学");
        assertEquals("📝数𝛂学d", field.text());
        assertFalse(field.overflowed());
        field.key(GLFW_KEY_Z, CTRL);
        assertEquals("📝abcd", field.text());
        field.key(GLFW_KEY_Z, CTRL);
        assertEquals("📝abc", field.text());
        assertFalse(field.canUndo());
        assertTrue(field.canRedo());
        field.key(GLFW_KEY_Y, CTRL);
        field.key(GLFW_KEY_Y, CTRL);
        assertEquals("📝数𝛂学d", field.text());
        field.replace("a\tb\r\nc");
        assertTrue(field.overflowed());
        assertEquals("a\tb\r\nc", field.text());
        assertFalse(field.canUndo());
        assertFalse(field.canRedo());
        field.key(GLFW_KEY_BACKSPACE, 0);
        assertFalse(field.overflowed());
    }

    @Test void jumpingUsesSourceLinesIncludingBlankAndTrailingLines() throws IOException {
        String header = "Title\tDraft\r\n";
        input.replace(header + "long ".repeat(100) + "\r\n\rLast\n");
        input.start();
        paint(new StudioCanvas(), 160);
        assertTrue(input.rows() > input.lineCount());
        assertEquals(5, input.lineCount());
        assertEquals(1, input.lineNumber());
        assertTrue(input.jump(4));
        assertFalse(input.jump(0));
        assertFalse(input.jump(6));
        assertEquals(4, input.lineNumber());
        input.key(GLFW_KEY_TAB, 0);
        input.key(GLFW_KEY_ENTER, 0);
        assertTrue(input.text().startsWith(header));
        assertTrue(input.text().endsWith("\r\n\r\t\nLast\n"));
        assertEquals(5, input.lineNumber());
        assertEquals(6, input.lineCount());
        assertTrue(input.jump(2));
        input.key(GLFW_KEY_BACKSPACE, 0);
        assertTrue(input.text().startsWith("Title\tDraftlong "));
        input.key(GLFW_KEY_Z, CTRL);
        assertEquals(2, input.lineNumber());
        assertTrue(input.jump(6));
        input.type("End");
        assertTrue(input.text().endsWith("Last\nEnd"));
    }

    @Test void nativePasteNormalizesWindowsLinesButKeepsTabsAndInvalidInputForValidation() throws IOException {
        clipboard.setContents(new StringSelection("\uDC00\tA\r\nB\rC\0D"), null);
        input.key(GLFW_KEY_V, CTRL);
        assertEquals("\uDC00\tA\nB\nC\0D", input.text());
        var canvas = new StudioCanvas();
        paint(canvas, 200);
        input.click(10, 10);
        input.key(GLFW_KEY_DELETE, 0);
        assertEquals("\tA\nB\nC\0D", input.text());
        int invalid = input.text().indexOf('\0');
        input.select(invalid, invalid + 1);
        paint(canvas, 200);
        input.type('!');
        assertEquals("\tA\nB\nC!D", input.text());
    }

    @Test void scrollingMovesTheViewportAndPageKeysMoveTheCaret() throws Exception {
        input.replace("a\nb\nc\nd\ne\nf\ng\nh");
        input.start();
        var canvas = new StudioCanvas();
        paint(canvas, 400);
        input.scroll(-1);
        paint(canvas, 400);
        assertEquals(3, input.firstRow());
        assertEquals(1, input.lineNumber());
        input.click(10, 10);
        assertEquals(4, input.lineNumber());
        input.key(GLFW_KEY_PAGE_DOWN, GLFW_MOD_SHIFT);
        assertEquals(7, input.lineNumber());
        input.key(GLFW_KEY_C, CTRL);
        assertEquals("d\ne\nf\n", clipboard.getData(DataFlavor.stringFlavor));
        input.key(GLFW_KEY_PAGE_UP, 0);
        assertEquals(4, input.lineNumber());
        input.scroll(-Double.MAX_VALUE);
        paint(canvas, 400);
        assertEquals(5, input.firstRow());
        input.scroll(Double.MAX_VALUE);
        paint(canvas, 400);
        assertEquals(0, input.firstRow());
        input.clickInComposer(10, 10);
        input.drag(10, 80);
        input.type("替换");
        assertEquals("替换c\nd\ne\nf\ng\nh", input.text());
    }

    @Test @Timeout(20)
    void longUnbrokenParagraphsAndManyEmptyLinesRemainNavigable() throws IOException {
        var canvas = new StudioCanvas();
        String source = "Lemma\n" + "𝛂\t汉x".repeat(250_000) + "\n".repeat(1_000_000);
        input.replace(source);
        input.start();
        paint(canvas, 700);
        assertEquals(1_000_002, input.lineCount());
        assertTrue(input.rows() > input.lineCount());
        assertTrue(input.jump(input.lineCount()));
        paint(canvas, 700);
        assertEquals(input.rows() - 3, input.firstRow());
        input.type("End");
        assertTrue(input.text().endsWith("\nEnd"));
        assertTrue(input.jump(2));
        paint(canvas, 4);
        input.key(GLFW_KEY_DOWN, 0);
        input.type('!');
        assertTrue(input.text().startsWith("Lemma\n𝛂!\t汉x"));
        input.key(GLFW_KEY_Z, CTRL);
        input.key(GLFW_KEY_Z, CTRL);
        assertEquals(source, input.text());
        input.key(GLFW_KEY_A, CTRL);
        clipboard.setContents(new StringSelection("a".repeat(5_000_001)), null);
        input.key(GLFW_KEY_V, CTRL);
        assertTrue(input.overflowed());
        assertEquals(source, input.text());
    }

    private void paint(StudioCanvas canvas, int width) {
        canvas.g = canvas.frame.createGraphics();
        try {
            input.paint(canvas, 10, 10, width, 90, true, true);
        } finally {
            canvas.g.dispose();
        }
    }
}
