package com.xenoamess.cyan_potion.laevateinn.codex;

/** A read cursor counts only source code points, excluding JSON escapes and the continuation itself. */
public record CodexReadPage(String text, long nextOffset) {
    private static final String MARKER = "\n[next offset=";
    // Enough for one JSON-escaped character, two quotes and the longest escaped cursor.
    public static final int MIN_JSON_BYTES = 6 + 2 + MARKER.length() + 1 + 19 + 1;

    public static String preview(String text, long offset) {
        var page = fit(text, offset, false, CodexToolBudget.TEXT_BYTES, false);
        return page.render();
    }

    public static CodexReadPage fit(String text, long offset, boolean more, int budget, boolean json) {
        if (budget < MIN_JSON_BYTES) throw new IllegalArgumentException("Too little room for a read cursor");
        int left = budget - (json ? 2 : 0);
        int end = 0;
        long next = offset;
        while (end < text.length()) {
            int point = text.codePointAt(end);
            int bytes = size(point, json);
            if (bytes > left) break;
            left -= bytes;
            end += Character.charCount(point);
            next++;
        }
        if (!more && end == text.length()) return new CodexReadPage(text, -1);
        // Count the newline escape only inside JSON. Never parse apparent markers in the file itself.
        while (left < MARKER.length() + Long.toString(next).length() + (json ? 2 : 1)) {
            int point = text.codePointBefore(end);
            left += size(point, json);
            end -= Character.charCount(point);
            next--;
        }
        return new CodexReadPage(text.substring(0, end), next);
    }

    private static int size(int point, boolean json) {
        if (json) {
            if (point == '"' || point == '\\' || point == '\n' || point == '\r'
                    || point == '\b' || point == '\t' || point == '\f') return 2;
            if (point < 32) return 6;
        }
        return point < 128 ? 1 : point < 2048 ? 2 : point < 65536 ? 3 : 4;
    }

    public String render() { return nextOffset < 0 ? text : text + MARKER + nextOffset + "]"; }

    @Override public String toString() { return "Workspace slice"; }
}
