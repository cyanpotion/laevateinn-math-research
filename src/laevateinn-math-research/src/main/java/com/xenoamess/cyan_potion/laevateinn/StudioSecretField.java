package com.xenoamess.cyan_potion.laevateinn;

import java.awt.Color;
import java.awt.Toolkit;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.UnsupportedFlavorException;
import java.io.IOException;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import static org.lwjgl.glfw.GLFW.*;

/** Native single-line credential field. Plain ASCII only, no history, copy or keyboard submit. */
final class StudioSecretField implements AutoCloseable {
    enum Error { NONE, INVALID, PASTE, TOO_LONG }
    private static final AtomicInteger NEXT = new AtomicInteger(Integer.MIN_VALUE);
    private static final Color INK = new Color(0x143e37), GOLD = new Color(0x89531e),
            MUTED = new Color(0x51645b), ALERT = new Color(0x963f2a);

    final int scope = NEXT.getAndUpdate(id -> id == -1 ? Integer.MIN_VALUE : id + 1);
    private final Supplier<String> paste;
    private final int limit;
    private char[] input;
    private int length, caret, anchor, first;
    private Error error = Error.NONE;

    StudioSecretField() {
        this(new char[64], Integer.MAX_VALUE, StudioSecretField::clipboard);
    }

    StudioSecretField(char[] fixed, Supplier<String> paste) {
        this(fixed, fixed.length, paste);
    }

    private StudioSecretField(char[] input, int limit, Supplier<String> paste) {
        this.input = input;
        this.limit = limit;
        this.paste = paste;
    }

    Error error() { return error; }
    boolean empty() { return length == 0; }
    void end() { caret = anchor = length; }
    char[] copy() { return Arrays.copyOf(input, length); }

    @Override public void close() {
        Arrays.fill(input, '\0');
        length = caret = anchor = first = 0;
        error = Error.NONE;
    }

    static String clipboard() {
        try {
            Object value = Toolkit.getDefaultToolkit().getSystemClipboard().getData(DataFlavor.stringFlavor);
            return value instanceof String text ? text : "";
        } catch (UnsupportedFlavorException | IOException | RuntimeException unavailable) {
            // Clipboard diagnostics may contain private data.
            return "";
        }
    }

    void type(String text) {
        if (text == null || text.isEmpty()) return;
        if (text.length() > limit - length + Math.abs(anchor - caret)) {
            error = Error.TOO_LONG;
            return;
        }
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) < 33 || text.charAt(i) > 126) {
                error = Error.INVALID;
                return;
            }
        }
        replaceSelection(text);
    }

    private void replaceSelection(String text) {
        int start = Math.min(anchor, caret), end = Math.max(anchor, caret);
        int after = start + text.length(), next = after + length - end;
        if (next > input.length) {
            var previous = input;
            input = Arrays.copyOf(previous, Math.max(next, previous.length * 2));
            Arrays.fill(previous, '\0');
        }
        System.arraycopy(input, end, input, after, length - end);
        text.getChars(0, text.length(), input, start);
        if (next < length) Arrays.fill(input, next, length, '\0');
        length = next;
        anchor = caret = after;
        error = Error.NONE;
    }

    void key(int key, int mods) {
        if ((mods & GLFW_MOD_ALT) != 0) return;
        int chord = mods & (GLFW_MOD_CONTROL | GLFW_MOD_SHIFT | GLFW_MOD_SUPER);
        boolean command = chord == GLFW_MOD_CONTROL
                || chord == GLFW_MOD_SUPER && System.getProperty("os.name", "").startsWith("Mac");
        if ((command && key == GLFW_KEY_V) || (chord == GLFW_MOD_SHIFT && key == GLFW_KEY_INSERT)) {
            String text = paste.get();
            if (text == null || text.isEmpty()) error = Error.PASTE;
            else type(text);
        } else if (command && key == GLFW_KEY_A) {
            anchor = 0;
            caret = length;
        } else if (chord == 0 || chord == GLFW_MOD_SHIFT) {
            boolean select = chord == GLFW_MOD_SHIFT;
            switch (key) {
                case GLFW_KEY_HOME -> caret = 0;
                case GLFW_KEY_END -> caret = length;
                case GLFW_KEY_LEFT -> caret = !select && anchor != caret
                        ? Math.min(anchor, caret) : Math.max(0, caret - 1);
                case GLFW_KEY_RIGHT -> caret = !select && anchor != caret
                        ? Math.max(anchor, caret) : Math.min(length, caret + 1);
                case GLFW_KEY_BACKSPACE, GLFW_KEY_DELETE -> {
                    if (select && key == GLFW_KEY_DELETE) return; // Shift+Delete is a cut shortcut.
                    if (anchor == caret) anchor = key == GLFW_KEY_BACKSPACE
                            ? Math.max(0, caret - 1) : Math.min(length, caret + 1);
                    replaceSelection("");
                }
                default -> { return; }
            }
            if (!select) anchor = caret;
        }
    }

    // Draw geometry from offsets alone. Never pass token characters to font or layout caches.
    void paint(StudioCanvas c, String id, int y, String hint, boolean alert) {
        c.area(id, 96, y, 730, 62, true);
        c.g.setColor(new Color(0xfffef8));
        c.g.fillRoundRect(96, y, 730, 62, 12, 12);
        c.g.setColor(alert ? ALERT : INK);
        c.g.drawRoundRect(96, y, 730, 62, 12, 12);
        if (length == 0) c.text(hint, 122, y + 39, 20, MUTED);
        int visible = 49;
        first = Math.clamp(first, Math.max(0, caret - visible), Math.min(caret, Math.max(0, length - visible)));
        if (first > 0) c.text("‹", 101, y + 39, 22, GOLD);
        if (length > first + visible) c.text("›", 811, y + 39, 22, GOLD);
        for (int i = first; i < Math.min(length, first + visible); i++) {
            int x = 116 + (i - first) * 14;
            if (i >= Math.min(anchor, caret) && i < Math.max(anchor, caret)) {
                c.g.setColor(new Color(0x9bd6c0));
                c.g.fillRect(x, y + 14, 14, 34);
            }
            c.g.setColor(INK);
            c.g.fillOval(x + 3, y + 27, 8, 8);
        }
        c.g.setColor(INK);
        c.g.fillRect(116 + (caret - first) * 14, y + 14, 2, 34);
    }
}
