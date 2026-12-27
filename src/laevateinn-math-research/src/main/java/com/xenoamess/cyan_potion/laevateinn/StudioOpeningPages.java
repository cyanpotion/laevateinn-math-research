package com.xenoamess.cyan_potion.laevateinn;

import java.awt.FontMetrics;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Page starts and visible line breaks for one immutable draft on a fixed-size canvas. */
final class StudioOpeningPages {
    static final int ROWS = 16;
    private final WeakReference<String> source;
    private final int width;
    private final int[] starts;
    private final int[] ends = new int[ROWS];
    private int visible = -1;

    StudioOpeningPages(String text, int width, FontMetrics metrics) {
        source = new WeakReference<>(text);
        this.width = width;
        int[] offsets = new int[32];
        int pages = 1;
        for (int start = 0, rows = 0; ; ) {
            int end = lineEnd(text, start, metrics);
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
            if (visible != page) ends[i] = lineEnd(text, start, metrics);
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

    private int lineEnd(String text, int start, FontMetrics metrics) {
        int used = 0;
        for (int i = start; i < text.length();) {
            int cp = text.codePointAt(i);
            if (cp == '\n') return i;
            // Bound shaping work even for long sequences of zero-width characters.
            if (i - start >= 512) return i;
            int advance = cp == '\r' ? 0 : metrics.charWidth(cp);
            if (i > start && used + advance > width) return i;
            used += advance;
            i += Character.charCount(cp);
        }
        return text.length();
    }
}
