package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.StudioDeskEntries.Entry;

import java.awt.Color;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** A paper owns its reading position and unfolded messages, independently of the PDF view. */
final class StudioDeskFeed {
    private static final Color INK = new Color(0x143e37), MUTED = new Color(0x52665c), GOLD = new Color(0x885519);
    private static final Color JADE = new Color(0xe1eee3), HONEY = new Color(0xffebba), EDGE = new Color(0xcbaf76);
    private static final Color PAPER = new Color(0xfffcf0), THUMB = new Color(0x704c776b, true);
    private static final int HEADER = 40, GAP = 16, ACTION = 30;

    private record Row(Entry entry, StudioChatMarkdown body, boolean foldable, boolean open, long top) {
        long bottom() { return top + HEADER + body.height() + GAP; }
    }

    private final StudioMarkdownRenderer renderer = StudioMarkdownRenderer.configured().withFallback();
    private final Set<String> expanded = new HashSet<>();
    private final List<Row> rows = new ArrayList<>();
    private List<Entry> snapshot = List.of();
    private int width, requestedStep = -1;
    private double position;
    private long maximum;
    private boolean following = true, dirty;
    private String focus = "", jump = "";

    void scroll(double offset) {
        if (!Double.isFinite(offset) || offset == 0 || maximum == 0) return;
        position = Math.clamp(position - offset * 84, 0, maximum);
        following = position == maximum;
        focus = "";
    }

    void latest() {
        requestedStep = -1;
        focus = jump = "";
        following = true;
        position = maximum;
    }

    void locate(int step) {
        focus = jump = "";
        requestedStep = step;
    }

    void reply(int index) {
        if (index >= 0 && index < rows.size()) jump = rows.get(index).entry.replyId();
    }

    void toggle(int index) {
        if (index < 0 || index >= rows.size() || !rows.get(index).foldable) return;
        String id = rows.get(index).entry.id();
        if (expanded.add(id)) jump = id;
        else expanded.remove(id);
        dirty = true;
    }

    // Only measure enough source for a folded preview. Large tool logs are parsed in full on demand.
    private static String preview(String text, FontMetrics metrics, int width) {
        int lines = 1, used = 0, end = 0;
        for (int i = 0; i < text.length();) {
            int cp = text.codePointAt(i);
            boolean newline = cp == '\n' || cp == '\r' || cp == 0x2028 || cp == 0x2029;
            int advance = newline ? 0 : metrics.charWidth(cp);
            if (newline || used + advance > width) {
                if (++lines == 3) end = i;
                if (lines > 5) return text.substring(0, end).stripTrailing() + "…";
                used = 0;
            }
            used += advance;
            i += Character.charCount(cp);
            if (cp == '\r' && i < text.length() && text.charAt(i) == '\n') i++;
        }
        return null;
    }

    private int firstVisible() {
        int lo = 0, hi = rows.size();
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (rows.get(mid).bottom() <= Math.round(position)) lo = mid + 1;
            else hi = mid;
        }
        return lo;
    }

    private static int inset(Entry entry, int width) {
        return entry.player() ? width / 8 : 24;
    }

    private void layout(StudioCanvas c, List<Entry> entries, int w) {
        if (!dirty && width == w && snapshot.equals(entries)) return;
        // Receipts can be inserted above an older message. Keep that message at its screen pixel.
        Row anchor = following || rows.isEmpty() ? null : rows.get(firstVisible());
        var previous = new HashMap<String, Row>();
        if (width == w) for (var row : rows) previous.put(row.entry.id(), row);
        rows.clear();
        long top = 6;
        for (var entry : entries) {
            var old = previous.get(entry.id());
            boolean open = expanded.contains(entry.id());
            Row row;
            if (old != null && old.entry.player() == entry.player() && old.entry.text().equals(entry.text())
                    && old.open == open) {
                row = new Row(entry, old.body, old.foldable, open, top);
            } else {
                int available = w - inset(entry, w) - 28;
                String preview = preview(entry.text(), c.metrics(21), available);
                String source = preview == null || open ? entry.text() : preview;
                row = new Row(entry, renderer.layout(c, source, available), preview != null, open, top);
            }
            if (anchor != null && entry.id().equals(anchor.entry.id())) position += top - anchor.top;
            rows.add(row);
            top = row.bottom();
        }
        width = w;
        dirty = false;
        snapshot = List.copyOf(entries);
    }

    private void navigate(int height) {
        maximum = rows.isEmpty() ? 0 : Math.max(0, rows.getLast().bottom() - height);
        if (requestedStep >= 0) {
            // Use the latest visit after a revision. The original topic always starts the timeline.
            for (Row row : rows) {
                if (row.entry.step() != requestedStep || row.entry.player()) continue;
                jump = row.entry.id();
                if (requestedStep == 0) break;
            }
            requestedStep = -1;
        }
        if (!jump.isEmpty()) {
            for (Row row : rows) {
                if (!row.entry.id().equals(jump)) continue;
                position = row.top - 6;
                following = false;
                focus = jump;
                break;
            }
            jump = "";
        }
        position = following ? maximum : Math.clamp(position, 0, maximum);
        if (position == maximum) following = true;
    }

    void paint(StudioCanvas c, List<Entry> entries, int x, int y, int width, int height) {
        if (width <= 0 || height <= 0) return;
        layout(c, entries, width);
        navigate(height);
        Graphics2D original = c.g;
        c.g = (Graphics2D) original.create();
        try {
            c.g.clipRect(x, y, width, height);
            boolean latest = !following && height > 42 && c.g.getClipBounds().contains(
                    x + width - 129, y + height - 37, 110, 32);
            if (latest) c.button("desk_latest", "回到最新", x + width - 129, y + height - 37, 110, 32, false, false);
            int view = latest ? height - 42 : height;
            if (maximum > 0) {
                int thumb = (int) Math.max(26, (long) view * view / (maximum + height));
                int at = (int) Math.round(position * (view - thumb) / maximum);
                c.g.setColor(THUMB);
                c.g.fillRoundRect(x + width - 7, y + at, 5, thumb, 5, 5);
            }
            c.g.clipRect(x, y, width, view);
            for (int i = firstVisible(); i < rows.size(); i++) {
                Row row = rows.get(i);
                int at = (int) (y + row.top - Math.round(position));
                if (at >= y + view) break;
                paintRow(c, row, i, x, at);
            }
        } finally {
            c.g.dispose();
            c.g = original;
        }
    }

    private void paintRow(StudioCanvas c, Row row, int index, int x, int y) {
        Entry entry = row.entry;
        int left = x + inset(entry, width), right = x + width - 26;
        boolean selected = entry.id().equals(focus);
        if (entry.player() || selected) {
            c.g.setColor(selected ? HONEY : JADE);
            c.g.fillRoundRect(left - 12, y, right - left + 22, HEADER + row.body.height() + 7, 18, 18);
        } else {
            c.g.setColor(EDGE);
            c.g.fillRoundRect(left - 14, y + 9, 3, 20, 3, 3);
        }
        if (row.foldable) {
            String label = row.open ? "收起" : "展开";
            right = action(c, "desk_toggle_" + index, label, right, y + 4);
        }
        // Several adjacent receipts may refer to one PDF. Keep its first fully visible link.
        if (entry.version() > 0 && c.find("desk_version_" + entry.version()) == null) {
            right = action(c, "desk_version_" + entry.version(), "第 " + entry.version() + " 版 PDF", right, y + 4);
        }
        if (!entry.replyId().isEmpty()) {
            right = action(c, "desk_reply_" + index, "看回应", right, y + 4);
        }
        int time = right - c.width(entry.time(), 15);
        c.text(entry.time(), time, y + 25, 15, MUTED);
        c.lines(entry.title(), left, y + 26, time - left - 20, 18, 1, selected ? GOLD : INK);
        row.body.paint(c, left, y + HEADER);
    }

    private static int action(StudioCanvas c, String id, String label, int right, int top) {
        int w = c.width(label, 16) + 22, left = right - w;
        if (c.g.getClipBounds().contains(left, top, w, ACTION)) {
            c.area(id, left, top, w, ACTION, false);
            c.g.setColor(c.hovered(id) ? HONEY : PAPER);
            c.g.fillRoundRect(left, top, w, ACTION, 14, 14);
            c.g.setColor(EDGE);
            c.g.drawRoundRect(left, top, w - 1, ACTION - 1, 14, 14);
            c.text(label, left + 11, top + 21, 16, INK);
        }
        return left - 8;
    }
}
