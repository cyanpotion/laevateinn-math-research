package com.xenoamess.cyan_potion.laevateinn;

import java.awt.FontMetrics;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Page starts and visible line breaks for one immutable draft on a fixed-size canvas. */
final class StudioOpeningPages {
    static final int ROWS = 16;
    private static final int SLOTS = 256;
    private final WeakReference<String> source;
    private final int width;
    private final boolean wordWrap;
    private final int[] starts;
    private final int[] ends = new int[ROWS];
    private int visible = -1;

    StudioOpeningPages(String text, int width, FontMetrics metrics) {
        this(text, width, metrics, false);
    }

    StudioOpeningPages(String text, int width, FontMetrics metrics, boolean wordWrap) {
        this.wordWrap = wordWrap;
        source = new WeakReference<>(text);
        this.width = width;
        // Only the initial full scan needs a cache. Each slot holds one code point and its advance.
        int[] advances = text.length() > SLOTS ? new int[2 * SLOTS] : null;
        int[] offsets = new int[32];
        int pages = 1;
        for (int start = 0, rows = 0; ; ) {
            int end = lineEnd(text, start, metrics, advances);
            if (end == text.length()) break;
            start = next(text, end);
            if (++rows == ROWS) {
                if (pages == offsets.length) offsets = Arrays.copyOf(offsets, pages * 2);
                offsets[pages++] = start;
                rows = 0;
            }
        }
        starts = Arrays.copyOf(offsets, pages);
    }

    boolean matches(String text) { return source.refersTo(text); }
    int count() { return starts.length; }

    List<String> rows(String text, int page, FontMetrics metrics) {
        if (!matches(text)) throw new IllegalArgumentException("稿件已变化。");
        var lines = new ArrayList<String>(ROWS);
        int start = starts[page];
        for (int i = 0; i < ROWS; i++) {
            if (visible != page) ends[i] = lineEnd(text, start, metrics, null);
            int end = ends[i];
            lines.add(text.substring(start, end).replace("\r", ""));
            if (end == text.length()) break;
            start = next(text, end);
        }
        visible = page;
        return lines;
    }

    private static int next(String text, int end) {
        return text.charAt(end) == '\n' ? end + 1 : end;
    }

    private static int advance(int cp, FontMetrics metrics, int[] advances) {
        if (cp == '\r') return 0;
        if (advances == null) return metrics.charWidth(cp);
        int slot = (cp & (SLOTS - 1)) * 2;
        if (advances[slot] != cp + 1) {
            advances[slot] = cp + 1; // Zero denotes an unused slot, even for a NUL in the text.
            advances[slot + 1] = metrics.charWidth(cp);
        }
        return advances[slot + 1];
    }

    private static boolean closingMark(int cp) {
        return "，。！？；：、）】》」』”’".indexOf(cp) >= 0;
    }

    // A Chinese line breaker can already keep a stop with one last ideograph, e.g. “机。”.
    private static boolean singleIdeographTail(String text, int end) {
        int cp = text.codePointAt(end);
        int mark = end + Character.charCount(cp);
        if (!Character.isIdeographic(cp) || mark >= text.length() || !closingMark(text.charAt(mark))) return false;
        return mark + 1 == text.length() || text.charAt(mark + 1) == '\n' || text.charAt(mark + 1) == '\r';
    }

    // Both page indexing and painting need the same break, without measuring the paragraph twice.
    static int keepClosingPhrase(String text, int start, int end) {
        boolean mark = closingMark(text.codePointAt(end));
        if (!mark && !singleIdeographTail(text, end)) return end;
        // Look for a natural pause in the second half of the current row only.
        for (int at = end - 1; at > start + (end - start) / 2; at--) {
            if ("、，；。！？".indexOf(text.charAt(at - 1)) >= 0 && Character.isIdeographic(text.codePointAt(at)))
                return at;
        }
        if (!mark) return end;
        // Keep consecutive marks with their ideograph. Even a single-glyph column must advance.
        int previous = end;
        do {
            previous = text.offsetByCodePoints(previous, -1);
        } while (previous > start && closingMark(text.codePointAt(previous)));
        return previous > start && Character.isIdeographic(text.codePointAt(previous)) ? previous : end;
    }

    private int lineEnd(String text, int start, FontMetrics metrics, int[] advances) {
        int used = 0, lastBreak = start;
        for (int i = start; i < text.length();) {
            int cp = text.codePointAt(i);
            if (cp == '\n') return i;
            // Bound shaping work even for long sequences of zero-width characters.
            if (i - start >= 512) return i;
            int advance = advance(cp, metrics, advances);
            if (i > start && used + advance > width) {
                // Keep words intact on the English layout. Long tokens such as hashes still wrap.
                if (wordWrap && lastBreak > start && !Character.isWhitespace(cp)) return lastBreak;
                return keepClosingPhrase(text, start, i);
            }
            if (wordWrap && (cp == ' ' || cp == '\t') && used > 0) lastBreak = i + 1;
            used += advance;
            i += Character.charCount(cp);
        }
        return text.length();
    }
}
