package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.StudioDeskEntries.Entry;

import java.awt.Color;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** A paper owns its reading position and unfolded messages, independently of the PDF view. */
final class StudioDeskFeed {
    private static final Color INK = new Color(0x143e37), MUTED = new Color(0x52665c), GOLD = new Color(0x885519);
    private static final Color HONEY = new Color(0xffebba), EDGE = new Color(0xcbaf76);
    private static final int HEADER = 40, GAP = 16, ACTION = 30, ACTIVITY_GAP = 6;

    private record Row(Entry entry, StudioChatMarkdown body, StudioMessageView.Bubble bubble,
                       StudioActivityStyle.Block activity, boolean foldable, boolean open, long top) {
        int height() {
            if (activity != null) return activity.height();
            return bubble == null ? body.height() : bubble.height;
        }
        long bottom() { return top + height() + (activity != null ? ACTIVITY_GAP : HEADER + GAP); }
    }

    private final StudioMarkdownRenderer renderer = StudioMarkdownRenderer.configured().withFallback();
    private final Set<String> expanded = new HashSet<>();
    private final List<Row> rows = new ArrayList<>();
    private List<Entry> snapshot = List.of();
    private int width, requestedStep = -1;
    private double position;
    private long maximum;
    private boolean following = true, dirty, english;
    private String focus = "", jump = "";

    void scroll(double offset) {
        if (!Double.isFinite(offset) || offset == 0 || maximum == 0) return;
        seek(position - offset * 84);
    }

    private void seek(double pixel) {
        requestedStep = -1;
        jump = "";
        position = Math.clamp(pixel, 0, maximum);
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

    private void layout(StudioCanvas c, List<Entry> entries, int w) {
        boolean sameLanguage = english == c.language.english();
        if (!dirty && sameLanguage && width == w && snapshot.equals(entries)) return;
        // Receipts can be inserted above an older message. Keep that message at its screen pixel.
        int first = firstVisible();
        Row anchor = following || first >= rows.size() ? null : rows.get(first);
        var previous = new HashMap<String, Row>();
        if (sameLanguage && width == w) for (var row : rows) previous.put(row.entry.id(), row);
        rows.clear();
        long top = 6;
        for (var entry : entries) {
            var old = previous.get(entry.id());
            boolean open = expanded.contains(entry.id());
            Row row;
            if (old != null && old.entry.player() == entry.player() && old.entry.text().equals(entry.text())
                    && old.open == open) {
                row = new Row(entry, old.body, old.bubble, old.activity, old.foldable, open, top);
            } else if (!entry.player() && (entry.id().startsWith("activity:") || entry.id().equals("live"))) {
                row = activity(c, entry, w, open, top);
            } else {
                int available = entry.player() ? StudioMessageView.questionWidth(w)
                        : Math.max(1, w - StudioMessageView.LEFT - StudioMessageView.RIGHT);
                String preview = preview(entry.text(), c.metrics(21), available);
                String source = preview == null || open ? entry.text() : preview;
                var bubble = entry.player() ? new StudioMessageView.Bubble(source, c.g.getFontRenderContext(), w) : null;
                var body = entry.player() ? null : renderer.layout(c, source, available);
                row = new Row(entry, body, bubble, null, preview != null, open, top);
            }
            if (anchor != null && entry.id().equals(anchor.entry.id())) position += top - anchor.top;
            rows.add(row);
            top = row.bottom();
        }
        width = w;
        english = c.language.english();
        dirty = false;
        snapshot = List.copyOf(entries);
    }

    // Progress callbacks have no separate header. Keep even short, successive tool calls individually readable.
    private static Row activity(StudioCanvas c, Entry entry, int width, boolean open, long top) {
        int available = width - StudioMessageView.LEFT - StudioMessageView.RIGHT - timeColumn(c, entry);
        String preview = preview(entry.text(), c.metrics(StudioActivityStyle.TOOL),
                Math.max(1, available - StudioActivityStyle.GUTTER));
        var block = StudioActivityStyle.layout(c, preview == null ? entry.text() : preview, Math.max(1, available));
        // Leave the model's public explanations visible, including the last line of a long summary.
        boolean foldable = preview != null && !block.model();
        if (foldable) {
            int button = c.width(c.tr("ui.deskFeed.expand"), 17) + 30;
            block = StudioActivityStyle.layout(c, open ? entry.text() : preview, Math.max(1, available - button));
        } else if (preview != null) {
            block = StudioActivityStyle.layout(c, entry.text(), Math.max(1, available));
        }
        return new Row(entry, null, null, block, foldable, open, top);
    }

    private static int timeColumn(StudioCanvas c, Entry entry) {
        return entry.time().isEmpty() ? 0 : c.width("00-00 00:00:00", 15) + 12;
    }

    private void navigate(int height) {
        maximum = Math.max(0, bottom() - height);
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
        paint(c, entries, x, y, width, height, null);
    }

    private long bottom() { return rows.isEmpty() ? 0 : rows.getLast().bottom(); }

    void paint(StudioCanvas c, List<Entry> entries, int x, int y, int width, int height,
               StudioInlineQuestions.Panel inline) {
        if (width <= 0 || height <= 0) return;
        layout(c, entries, width);
        navigate(height - (inline == null ? 0 : inline.height()));
        Graphics2D original = c.g;
        c.g = (Graphics2D) original.create();
        try {
            c.g.clipRect(x, y, width, height);
            for (int i = firstVisible(); i < rows.size(); i++) {
                Row row = rows.get(i);
                int at = (int) (y + row.top - Math.round(position));
                if (at >= y + height) break;
                paintRow(c, row, i, x, at);
            }
            if (inline != null && bottom() - Math.round(position) < height)
                inline.paint(c, x + StudioMessageView.LEFT, (int) (y + bottom() - Math.round(position)),
                        width - StudioMessageView.LEFT - StudioMessageView.RIGHT);
            StudioMessageView.scroll(c, new Rectangle(x, y, width, height), position, maximum,
                    "desk_latest", this, this::seek);
        } finally {
            c.g.dispose();
            c.g = original;
        }
    }

    private void paintRow(StudioCanvas c, Row row, int index, int x, int y) {
        Entry entry = row.entry;
        int left = x + StudioMessageView.LEFT, end = x + width - StudioMessageView.RIGHT, right = end;
        boolean selected = entry.id().equals(focus);
        if (selected) {
            c.g.setColor(HONEY);
            int extra = row.activity == null ? HEADER + 7 : ACTIVITY_GAP;
            c.g.fillRoundRect(x + 3, y, right - x + 2, row.height() + extra, 18, 18);
        }
        if (row.activity != null) {
            if (index == 0 || rows.get(index - 1).entry.step() != entry.step()) {
                c.text(c.format("deskLog.step", "step", entry.step()), x + 3, y + 21, 15, GOLD);
            }
            c.text(entry.time(), right - c.width(entry.time(), 15), y + 21, 15, MUTED);
            if (row.foldable) action(c, "desk_toggle_" + index, row.open ? c.tr("ui.calendarView.close") : c.tr("ui.deskFeed.expand"),
                    right - timeColumn(c, entry), y);
            row.activity.paint(c, left, y);
            return;
        }
        String title = entry.title();
        int label = left;
        String assistant = c.tr("caption.birthday.laevateinn");
        if (!entry.player() && entry.id().startsWith("reply:") && title.startsWith(assistant)) {
            StudioMessageView.assistant(c, left, y + 18);
            label += c.width(assistant, 22) + 12;
            title = title.substring(assistant.length()).stripLeading();
        } else if (!entry.player()) {
            c.g.setColor(EDGE);
            c.g.fillRoundRect(x + 22, y + 9, 3, 20, 3, 3);
        }
        if (row.foldable) {
            right = action(c, "desk_toggle_" + index, row.open ? c.tr("ui.calendarView.close") : c.tr("ui.deskFeed.expand"), right, y + 4);
        }
        // Several adjacent receipts may refer to one PDF. Keep its first fully visible link.
        if (entry.version() > 0 && c.find("desk_version_" + entry.version()) == null) {
            right = action(c, "desk_version_" + entry.version(), c.tr("caption.accountActions.line") + entry.version() + c.tr("ui.deskFeed.pdfVersion"), right, y + 4);
        }
        if (!entry.replyId().isEmpty()) {
            right = action(c, "desk_reply_" + index, c.tr("ui.deskFeed.lookingAtTheResponses"), right, y + 4);
        }
        int time = right - c.width(entry.time(), 15);
        c.text(entry.time(), time, y + 25, 15, MUTED);
        if (entry.player()) label = Math.max(left, time - 20 - c.width(title, 18));
        c.lines(title, label, y + 26, time - label - 14, 18, 1, selected ? GOLD : INK);
        if (row.bubble != null) row.bubble.paint(c.g, end, y + HEADER);
        else row.body.paint(c, left, y + HEADER);
    }

    private static int action(StudioCanvas c, String id, String label, int right, int top) {
        int w = c.width(label, 17) + 22, left = right - w;
        if (c.g.getClipBounds().contains(left, top, w, ACTION)) {
            StudioMessageComposer.chip(c, id, label, left, top, w, ACTION, false, false);
        }
        return left - 8;
    }
}
