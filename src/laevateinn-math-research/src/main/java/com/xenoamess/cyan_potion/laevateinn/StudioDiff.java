package com.xenoamess.cyan_potion.laevateinn;

import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.font.TextLayout;
import java.awt.geom.AffineTransform;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;

/** Read-only, side-by-side source changes. Each displayed number refers to the original file. */
final class StudioDiff {
    private static final int PAGE_ROWS = 14, ROW_HEIGHT = 31, COLUMNS = 37;
    private static final int MAX_SOURCE = 4_000_000, MAX_LINES = 100_000;
    private static final int MAX_CELLS = 1_500_000;
    private static final Pattern SYMBOL = Pattern.compile("\\X");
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
    // A wrapped fragment has at most COLUMNS displayed UTF-16 units, including expanded tabs.
    private record Fragment(Row row, long oldMask, long newMask) {}
    private int detailBudget = MAX_CELLS;
    private final List<Fragment> rows = new ArrayList<>();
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
        int cursor = start, matched = 0;
        for (int i = 0; i < match.length && cursor < end; i++) {
            String line = a[start + i];
            Integer index = heads.get(line);
            if (index == null) continue;
            while (index < cursor) index = next[index - start];
            if (index == end) {
                heads.remove(line);
            } else {
                match[i] = index;
                matched++;
                cursor = index + 1;
                heads.put(line, next[index - start]);
            }
        }
        if (matched == Math.min(match.length, end - start)) return;

        // Greedy alignment can follow a relocated opening paragraph to the end and
        // miss the entire unchanged body. Pair equal lines by occurrence number,
        // then retain the longer monotone alignment. Time O(n log n), space O(n).
        for (int j = end - 1; j >= start; j--) heads.put(b[j], j);
        int[] position = new int[match.length], previous = new int[match.length], tails = new int[match.length];
        int size = 0;
        for (int i = 0; i < match.length; i++) {
            String line = a[start + i];
            int index = heads.getOrDefault(line, end);
            if (index == end) continue;
            heads.put(line, next[index - start]);
            int lo = 0, hi = size;
            while (lo < hi) {
                int mid = (lo + hi) >>> 1;
                if (position[tails[mid]] < index) lo = mid + 1;
                else hi = mid;
            }
            position[i] = index;
            previous[i] = lo == 0 ? -1 : tails[lo - 1];
            tails[lo] = i;
            if (lo == size) size++;
        }
        if (size > matched) {
            Arrays.fill(match, -1);
            for (int i = tails[size - 1]; i != -1; i = previous[i]) match[i] = position[i];
        }
    }

    private void add(int oldLine, String a, int newLine, String b) {
        if (oldLine > 0) removed++;
        if (newLine > 0) added++;
        // Compare before wrapping so a one-symbol insertion does not tint every following row.
        int left = 0, rightA = a.length(), rightB = b.length();
        while (left < rightA && left < rightB && a.codePointAt(left) == b.codePointAt(left)) {
            left += Character.charCount(a.codePointAt(left));
        }
        while (rightA > left && rightB > left && a.codePointBefore(rightA) == b.codePointBefore(rightB)) {
            int width = Character.charCount(a.codePointBefore(rightA));
            rightA -= width;
            rightB -= width;
        }
        // A change to a combining mark also changes its base, for example x-hat versus x-dot.
        while (left > 0 && (left < a.length() && isMark(a.codePointAt(left))
                || left < b.length() && isMark(b.codePointAt(left)))) {
            left = a.offsetByCodePoints(left, -1);
        }
        while (rightA < a.length() && isMark(a.codePointAt(rightA))) {
            int width = Character.charCount(a.codePointAt(rightA));
            rightA += width;
            rightB += width;
        }
        var oldChanges = new BitSet();
        var newChanges = new BitSet();
        if (oldLine > 0 && newLine > 0) {
            oldChanges.set(left, rightA);
            newChanges.set(left, rightB);
            separateEdits(a, b, left, rightA, rightB, oldChanges, newChanges);
        }
        int i = 0, j = 0;
        do {
            int x = wrap(a, i), y = wrap(b, j);
            var row = new Row(oldLine, a.substring(i, x), newLine, b.substring(j, y));
            rows.add(new Fragment(row, mask(a, i, x, oldChanges), mask(b, j, y, newChanges)));
            if (x == a.length()) oldLine = 0;
            if (y == b.length()) newLine = 0;
            i = x;
            j = y;
        } while (oldLine > 0 || newLine > 0);
    }

    // Only refine short replacements. A whole manuscript must not trigger an unbounded
    // series of symbol comparisons. Longer edits keep the common prefix and suffix.
    private void separateEdits(String a, String b, int left, int rightA, int rightB, BitSet old, BitSet revised) {
        int n = rightA - left, m = rightB - left;
        if (n < 2 || m < 2 || n > 512 || m > 512 || (n + 1) * (m + 1) > detailBudget) return;
        detailBudget -= (n + 1) * (m + 1);
        String[] before = symbols(a, left, rightA), after = symbols(b, left, rightB);
        int[] match = new int[before.length];
        Arrays.fill(match, -1);
        align(before, after, 0, after.length, match);
        int i = left, j = left, next = 0;
        for (int k = 0; k < before.length; k++) {
            int width = before[k].length();
            if (match[k] >= 0) {
                while (next < match[k]) j += after[next++].length();
                old.clear(i, i + width);
                revised.clear(j, j + width);
            }
            i += width;
        }
    }

    private static String[] symbols(String text, int from, int to) {
        return SYMBOL.matcher(text).region(from, to).results().map(MatchResult::group).toArray(String[]::new);
    }

    private static long mask(String text, int from, int to, BitSet changes) {
        long bits = 0;
        int offset = 0;
        for (int i = from; i < to; i++) {
            boolean tab = text.charAt(i) == '\t';
            if (changes.get(i)) bits |= (tab ? 3L : 1L) << offset;
            offset += tab ? 2 : 1;
        }
        return bits;
    }

    private static int wrap(String line, int offset) {
        int start = offset, width = 0, afterSpace = offset;
        while (offset < line.length()) {
            int cp = line.codePointAt(offset);
            width += cp >= 128 || cp == '\t' ? 2 : 1;
            if (width > COLUMNS) {
                // Keep whole English words together without losing the intervening whitespace.
                int split = afterSpace - start > COLUMNS / 2 && !Character.isWhitespace(cp) ? afterSpace : offset;
                // A hat, dot or negation overlay belongs to the preceding mathematical symbol.
                int boundary = split;
                while (boundary > start && isMark(line.codePointAt(boundary))) {
                    boundary = line.offsetByCodePoints(boundary, -1);
                }
                return boundary > start ? boundary : split; // Bound even a line of only combining marks.
            }
            offset += Character.charCount(cp);
            if (Character.isWhitespace(cp)) afterSpace = offset;
        }
        return offset;
    }

    private static boolean isMark(int cp) {
        return switch (Character.getType(cp)) {
            case Character.NON_SPACING_MARK, Character.ENCLOSING_MARK, Character.COMBINING_SPACING_MARK -> true;
            default -> false;
        };
    }

    int pages() {
        return Math.max(1, Math.ceilDiv(rows.size(), PAGE_ROWS));
    }

    private List<Fragment> fragments(int page) {
        int first = Math.clamp(page, 0, pages() - 1) * PAGE_ROWS;
        return rows.subList(first, Math.min(first + PAGE_ROWS, rows.size()));
    }

    List<Row> pageRows(int page) {
        return fragments(page).stream().map(Fragment::row).toList();
    }

    void paint(StudioCanvas c, int page) {
        int current = Math.clamp(page, 0, pages() - 1);
        c.title(c.tr("ui.diff.sourceCodeComparison"), 77, 153, 32, INK);
        c.text(c.tr("ui.diff.neighboringVersionsReadOnly"), 235, 151, 18, GOLD);
        if (!rows.isEmpty()) c.text(c.tr("ui.diff.theScopeOfChangesWithin"), 493, 151, 18, INK);
        c.button("diff_close", c.tr("ui.diff.backToTheDesk"), 1202, 119, 163, 45, true, false);
        header(c, 76, c.tr("ui.desk.previousVersion"), "−  " + removed + c.tr("ui.diff.lines"), REMOVED);
        header(c, 730, c.tr("ui.diff.thisVersion"), "+  " + added + c.tr("ui.diff.lines"), ADDED);
        int y = 214;
        var g = (Graphics2D) c.g.create();
        try {
            for (Fragment f : fragments(current)) {
                Row row = f.row;
                draw(g, 76, y, row.oldLine(), row.oldText(), true, f.oldMask);
                draw(g, 730, y, row.newLine(), row.newText(), false, f.newMask);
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
            c.text(c.tr("caption.accountActions.line") + (current + 1) + c.tr("ui.diff.pagesTotalPages") + pages() + c.tr("caption.chat.pages"), 782, 696, 18, INK);
            if (current > 0) c.button("diff_prev", c.tr("ui.accounts.prev"), 1066, 669, 140, 46, false, false);
            if (current + 1 < pages()) c.button("diff_next", c.tr("ui.accounts.next"), 1224, 669, 140, 46, false, false);
        }
    }

    private void header(StudioCanvas c, int x, String label, String count, Color color) {
        c.text(label, x + 5, 196, 20, INK);
        if (!rows.isEmpty()) c.text(count, x + 101, 196, 18, color);
        c.g.setColor(color);
        c.g.fillRect(x, 206, 634, 3);
    }

    private static void draw(Graphics2D g, int x, int y, int number, String source, boolean old, long mask) {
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
        if (mask != 0) {
            var layout = new TextLayout(value, g.getFont(), g.getFontRenderContext());
            var origin = AffineTransform.getTranslateInstance(x + 109, y + 22);
            g.setColor(old ? new Color(0xf2b398) : new Color(0x94d4b1));
            while (mask != 0) {
                int start = Long.numberOfTrailingZeros(mask);
                int end = start + Long.numberOfTrailingZeros(~(mask >>> start));
                g.fill(origin.createTransformedShape(layout.getLogicalHighlightShape(start, end)));
                mask &= -1L << end;
            }
            g.setColor(INK);
            layout.draw(g, x + 109, y + 22);
        } else {
            g.drawString(value, x + 109, y + 22);
        }
        if (value.endsWith(" ")) {
            // A pale end marker reveals trailing spaces without introducing a mathematical dot.
            g.setColor(GOLD);
            int end = x + 109 + g.getFontMetrics().stringWidth(value);
            g.drawLine(end, y + 7, end, y + 23);
        }
    }
}
