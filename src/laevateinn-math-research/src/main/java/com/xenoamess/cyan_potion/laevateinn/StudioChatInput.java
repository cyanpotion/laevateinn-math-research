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
import java.util.Arrays;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static org.lwjgl.glfw.GLFW.*;

/** Local draft editor. Clipboard access is confined to native editing shortcuts. */
final class StudioChatInput {
    private static final int LIMIT = 4096, HISTORY = 64, LINE_HEIGHT = 30;
    private static final int HISTORY_UNITS = 16_000_000;
    private static final Font FONT = new Font(Font.DIALOG, Font.PLAIN, 20);
    private static final Color INK = new Color(0x143e37), HIGHLIGHT = new Color(0x9bd6c0);

    // UTF-16 offsets are always code point boundaries. Two wrapped rows share one offset.
    private record Change(int start, int end, String replacement, int anchor, int caret, boolean previousRow) {}
    private record Line(int start, int end, TextLayout layout) {
        float xAt(int offset) {
            return layout == null ? 0 : layout.getCaretInfo(TextHitInfo.afterOffset(offset - start))[0];
        }
    }

    private final Clipboard clipboard;
    private final Deque<Change> undo = new ArrayDeque<>(), redo = new ArrayDeque<>();
    private final int limit;
    private final Document document;
    private final Offsets hard = new Offsets();
    private boolean overflowed, scrolled;
    private int length;
    private String text = "";
    private int anchor, caret;
    private boolean previousRow;
    private float preferredX = Float.NaN;
    private final List<Line> lines = new ArrayList<>();
    private int left, top, width, height, first;
    private FontRenderContext context = new FontRenderContext(null, true, false);

    StudioChatInput() { this(null); }

    StudioChatInput(Clipboard clipboard) { this(clipboard, LIMIT, false); }

    /** An explicit code point limit selects the multiline form editor. */
    StudioChatInput(Clipboard clipboard, int limit) { this(clipboard, limit, true); }

    private StudioChatInput(Clipboard clipboard, int limit, boolean form) {
        if (limit < 1) throw new IllegalArgumentException();
        this.clipboard = clipboard;
        this.limit = limit;
        document = form ? new Document() : null;
        hard.add(0);
    }

    boolean overflowed() { return overflowed; }
    boolean canUndo() { return !undo.isEmpty(); }
    boolean canRedo() { return !redo.isEmpty(); }

    void start() { move(0, false, false); first = 0; }

    void select(int start, int end) {
        Objects.checkFromToIndex(start, end, text.length());
        anchor = insidePair(start) ? start - 1 : start;
        move(start == end ? anchor : end, true, false);
    }

    int lineNumber() { return hard.index(caret) + 1; }
    int lineCount() { return hard.size; }

    boolean jump(int oneBasedLine) {
        if (oneBasedLine < 1 || oneBasedLine > hard.size) return false;
        move(hard.at(oneBasedLine - 1), false, false);
        return true;
    }

    String text() { return text; }

    /** Sending or switching drafts must not let undo recover a different conversation. */
    void replace(String value) {
        text = document == null ? clean(value, limit) : value;
        changed();
        move(text.length(), false, false);
        first = 0;
        undo.clear();
        redo.clear();
    }

    void type(int codePoint) {
        if (accepted(codePoint)) insert(Character.toString(codePoint));
    }

    void type(String committed) {
        if (committed.codePoints().allMatch(this::accepted)) insert(committed);
    }

    private boolean accepted(int cp) {
        return printable(cp) || document != null && (cp == '\n' || cp == '\r' || cp == '\t');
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
                if (!shift && document == null) return false;
                insert("\n");
            }
            case GLFW_KEY_TAB -> {
                if (document == null) return false;
                insert("\t");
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
                Line line = line(row());
                boolean end = key == GLFW_KEY_END;
                move(end ? line.end() : line.start(), shift, end);
            }
            case GLFW_KEY_UP, GLFW_KEY_DOWN, GLFW_KEY_PAGE_UP, GLFW_KEY_PAGE_DOWN -> {
                boolean page = key == GLFW_KEY_PAGE_UP || key == GLFW_KEY_PAGE_DOWN;
                if (page && document == null) return false;
                int row = row();
                float x = Float.isNaN(preferredX) ? line(row).xAt(caret) : preferredX;
                int delta = page ? visible() : 1;
                int next = row + (key == GLFW_KEY_UP || key == GLFW_KEY_PAGE_UP ? -delta : delta);
                if (next < 0 || next >= rows()) move(next < 0 ? 0 : text.length(), shift, false);
                else hit(line(next), x, shift);
                if (page) first = Math.clamp(first + next - row, 0, Math.max(0, rows() - visible()));
                preferredX = x;
            }
            default -> { return false; }
        }
        return true;
    }

    private int adjacent(int step) {
        if (step < 0 ? caret == 0 : caret == text.length()) return caret;
        int next = text.offsetByCodePoints(caret, step);
        if (betweenCRLF(next)) next += step;
        return next;
    }

    private boolean betweenCRLF(int offset) {
        return offset > 0 && offset < text.length() && text.charAt(offset - 1) == '\r' && text.charAt(offset) == '\n';
    }

    private boolean insidePair(int offset) {
        return betweenCRLF(offset) || offset > 0 && offset < text.length()
                && Character.isSurrogatePair(text.charAt(offset - 1), text.charAt(offset));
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
        int remaining = limit - (length - text.codePointCount(start, end));
        String part;
        if (document == null) {
            part = clean(value, remaining);
        } else {
            if (value.length() > 2L * remaining) {
                overflowed = true;
                return;
            }
            part = value.replace("\r\n", "\n").replace('\r', '\n');
            if (part.codePointCount(0, part.length()) > remaining) {
                overflowed = true;
                return;
            }
        }
        if (!part.isEmpty()) edit(start, end, part);
    }

    private void edit(int start, int end, String value) {
        if (value.length() != end - start || !text.startsWith(value, start)) {
            apply(undo, start, end, value);
            redo.clear();
        } else {
            overflowed = length > limit;
        }
        move(start + value.length(), false, false);
    }

    // Remember only the range replaced by an edit. A keystroke in a manuscript must not
    // retain a full copy of that manuscript for each of the 64 undo entries.
    private void apply(Deque<Change> history, int start, int end, String value) {
        var inverse = new Change(start, start + value.length(), text.substring(start, end), anchor, caret, previousRow);
        history.addLast(inverse);
        long units = 0;
        for (var item : history) units += item.replacement().length();
        while (history.size() > HISTORY || history.size() > 1 && units > HISTORY_UNITS) {
            units -= history.removeFirst().replacement().length();
        }
        text = text.substring(0, start) + value + text.substring(end);
        changed();
    }

    private void changed() {
        length = text.codePointCount(0, text.length());
        overflowed = length > limit;
        lines.clear();
        hard.reset(text.length());
        hard.add(0);
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\n' || c == '\r' && !betweenCRLF(i + 1)) hard.add(i + 1);
        }
        if (document != null) document.invalidate();
    }

    private void restore(boolean forward) {
        var state = (forward ? redo : undo).pollLast();
        if (state == null) return;
        apply(forward ? undo : redo, state.start(), state.end(), state.replacement());
        anchor = state.anchor();
        move(state.caret(), true, state.previousRow());
    }

    private void move(int next, boolean selecting, boolean previous) {
        scrolled = false;
        caret = insidePair(next) ? next + 1 : next;
        if (!selecting) anchor = caret;
        previousRow = previous;
        preferredX = Float.NaN;
    }

    // Logical lines and wrapped rows need only their starting offsets, even for a file of empty lines.
    private static final class Offsets {
        private int[] starts = new int[32];
        private int size;

        void reset(int length) {
            size = 0;
            if (length == 0 && starts.length > 1024) starts = new int[32];
        }

        void add(int offset) {
            if (size == starts.length) starts = Arrays.copyOf(starts, size * 2);
            starts[size++] = offset;
        }

        int at(int index) { return starts[index]; }

        int index(int offset) {
            int found = Arrays.binarySearch(starts, 0, size, offset);
            return found < 0 ? -found - 2 : found;
        }
    }

    /** A form can hold millions of characters. Shape only visible rows and keep their layouts for blinking. */
    private final class Document {
        private final Offsets visual = new Offsets();
        private final Map<Integer, Line> layouts = new LinkedHashMap<>();
        // Sparse Unicode pages. Repeated symbols never require more font measurements.
        private final float[][] advances = new float[(Character.MAX_CODE_POINT >>> 8) + 1][];

        void invalidate() {
            visual.reset(text.length());
            layouts.clear();
        }

        // One wide space per tab keeps the displayed and original UTF-16 offsets identical.
        private float advance(int cp) {
            if (cp == '\t') cp = 0x2003;
            int page = cp >>> 8, slot = cp & 255;
            if (advances[page] == null) advances[page] = new float[256];
            float[] widths = advances[page];
            if (widths[slot] == 0) {
                widths[slot] = 1 + (float) FONT.getStringBounds(Character.toString(cp), context).getWidth();
            }
            return widths[slot] - 1;
        }

        void measure() {
            if (visual.size != 0) return;
            float available = width > 0 ? Math.max(1, width - 2) : Float.MAX_VALUE;
            int start = 0;
            float used = 0;
            visual.add(start);
            for (int i = 0; i < text.length();) {
                int cp = text.codePointAt(i);
                if (cp == '\r' || cp == '\n') {
                    i++;
                    if (betweenCRLF(i)) i++;
                    start = i;
                    visual.add(start);
                    used = 0;
                } else {
                    float add = advance(cp);
                    // Bound shaping even for a single uninterrupted run of zero-width characters.
                    if (i > start && (used + add > available || i - start >= 2048)) {
                        start = i;
                        visual.add(start);
                        used = 0;
                    }
                    used += add;
                    i += Character.charCount(cp);
                }
            }
        }

        int end(int row) {
            if (row + 1 == visual.size) return text.length();
            int end = visual.at(row + 1);
            if (text.charAt(end - 1) == '\n') end--;
            if (end > 0 && text.charAt(end - 1) == '\r') end--;
            return end;
        }

        Line layout(int row) {
            var cached = layouts.get(row);
            if (cached != null) return cached;
            int start = visual.at(row), end = end(row);
            var value = text.substring(start, end).replace('\t', '\u2003');
            var line = new Line(start, end, value.isEmpty() ? null : new TextLayout(value, FONT, context));
            if (layouts.size() >= 128) layouts.remove(layouts.keySet().iterator().next());
            layouts.put(row, line);
            return line;
        }
    }

    int rows() {
        measure();
        return document == null ? lines.size() : document.visual.size;
    }

    int firstRow() { return first; }

    void scroll(double offset) {
        if (!Double.isFinite(offset) || offset == 0 || width <= 0 || height <= 0) return;
        int amount = Math.clamp(Math.round(Math.ceil(Math.abs(offset) * 3)), 1, Integer.MAX_VALUE);
        first = Math.clamp((long) first + (offset > 0 ? -amount : amount), 0, Math.max(0, rows() - visible()));
        scrolled = true;
    }

    private Line line(int row) {
        return document == null ? lines.get(row) : document.layout(row);
    }

    /** Measure once per draft, font context and width. Keep hard line breaks out of TextLayout. */
    private void measure() {
        if (document != null) {
            document.measure();
            return;
        }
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
        if (document != null) {
            int current = document.visual.index(caret);
            return previousRow && current > 0 && document.end(current - 1) == caret ? current - 1 : current;
        }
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
        if (insidePair(position)) position--;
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
        if (index >= rows()) move(text.length(), selecting, false);
        else hit(line(index), Math.clamp(x, left, left + width - 1) - left, selecting);
    }

    private int visible() { return Math.max(1, height / LINE_HEIGHT); }

    void paint(StudioCanvas c, int x, int y, int w, int h, boolean focused, boolean caretVisible) {
        if (w != width || !context.equals(c.g.getFontRenderContext())) {
            context = c.g.getFontRenderContext();
            lines.clear();
            if (document != null) {
                document.invalidate();
                Arrays.fill(document.advances, null);
            }
            scrolled = false;
        }
        left = x;
        top = y;
        width = w;
        height = h;
        if (w <= 0 || h <= 0) return;
        int current = row();
        int last = Math.max(0, rows() - visible());
        first = scrolled ? Math.clamp(first, 0, last)
                : Math.clamp(first, Math.max(0, current - visible() + 1), Math.min(current, last));
        Graphics2D g = (Graphics2D) c.g.create(x, y, w, h);
        try {
            var metrics = g.getFontMetrics(FONT);
            int baseline = (LINE_HEIGHT + metrics.getAscent() - metrics.getDescent()) / 2;
            int start = Math.min(anchor, caret), end = Math.max(anchor, caret);
            g.translate(0, baseline);
            for (int i = first; i < Math.min(rows(), first + visible()); i++) {
                Line line = line(i);
                TextLayout layout = line.layout();
                if (start < end) {
                    int from = Math.max(start, line.start()), to = Math.min(end, line.end());
                    g.setColor(HIGHLIGHT);
                    if (from < to) g.fill(layout.getLogicalHighlightShape(from - line.start(), to - line.start()));
                    if (start <= line.end() && end > line.end()
                            && (text.charAt(line.end()) == '\n' || text.charAt(line.end()) == '\r')) {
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
