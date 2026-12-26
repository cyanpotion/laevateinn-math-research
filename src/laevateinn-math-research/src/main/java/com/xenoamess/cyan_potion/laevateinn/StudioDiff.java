package com.xenoamess.cyan_potion.laevateinn;

import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;

/** Read-only, side-by-side source changes. Each displayed number refers to the original file. */
final class StudioDiff {
    private static final int PAGE_ROWS = 14, ROW_HEIGHT = 31, COLUMNS = 37;
    private static final int MAX_SOURCE = 4_000_000, MAX_LINES = 100_000;
    private static final int MAX_CELLS = 1_500_000;
    private static final Color INK = new Color(0x143e37), GOLD = new Color(0xa76e27);
    private static final Color REMOVED = new Color(0x97453b), ADDED = new Color(0x17614c);
    private static final Color ROSE = new Color(0xf9e1d6), MINT = new Color(0xe0f0de);
    private static final Font LOGICAL_SOURCE = new Font(Font.MONOSPACED, Font.BOLD, 22);
    private static final Font SOURCE = sourceFont();
    private static final Font GUTTER = SOURCE.deriveFont(Font.BOLD, 20f);

    private static Font sourceFont() {
        var font = new Font("Consolas", Font.PLAIN, 22);
        return "Consolas".equals(font.getFamily()) ? font : LOGICAL_SOURCE;
    }

    // A long line can cross page boundaries. Zero means that this side has no corresponding text.
    record Row(int oldLine, String oldText, int newLine, String newText) {}
    private final List<Row> rows = new ArrayList<>();
    private String note = "只列变更行    ·    行号对应各版 main.tex";
    private int removed, added;

    StudioDiff(String earlier, String later) {
        if (earlier.equals(later)) {
            note = "两版源码完全相同";
            return;
        }
        if (earlier.length() > MAX_SOURCE || later.length() > MAX_SOURCE) {
            oversized();
            return;
        }
        String[] a = earlier.lines().limit(MAX_LINES + 1).toArray(String[]::new);
        String[] b = later.lines().limit(MAX_LINES + 1).toArray(String[]::new);
        if (a.length > MAX_LINES || b.length > MAX_LINES) {
            oversized();
            return;
        }
        int first = 0, endA = a.length, endB = b.length;
        while (first < endA && first < endB && a[first].equals(b[first])) first++;
        while (first < endA && first < endB && a[endA - 1].equals(b[endB - 1])) {
            endA--;
            endB--;
        }
        if (first == endA && first == endB) {
            note = "正文相同，只有行尾换行方式或末尾换行发生变化";
            return;
        }
        int[] match = new int[endA - first];
        Arrays.fill(match, -1);
        if (first < endA && first < endB) {
            if ((long) (match.length + 1) * (endB - first + 1) <= MAX_CELLS) {
                align(a, b, first, endB, match);
            } else {
                note = "大段改写按相同行近似对齐，未匹配的行均列为变更";
                alignLarge(a, b, first, endB, match);
            }
        }
        int i = first, j = first;
        for (int k = 0; k <= match.length; k++) {
            int next = k == match.length ? endB : match[k];
            if (next < 0) continue;
            while (i < first + k || j < next) {
                int oldLine = i < first + k ? ++i : 0;
                int newLine = j < next ? ++j : 0;
                add(oldLine, oldLine == 0 ? "" : a[oldLine - 1], newLine, newLine == 0 ? "" : b[newLine - 1]);
            }
            i++;
            j++;
        }
    }

    private void oversized() {
        note = "两版存在差异，超出预览上限。请在论文目录比较两份 main.tex。";
    }

    // Longest common subsequence of the changed region only. The matrix never exceeds 6 MB.
    private static void align(String[] a, String[] b, int start, int end, int[] match) {
        int width = end - start + 1;
        int[] score = new int[(match.length + 1) * width];
        for (int i = match.length - 1; i >= 0; i--) {
            for (int j = width - 2; j >= 0; j--) {
                int pos = i * width + j;
                score[pos] = a[start + i].equals(b[start + j]) ? 1 + score[pos + width + 1]
                        : Math.max(score[pos + 1], score[pos + width]);
            }
        }
        for (int i = 0, j = 0; i < match.length && j < width - 1;) {
            int pos = i * width + j;
            if (a[start + i].equals(b[start + j])) match[i++] = start + j++;
            else if (score[pos + width] >= score[pos + 1]) i++;
            else j++;
        }
    }

    // Store later occurrences as linked indices. No source line is matched twice or out of order.
    private static void alignLarge(String[] a, String[] b, int start, int end, int[] match) {
        var heads = new HashMap<String, Integer>();
        int[] next = new int[end - start];
        for (int j = end - 1; j >= start; j--) {
            Integer following = heads.put(b[j], j);
            next[j - start] = following == null ? end : following;
        }
        int cursor = start;
        for (int i = 0; i < match.length && cursor < end; i++) {
            String line = a[start + i];
            Integer index = heads.get(line);
            if (index == null) continue;
            while (index < cursor) index = next[index - start];
            if (index == end) {
                heads.remove(line);
            } else {
                match[i] = index;
                cursor = index + 1;
                heads.put(line, next[index - start]);
            }
        }
    }

    private void add(int oldLine, String a, int newLine, String b) {
        if (oldLine > 0) removed++;
        if (newLine > 0) added++;
        int i = 0, j = 0;
        do {
            int x = wrap(a, i), y = wrap(b, j);
            rows.add(new Row(oldLine, a.substring(i, x), newLine, b.substring(j, y)));
            if (x == a.length()) oldLine = 0;
            if (y == b.length()) newLine = 0;
            i = x;
            j = y;
        } while (oldLine > 0 || newLine > 0);
    }

    private static int wrap(String line, int offset) {
        int start = offset, width = 0, afterSpace = offset;
        while (offset < line.length()) {
            int cp = line.codePointAt(offset);
            width += cp >= 128 || cp == '\t' ? 2 : 1;
            if (width > COLUMNS) {
                // Keep whole English words together without losing the intervening whitespace.
                return afterSpace - start > COLUMNS / 2 && !Character.isWhitespace(cp) ? afterSpace : offset;
            }
            offset += Character.charCount(cp);
            if (Character.isWhitespace(cp)) afterSpace = offset;
        }
        return offset;
    }

    int pages() {
        return Math.max(1, Math.ceilDiv(rows.size(), PAGE_ROWS));
    }

    List<Row> pageRows(int page) {
        int first = Math.clamp(page, 0, pages() - 1) * PAGE_ROWS;
        return List.copyOf(rows.subList(first, Math.min(first + PAGE_ROWS, rows.size())));
    }

    void paint(StudioCanvas c, int page) {
        int current = Math.clamp(page, 0, pages() - 1);
        c.title("源码对照", 77, 153, 32, INK);
        c.text("相邻版本   /   只读", 235, 151, 18, GOLD);
        c.button("diff_close", "回到研究桌", 1202, 119, 163, 45, true, false);
        header(c, 76, "上一版", "−  " + removed + " 行", REMOVED);
        header(c, 730, "本版", "+  " + added + " 行", ADDED);
        int y = 214;
        var g = (Graphics2D) c.g.create();
        try {
            for (Row row : pageRows(current)) {
                draw(g, 76, y, row.oldLine(), row.oldText(), true);
                draw(g, 730, y, row.newLine(), row.newText(), false);
                y += ROW_HEIGHT;
            }
        } finally {
            g.dispose();
        }
        c.g.setColor(new Color(0xc9ab79));
        c.g.drawLine(76, 655, 1364, 655);
        if (rows.isEmpty()) {
            c.title(note, 128, 413, 25, INK);
        } else {
            c.text(note, 78, 696, 18, GOLD);
            c.text("第 " + (current + 1) + " 页  /  共 " + pages() + " 页", 782, 696, 18, INK);
            if (current > 0) c.button("diff_prev", "上一页", 1066, 669, 140, 46, false, false);
            if (current + 1 < pages()) c.button("diff_next", "下一页", 1224, 669, 140, 46, false, false);
        }
    }

    private void header(StudioCanvas c, int x, String label, String count, Color color) {
        c.text(label, x + 5, 196, 20, INK);
        if (!rows.isEmpty()) c.text(count, x + 101, 196, 18, color);
        c.g.setColor(color);
        c.g.fillRect(x, 206, 634, 3);
    }

    private static void draw(Graphics2D g, int x, int y, int number, String source, boolean old) {
        if (number == 0) return;
        g.setColor(old ? ROSE : MINT);
        g.fillRect(x, y, 634, ROW_HEIGHT - 1);
        g.setColor(old ? REMOVED : ADDED);
        g.fillRect(x, y, 4, ROW_HEIGHT - 1);
        g.setFont(GUTTER);
        String digits = Integer.toString(number);
        g.drawString(digits, x + 74 - g.getFontMetrics().stringWidth(digits), y + 22);
        g.drawString(old ? "−" : "+", x + 84, y + 22);
        String value = source.isEmpty() ? "↵" : source.replace("\t", "→ ");
        Font face = SOURCE.canDisplayUpTo(value) < 0 ? SOURCE : LOGICAL_SOURCE;
        g.setFont(face);
        if (!source.isEmpty()) g.setColor(INK);
        // Keep the source within its column with fonts whose glyphs differ from desktop metrics.
        int width = g.getFontMetrics().stringWidth(value);
        if (width > 516) g.setFont(face.deriveFont(face.getSize2D() * 516 / width));
        g.drawString(value, x + 109, y + 22);
        if (value.endsWith(" ")) {
            // A pale end marker reveals trailing spaces without introducing a mathematical dot.
            g.setColor(GOLD);
            int end = x + 109 + g.getFontMetrics().stringWidth(value);
            g.drawLine(end, y + 7, end, y + 23);
        }
    }
}
