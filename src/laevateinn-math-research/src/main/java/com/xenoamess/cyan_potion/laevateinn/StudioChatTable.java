package com.xenoamess.cyan_potion.laevateinn;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.font.FontRenderContext;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** Pipe tables share the chat's inline styles, wrapping, hit testing and selection rendering. */
record StudioChatTable(List<Align> columns, List<List<StudioChatMarkdown.Inline>> rows) {
    enum Align { LEFT, CENTER, RIGHT }

    private static final Pattern RULE = Pattern.compile(":?-{3,}:?");
    private static final Color HEAD = new Color(0xdce9db), RULE_INK = new Color(0x759b89);
    private static final Color PAPER = new Color(0xfffbee), STRIPE = new Color(0xf4f4e6);
    private static final Color GRID = new Color(0xc1c9b2);
    private static final int PAD = 6, MIN_COLUMN = 28 + 2 * PAD;

    static StudioChatTable parse(List<String> lines, int first) {
        if (first + 1 >= lines.size() || !lines.get(first).contains("|") || !lines.get(first + 1).contains("---")) {
            return null;
        }
        var rule = split(lines.get(first + 1).strip());
        if (rule.isEmpty()) return null;
        var columns = new ArrayList<Align>();
        for (String cell : rule) {
            if (!RULE.matcher(cell).matches()) return null;
            columns.add(!cell.endsWith(":") ? Align.LEFT : cell.startsWith(":") ? Align.CENTER : Align.RIGHT);
        }
        var header = split(lines.get(first).strip());
        if (header.size() != columns.size()) return null;
        var rows = new ArrayList<List<StudioChatMarkdown.Inline>>();
        rows.add(header.stream().map(StudioChatMarkdown::inline).toList());
        for (int i = first + 2; i < lines.size(); i++) {
            String line = lines.get(i).strip();
            if (line.startsWith("```") || line.startsWith("~~~")) break;
            var fields = split(line);
            // Leave excess columns as an ordinary line rather than losing their contents.
            if (fields.isEmpty() || fields.size() > columns.size()) break;
            rows.add(fields.stream().map(StudioChatMarkdown::inline).toList());
        }
        return new StudioChatTable(columns, rows);
    }

    // Ignore pipes inside code and math. Unescape a literal pipe only inside a recognized table.
    private static List<String> split(String line) {
        if (!line.contains("|")) return List.of();
        var fields = new ArrayList<String>();
        var cell = new StringBuilder();
        boolean pipe = false;
        for (int i = 0; i < line.length();) {
            char ch = line.charAt(i);
            if (ch == '|') {
                if (i > 0) fields.add(cell.toString().strip());
                cell.setLength(0);
                pipe = true;
                i++;
                continue;
            }
            int next = i + 1;
            if (ch == '`') {
                while (next < line.length() && line.charAt(next) == '`') next++;
                int close = StudioChatMarkdown.closingCode(line, next, next - i);
                next = close < 0 ? line.length() : close + next - i;
            } else if (ch == '$' || line.startsWith("\\(", i) || line.startsWith("\\[", i)) {
                String end = ch == '$' ? line.startsWith("$$", i) ? "$$" : "$"
                        : line.charAt(next) == '(' ? "\\)" : "\\]";
                int close = StudioChatMarkdown.closing(line, i + end.length(), end);
                if (close >= 0 && !(end.equals("$") && close + 1 < line.length()
                        && Character.isDigit(line.charAt(close + 1)))) next = close + end.length();
            } else if (ch == '\\' && next < line.length()) {
                if (line.charAt(next) == '|') i++;
                next++;
            }
            cell.append(line, i, next);
            i = next;
        }
        if (!pipe) return List.of();
        if (!cell.isEmpty()) fields.add(cell.toString().strip());
        return fields;
    }

    List<Band> layout(FontRenderContext context, int width, StringBuilder text) {
        // When even one glyph per column can't fit, stack the fields in reading order.
        boolean stack = width / columns.size() < MIN_COLUMN;
        int[] edges = stack ? new int[]{width} : widths(context, width);
        for (int c = 1; c < edges.length; c++) edges[c] += edges[c - 1];
        var result = new ArrayList<Band>();
        for (int r = 0; r < rows.size(); r++) {
            if (r > 0) text.append('\n');
            var row = rows.get(r);
            var cells = new ArrayList<Cell>();
            int left = 0, height = 0;
            for (int c = 0; c < row.size(); c++) {
                if (c > 0) text.append('\t');
                var value = row.get(c);
                int w = edges[stack ? 0 : c] - left;
                int pad = Math.min(PAD, Math.max(0, (w - 28) / 2));
                var content = new StudioChatMarkdown(context, value, w - 2 * pad, r == 0, columns.get(c));
                var cell = new Cell(content, left, w, pad, text.length(), value.text().length());
                text.append(value.text());
                if (stack) result.add(new Band(r, List.of(cell), edges, content.height() + 2 * PAD));
                else {
                    cells.add(cell);
                    left += w;
                    height = Math.max(height, content.height());
                }
            }
            if (!stack) result.add(new Band(r, cells, edges, height + 2 * PAD));
        }
        return result;
    }

    // Fit the headings first, then let short columns finish before long ones take the rest.
    private int[] widths(FontRenderContext context, int width) {
        int[] sizes = new int[columns.size()], demand = new int[columns.size()];
        int free = width - MIN_COLUMN * sizes.length;
        for (int r = 0; r < rows.size(); r++) {
            var row = rows.get(r);
            for (int c = 0; c < row.size(); c++) {
                if (r == 0) sizes[c] = MIN_COLUMN;
                int preferred = row.get(c).preferredWidth(context, r == 0) + 2 * PAD;
                demand[c] = Math.max(demand[c], Math.min(width, preferred));
            }
            if (r == 0) free = grow(sizes, demand, free);
            if (free == 0) break;
        }
        int extra = grow(sizes, demand, free);
        for (int c = 0; c < sizes.length; c++) {
            sizes[c] += extra / sizes.length + (c < extra % sizes.length ? 1 : 0);
        }
        return sizes;
    }

    private static int grow(int[] sizes, int[] demand, int free) {
        while (free > 0) {
            int pending = 0;
            for (int c = 0; c < sizes.length; c++) if (demand[c] > sizes[c]) pending++;
            if (pending == 0) break;
            int share = Math.max(1, free / pending);
            for (int c = 0; c < sizes.length && free > 0; c++) {
                if (demand[c] <= sizes[c]) continue;
                int grant = Math.min(Math.min(free, share), demand[c] - sizes[c]);
                sizes[c] += grant;
                free -= grant;
            }
        }
        return free;
    }

    private record Cell(StudioChatMarkdown content, int left, int width, int pad, int offset, int length) {
        int relative(int index) { return Math.clamp(index - offset, 0, length); }
    }

    record Band(int index, List<Cell> cells, int[] edges, int height) {
        int offsetAt(int x, int y) {
            for (var cell : cells) {
                if (x < cell.left + cell.width) {
                    int top = (height - cell.content.height()) / 2;
                    int dy = Math.clamp(y - top, 0, cell.content.height() - 1);
                    return cell.offset + cell.content.offsetAt(x - cell.left - cell.pad, dy);
                }
            }
            var last = cells.getLast();
            return last.offset + last.length;
        }

        void paint(Graphics2D g, int top, int start, int end) {
            int width = edges[edges.length - 1];
            g.setColor(index == 0 ? HEAD : index % 2 == 1 ? PAPER : STRIPE);
            g.fillRect(0, top, width, height);
            g.setColor(GRID);
            // A streaming row may not yet have any text in its remaining columns.
            g.fillRect(0, top, 1, height);
            for (int edge : edges) g.fillRect(Math.min(edge, width - 1), top, 1, height);
            for (var cell : cells) {
                cell.content.paint(g, cell.left + cell.pad, top + (height - cell.content.height()) / 2,
                        cell.relative(start), cell.relative(end));
            }
            if (index == 0) {
                g.setColor(RULE_INK);
                g.fillRect(0, top, width, 1);
            }
            int stroke = index == 0 ? 2 : 1;
            g.fillRect(0, top + height - stroke, width, stroke);
        }
    }
}
