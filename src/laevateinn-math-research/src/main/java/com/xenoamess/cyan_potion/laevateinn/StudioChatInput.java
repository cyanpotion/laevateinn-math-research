package com.xenoamess.cyan_potion.laevateinn;

import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.Toolkit;
import java.awt.datatransfer.Clipboard;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.StringSelection;
import java.awt.datatransfer.UnsupportedFlavorException;
import java.awt.font.FontRenderContext;
import java.awt.font.TextAttribute;
import java.awt.font.TextHitInfo;
import java.awt.font.TextLayout;
import java.awt.font.TextMeasurer;
import java.io.IOException;
import java.text.AttributedString;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

import static org.lwjgl.glfw.GLFW.*;

/** Local draft editor. Clipboard access is confined to native editing shortcuts. */
final class StudioChatInput {
    private static final int LIMIT = 4096, HISTORY = 64, LINE_HEIGHT = 30;
    private static final Font FONT = new Font(Font.DIALOG, Font.PLAIN, 20);
    private static final Color INK = new Color(0x143e37), HIGHLIGHT = new Color(0x9bd6c0);

    // UTF-16 offsets are always code point boundaries. Two wrapped rows share one offset.
    private record State(String text, int anchor, int caret, boolean previousRow) {}
    private record Line(int start, int end, TextLayout layout) {
        float xAt(int offset) {
            return layout == null ? 0 : layout.getCaretInfo(TextHitInfo.afterOffset(offset - start))[0];
        }
    }

    private final Clipboard clipboard;
    private final Deque<State> undo = new ArrayDeque<>(), redo = new ArrayDeque<>();
    private String text = "";
    private int anchor, caret;
    private boolean previousRow;
    private float preferredX = Float.NaN;
    private final List<Line> lines = new ArrayList<>();
    private int left, top, width, height, first;
    private FontRenderContext context = new FontRenderContext(null, true, false);

    StudioChatInput() { this(null); }

    StudioChatInput(Clipboard clipboard) { this.clipboard = clipboard; }

    String text() { return text; }

    /** Sending or switching drafts must not let undo recover a different conversation. */
    void replace(String value) {
        text = clean(value, LIMIT);
        move(text.length(), false, false);
        first = 0;
        lines.clear();
        undo.clear();
        redo.clear();
    }

    void type(int codePoint) {
        if (printable(codePoint)) insert(Character.toString(codePoint));
    }

    void type(String committed) {
        if (committed.codePoints().allMatch(StudioChatInput::printable)) insert(committed);
    }

    private static boolean printable(int cp) {
        return Character.isValidCodePoint(cp) && !(cp >= 0xd800 && cp <= 0xdfff)
                && !Character.isISOControl(cp);
    }

    private static String clean(String value, int remaining) {
        var result = new StringBuilder();
        for (int i = 0; i < value.length() && remaining > 0;) {
            int cp = value.codePointAt(i);
            i += Character.charCount(cp);
            if (cp == '\r') {
                if (i < value.length() && value.charAt(i) == '\n') i++;
                cp = '\n';
            }
            if (cp == '\t') cp = ' ';
            if (cp != '\n' && !printable(cp)) continue;
            result.appendCodePoint(cp);
            remaining--;
        }
        return result.toString();
    }

    boolean key(int key, int mods) {
        if ((mods & (GLFW_MOD_ALT | GLFW_MOD_SUPER)) != 0) return false;
        boolean shift = (mods & GLFW_MOD_SHIFT) != 0;
        if ((mods & GLFW_MOD_CONTROL) != 0) {
            switch (key) {
                case GLFW_KEY_A -> { anchor = 0; move(text.length(), true, false); }
                case GLFW_KEY_HOME -> move(0, shift, false);
                case GLFW_KEY_END -> move(text.length(), shift, false);
                case GLFW_KEY_C, GLFW_KEY_X, GLFW_KEY_V -> clipboard(key);
                case GLFW_KEY_Z -> restore(shift);
                case GLFW_KEY_Y -> restore(true);
                default -> { return false; }
            }
            return true;
        }
        switch (key) {
            case GLFW_KEY_ENTER, GLFW_KEY_KP_ENTER -> {
                if (!shift) return false;
                insert("\n");
            }
            case GLFW_KEY_BACKSPACE, GLFW_KEY_DELETE -> {
                int start = Math.min(anchor, caret), end = Math.max(anchor, caret);
                if (start == end) {
                    if (key == GLFW_KEY_BACKSPACE) start = adjacent(-1);
                    else end = adjacent(1);
                }
                if (start != end) edit(start, end, "");
            }
            case GLFW_KEY_LEFT, GLFW_KEY_RIGHT -> {
                boolean leftward = key == GLFW_KEY_LEFT;
                int next = !shift && anchor != caret
                        ? (leftward ? Math.min(anchor, caret) : Math.max(anchor, caret))
                        : adjacent(leftward ? -1 : 1);
                move(next, shift, false);
            }
            case GLFW_KEY_HOME, GLFW_KEY_END -> {
                Line line = lines.get(row());
                boolean end = key == GLFW_KEY_END;
                move(end ? line.end() : line.start(), shift, end);
            }
            case GLFW_KEY_UP, GLFW_KEY_DOWN -> {
                int row = row();
                float x = Float.isNaN(preferredX) ? lines.get(row).xAt(caret) : preferredX;
                int next = row + (key == GLFW_KEY_UP ? -1 : 1);
                if (next < 0 || next >= lines.size()) move(next < 0 ? 0 : text.length(), shift, false);
                else hit(lines.get(next), x, shift);
                preferredX = x;
            }
            default -> { return false; }
        }
        return true;
    }

    private int adjacent(int step) {
        if (step < 0 ? caret == 0 : caret == text.length()) return caret;
        return text.offsetByCodePoints(caret, step);
    }

    private void clipboard(int key) {
        int start = Math.min(anchor, caret), end = Math.max(anchor, caret);
        if (key != GLFW_KEY_V && start == end) return;
        try {
            var target = clipboard != null ? clipboard : Toolkit.getDefaultToolkit().getSystemClipboard();
            if (key == GLFW_KEY_V) {
                if (target.getData(DataFlavor.stringFlavor) instanceof String value) insert(value);
            } else {
                target.setContents(new StringSelection(text.substring(start, end)), null);
                if (key == GLFW_KEY_X) edit(start, end, "");
            }
        } catch (IOException | UnsupportedFlavorException | IllegalStateException |
                 SecurityException | java.awt.HeadlessException unavailable) {
            // A busy or unavailable clipboard must leave the local selection intact.
        }
    }

    private void insert(String value) {
        int start = Math.min(anchor, caret), end = Math.max(anchor, caret);
        String part = clean(value, LIMIT - text.codePointCount(0, start) - text.codePointCount(end, text.length()));
        if (!part.isEmpty()) edit(start, end, part);
    }

    private void edit(int start, int end, String value) {
        String updated = text.substring(0, start) + value + text.substring(end);
        if (!updated.equals(text)) {
            if (undo.size() >= HISTORY) undo.removeFirst();
            undo.addLast(snapshot());
            redo.clear();
            text = updated;
            lines.clear();
        }
        move(start + value.length(), false, false);
    }

    private State snapshot() { return new State(text, anchor, caret, previousRow); }

    private void restore(boolean forward) {
        var state = (forward ? redo : undo).pollLast();
        if (state == null) return;
        (forward ? undo : redo).addLast(snapshot());
        text = state.text();
        anchor = state.anchor();
        move(state.caret(), true, state.previousRow());
        lines.clear();
    }

    private void move(int next, boolean selecting, boolean previous) {
        caret = next;
        if (!selecting) anchor = caret;
        previousRow = previous;
        preferredX = Float.NaN;
    }

    /** Measure once per draft, font context and width. Keep hard line breaks out of TextLayout. */
    private void measure() {
        if (!lines.isEmpty()) return;
        int start = 0;
        while (true) {
            int end = text.indexOf('\n', start);
            if (end < 0) end = text.length();
            if (end == start) lines.add(new Line(start, end, null));
            else {
                String paragraph = text.substring(start, end);
                var value = new AttributedString(paragraph);
                value.addAttribute(TextAttribute.FONT, FONT);
                var measure = new TextMeasurer(value.getIterator(), context);
                for (int i = 0; i < paragraph.length();) {
                    int next = width <= 0 ? paragraph.length() : measure.getLineBreakIndex(i, Math.max(1, width - 2));
                    if (next < paragraph.length() && Character.isLowSurrogate(paragraph.charAt(next))) next--;
                    if (next <= i) next = paragraph.offsetByCodePoints(i, 1);
                    lines.add(new Line(start + i, start + next, measure.getLayout(i, next)));
                    i = next;
                }
            }
            if (end == text.length()) break;
            start = end + 1;
        }
    }

    private int row() {
        measure();
        for (int i = lines.size() - 1; i > 0; i--) {
            int start = lines.get(i).start();
            if (start < caret) return i;
            if (start == caret) return previousRow && lines.get(i - 1).end() == caret ? i - 1 : i;
        }
        return 0;
    }

    private void hit(Line line, float x, boolean shift) {
        int position = line.start();
        if (line.layout() != null) position += line.layout().hitTestChar(x, 0).getInsertionIndex();
        if (position < text.length() && Character.isLowSurrogate(text.charAt(position))) position--;
        move(position, shift, position == line.end());
    }

    /** The composer has already accepted the click, including its padding. */
    void clickInComposer(int x, int y) { point(x, y, false); }

    void drag(int x, int y) { point(x, y, true); }

    void deselect() { anchor = caret; }

    void click(int x, int y) {
        if (x < left || x >= left + width || y < top || y >= top + height) return;
        clickInComposer(x, y);
    }

    private void point(int x, int y, boolean selecting) {
        if (width <= 0 || height <= 0) return;
        measure();
        int dy = Math.clamp(y, top, top + height - 1) - top;
        int index = first + Math.min(visible() - 1, dy / LINE_HEIGHT);
        if (index >= lines.size()) move(text.length(), selecting, false);
        else hit(lines.get(index), Math.clamp(x, left, left + width - 1) - left, selecting);
    }

    private int visible() { return Math.max(1, height / LINE_HEIGHT); }

    void paint(StudioCanvas c, int x, int y, int w, int h, boolean focused, boolean caretVisible) {
        if (w != width || !context.equals(c.g.getFontRenderContext())) {
            context = c.g.getFontRenderContext();
            lines.clear();
        }
        left = x;
        top = y;
        width = w;
        height = h;
        if (w <= 0 || h <= 0) return;
        int current = row();
        first = Math.clamp(first, Math.max(0, current - visible() + 1), Math.min(current, Math.max(0, lines.size() - visible())));
        Graphics2D g = (Graphics2D) c.g.create(x, y, w, h);
        try {
            var metrics = g.getFontMetrics(FONT);
            int baseline = (LINE_HEIGHT + metrics.getAscent() - metrics.getDescent()) / 2;
            int start = Math.min(anchor, caret), end = Math.max(anchor, caret);
            g.translate(0, baseline);
            for (int i = first; i < Math.min(lines.size(), first + visible()); i++) {
                Line line = lines.get(i);
                TextLayout layout = line.layout();
                if (start < end) {
                    int from = Math.max(start, line.start()), to = Math.min(end, line.end());
                    g.setColor(HIGHLIGHT);
                    if (from < to) g.fill(layout.getLogicalHighlightShape(from - line.start(), to - line.start()));
                    if (start <= line.end() && end > line.end() && text.charAt(line.end()) == '\n') {
                        g.fillRect(Math.round(line.xAt(line.end())), 2 - baseline, 6, LINE_HEIGHT - 4);
                    }
                }
                g.setColor(INK);
                if (layout != null) layout.draw(g, 0, 0);
                if (focused && caretVisible && i == current) {
                    int cursor = Math.clamp(Math.round(line.xAt(caret)), 0, Math.max(0, w - 2));
                    g.fillRect(cursor, 2 - baseline, 2, LINE_HEIGHT - 4);
                }
                g.translate(0, LINE_HEIGHT);
            }
        } finally {
            g.dispose();
        }
    }
}
