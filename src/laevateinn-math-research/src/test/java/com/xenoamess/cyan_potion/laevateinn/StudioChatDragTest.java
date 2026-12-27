package com.xenoamess.cyan_potion.laevateinn;

import org.junit.jupiter.api.Test;

import java.awt.datatransfer.Clipboard;
import java.awt.datatransfer.DataFlavor;
import java.io.IOException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.lwjgl.glfw.GLFW.*;

final class StudioChatDragTest {
    private static final int X = 87, Y = 714;
    private final Clipboard clipboard = new Clipboard("draft");
    private final StudioChatInput input = new StudioChatInput(clipboard);

    private void paint(int width) throws IOException {
        var canvas = new StudioCanvas();
        canvas.g = canvas.frame.createGraphics();
        try {
            input.paint(canvas, X, Y, width, 91, true, true);
        } finally {
            canvas.g.dispose();
        }
    }

    @Test void reversingDirectionKeepsTheAnchorOnTheBlankLine() throws Exception {
        input.replace("草稿\n\n𝛂😀");
        paint(598);
        input.clickInComposer(X, Y + 35);
        input.drag(X, Y);
        input.key(GLFW_KEY_C, GLFW_MOD_CONTROL);
        assertEquals("草稿\n", clipboard.getData(DataFlavor.stringFlavor));
        input.drag(X + 600, Y + 70);
        input.key(GLFW_KEY_X, GLFW_MOD_CONTROL);
        assertEquals("\n𝛂😀", clipboard.getData(DataFlavor.stringFlavor));
        assertEquals("草稿\n", input.text());
        input.key(GLFW_KEY_Z, GLFW_MOD_CONTROL);
        input.type("新稿");
        assertEquals("草稿\n新稿", input.text());
    }

    @Test void pointerOutsideTheBoxStaysWithinTheScrolledViewport() throws IOException {
        input.replace("一\n二\n三\n四\n五");
        paint(598);
        input.clickInComposer(X - 16, Y - 8);
        input.drag(Integer.MAX_VALUE, Integer.MAX_VALUE);
        input.type('末');
        assertEquals("一\n二\n末", input.text());
        input.key(GLFW_KEY_Z, GLFW_MOD_CONTROL);
        input.key(GLFW_KEY_HOME, GLFW_MOD_CONTROL);
        paint(598);
        input.clickInComposer(X + 597, Y + 90);
        input.drag(Integer.MIN_VALUE, Integer.MIN_VALUE);
        input.type('首');
        assertEquals("首\n四\n五", input.text());
    }

    @Test void wrappingAndDeselectingPreserveSupplementaryCharacters() throws IOException {
        input.replace("甲😀𠀀乙");
        input.key(GLFW_KEY_HOME, GLFW_MOD_CONTROL);
        paint(4);
        input.clickInComposer(X, Y + 65);
        input.drag(X, Y + 35);
        input.type("数学");
        assertEquals("甲数学𠀀乙", input.text());
        input.key(GLFW_KEY_Z, GLFW_MOD_CONTROL);
        input.deselect();
        input.type('加');
        assertEquals("甲加😀𠀀乙", input.text());
    }

    @Test void releaseBelowTheLastLineExtendsTheSelectionToTheEnd() throws IOException {
        input.replace("短句");
        paint(598);
        input.clickInComposer(X, Y);
        input.drag(X, Y + 65);
        input.type('新');
        assertEquals("新", input.text());
    }
}
