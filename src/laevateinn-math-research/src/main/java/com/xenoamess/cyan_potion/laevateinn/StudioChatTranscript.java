package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.inference.ChatTurns.Turn;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.font.FontRenderContext;
import java.awt.font.LineBreakMeasurer;
import java.awt.font.TextLayout;
import java.awt.geom.Path2D;
import java.text.BreakIterator;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.IntFunction;
import java.util.function.IntPredicate;

/** One scroll position and layout cache per open chat. Coordinates match the logical studio canvas. */
final class StudioChatTranscript {
    private static final Rectangle VIEW = new Rectangle(60, 145, 768, 493);
    private static final Rectangle LATEST = new Rectangle(782, 594, 36, 36);
    private static final int RIGHT = 773, TEXT_X = 112, REPLY_WIDTH = RIGHT - TEXT_X;
    private static final int COPY_X = TEXT_X - 5, ACTION_WIDTH = 76, ACTION_HEIGHT = 32;
    private static final Color INK = new Color(0x14443b), MUTED = new Color(0x526e63), GOLD = new Color(0xf3cd80);
    private static final Color SHADE = new Color(0x251e3020, true);
    private static final Font BODY = font();

    private static Font font() {
        for (var face : List.of("Microsoft YaHei", "Noto Sans CJK SC")) {
            var font = new Font(face, Font.PLAIN, 21);
            if (!font.getFamily().equals(Font.DIALOG) && font.canDisplay('数')) return font;
        }
        return new Font(Font.DIALOG, Font.PLAIN, 21);
    }

    static TextLayout questionLine(String line, LineBreakMeasurer measure, int width) {
        int start = measure.getPosition();
        var layout = measure.nextLayout(width);
        int end = measure.getPosition();
        if (end == line.length()) return layout;
        // When no glyph fits, the JDK may advance by one UTF-16 unit. Keep the entire code point.
        int split = Character.isSurrogatePair(line.charAt(end - 1), line.charAt(end))
                ? (end - 1 == start ? end + 1 : end - 1)
                : StudioOpeningPages.keepClosingPhrase(line, start, end);
        if (split == end) return layout;
        measure.setPosition(start);
        return measure.nextLayout(split > end ? Float.MAX_VALUE : width, split, false);
    }

    private static final class Bubble {
        final List<TextLayout> lines = new ArrayList<>();
        final int width, height;

        Bubble(String text, FontRenderContext context) {
            int longest = 24;
            for (String line : text.split("\\R", -1)) {
                if (line.isEmpty()) {
                    lines.add(null);
                    continue;
                }
                var chars = StudioCard.styled(BODY, line).getIterator();
                var measure = new LineBreakMeasurer(chars, BreakIterator.getLineInstance(Locale.CHINESE), context);
                while (measure.getPosition() < chars.getEndIndex()) {
                    var layout = questionLine(line, measure, 504);
                    lines.add(layout);
                    longest = Math.max(longest, (int) Math.ceil(layout.getVisibleAdvance()));
                }
            }
            width = longest + 40;
            height = 20 + 32 * lines.size();
        }

        void paint(Graphics2D g, int y) {
            int x = RIGHT - width;
            g.setColor(SHADE);
            g.fillRoundRect(x, y + 2, width, height, 32, 32);
            g.setPaint(new GradientPaint(x, y, new Color(0x226258), RIGHT, y + height, INK));
            g.fillRoundRect(x, y, width, height, 32, 32);
            g.setColor(Color.WHITE);
            int first = Math.max(0, (VIEW.y - y - 10) / 32);
            for (int i = first; i < lines.size(); i++) {
                int baseline = y + 34 + i * 32;
                if (baseline - 30 >= VIEW.y + VIEW.height) break;
                var line = lines.get(i);
                if (line != null) line.draw(g, x + 20, baseline);
            }
        }
    }

    private record Pair(Bubble bubble, StudioChatMarkdown answer) {
        int answerY() { return bubble.height + 56; }
        int footerY() { return answerY() + (answer == null ? 0 : answer.height() + 4); }
        int height() { return footerY() + 50; }
    }

    // Cumulative heights locate the visible rows without walking the whole transcript
    // on every frame, mouse drag or streaming update.
    private record Row(Pair pair, long bottom) {}

    record ReadingProgress(String page, String detail) {}

    // Look these up for visible rows only. A pending reply can gain a time or activity without reflow.
    record Details(IntFunction<List<String>> sources, IntPredicate searched, IntFunction<StudioDialogue.TurnTimes> times,
                   IntPredicate hasActivity, ReadingProgress reading) {}

    private final StudioMarkdownRenderer renderer;
    private List<Turn> history = List.of();
    private final List<Row> rows = new ArrayList<>();
    private Pair pending, selected;
    private boolean streaming;
    private int anchor, caret, selectedIndex;
    private String prompt = "", preview = "";
    private double position, restored = -1;
    private long maximum;

    StudioChatTranscript() {
        this(StudioMarkdownRenderer.configured());
    }

    StudioChatTranscript(StudioMarkdownRenderer renderer) {
        this.renderer = renderer.withFallback();
    }

    private long scrollPixel() {
        return Math.round(position);
    }

    private long top(int index) {
        return index == 0 ? 0 : rows.get(index - 1).bottom;
    }

    // The pending pair starts just after the final completed row.
    private int rowAt(long pixel) {
        int low = 0, high = rows.size();
        while (low < high) {
            int mid = (low + high) >>> 1;
            if (rows.get(mid).bottom <= pixel) low = mid + 1;
            else high = mid;
        }
        return low;
    }

    void scroll(double offset) {
        if (!Double.isFinite(offset) || offset == 0) return;
        position = Math.clamp(position - offset * 84, 0, maximum);
    }

    void bottom() {
        restored = -1;
        position = maximum;
    }

    // A session can be reopened and switched away from again before its first layout.
    double reading() {
        if (restored >= 0) return restored;
        return scrollPixel() == maximum ? -1 : position;
    }

    void restore(double offset) {
        if (Double.isFinite(offset) && offset >= 0) restored = offset;
        else bottom();
    }

    boolean beginSelection(int x, int y) {
        deselect();
        if (!VIEW.contains(x, y) || x < TEXT_X || x >= RIGHT) return false;
        point(x, y);
        return selected != null;
    }

    void drag(int x, int y) {
        if (selected == null) return;
        point(Math.clamp(x, VIEW.x, VIEW.x + VIEW.width - 1), Math.clamp(y, VIEW.y, VIEW.y + VIEW.height - 1));
    }

    // The initial hit chooses a static reply. Keep it anchored even when the pointer or scroll position moves.
    private void point(int x, int y) {
        long pixel = scrollPixel() + y - VIEW.y - 8;
        if (selected == null) selectedIndex = rowAt(pixel);
        Pair pair = selectedIndex < rows.size() ? rows.get(selectedIndex).pair : streaming ? null : pending;
        if (pair == null || pair.answer == null) return;
        int dy = Math.clamp(pixel - top(selectedIndex) - pair.answerY(), Integer.MIN_VALUE, Integer.MAX_VALUE);
        if (selected == null && (dy < 0 || dy >= pair.answer.height())) return;
        caret = pair.answer.offsetAt(x - TEXT_X, dy);
        if (selected == null) {
            selected = pair;
            anchor = caret;
        }
    }

    void deselect() { selected = null; }

    boolean hasSelection() { return selected != null && anchor != caret; }

    String selectedText() {
        return hasSelection() ? selected.answer.slice(Math.min(anchor, caret), Math.max(anchor, caret)) : "";
    }

    void clear() {
        deselect();
        history = List.of();
        rows.clear();
        pending = null;
        prompt = preview = "";
        maximum = 0;
        bottom();
    }

    private int sharedPrefix(List<Turn> turns) {
        if (turns instanceof StudioDialogue.TurnSnapshot snapshot && snapshot.extendsHistory(history)) {
            return history.size();
        }
        // Other callers may replace the list or supply a slice. Keep the reading
        // position anchored to the same turn when the first row changes.
        if (!turns.isEmpty() && !history.isEmpty() && history.getFirst() != turns.getFirst()) {
            for (int i = 1; i < history.size(); i++) {
                if (history.get(i) == turns.getFirst()) {
                    position -= top(i);
                    return 0;
                }
            }
        }
        int keep = 0;
        while (keep < Math.min(history.size(), turns.size()) && history.get(keep).equals(turns.get(keep))) keep++;
        return keep;
    }

    private void layout(StudioCanvas c, List<Turn> turns, String question, String partial) {
        // Reflow can bring the last pixel back into view without a scroll event.
        boolean follow = scrollPixel() == maximum;
        double gap = maximum - position;
        if (history != turns) {
            int keep = sharedPrefix(turns);
            rows.subList(keep, rows.size()).clear();
            for (int i = keep; i < turns.size(); i++) {
                var turn = turns.get(i);
                var pair = pending != null && i == history.size() && prompt.equals(turn.question())
                        && preview.equals(turn.answer()) ? pending
                        : new Pair(new Bubble(turn.question(), c.g.getFontRenderContext()),
                                renderer.layout(c, turn.answer(), REPLY_WIDTH));
                rows.add(new Row(pair, top(i) + pair.height()));
            }
            history = turns instanceof StudioDialogue.TurnSnapshot ? turns : List.copyOf(turns);
        }
        if (question.isEmpty()) {
            prompt = preview = "";
            pending = null;
        } else if (!prompt.equals(question) || !preview.equals(partial)) {
            Bubble bubble = prompt.equals(question) ? pending.bubble : new Bubble(question, c.g.getFontRenderContext());
            pending = new Pair(bubble, partial.isBlank() ? null : renderer.layout(c, partial, REPLY_WIDTH));
            prompt = question;
            preview = partial;
        }
        long height = top(rows.size()) + 8 + (pending == null ? 0 : pending.height());
        maximum = Math.max(0, height - VIEW.height);
        if (restored >= 0) {
            position = Math.min(restored, maximum);
            restored = -1;
        } else {
            position = Math.clamp(follow ? maximum - gap : position, 0, maximum);
        }
    }

    void paint(StudioCanvas c, List<Turn> turns, String pendingQuestion, String partial, boolean busy, String hovered) {
        paint(c, turns, pendingQuestion, partial, busy, hovered, _ -> List.of());
    }

    void paint(StudioCanvas c, List<Turn> turns, String pendingQuestion, String partial, boolean busy, String hovered,
               IntFunction<List<String>> sources) {
        paint(c, turns, pendingQuestion, partial, busy, hovered,
                new Details(sources, _ -> false, _ -> null, _ -> false, null));
    }

    void paint(StudioCanvas c, List<Turn> turns, String pendingQuestion, String partial, boolean busy, String hovered,
               Details details) {
        layout(c, turns, pendingQuestion, partial);
        var reading = details.reading();
        streaming = busy;
        if (selected != null && (selected != pending || busy)
                && (selectedIndex >= rows.size() || rows.get(selectedIndex).pair != selected)) deselect();
        Graphics2D old = c.g;
        c.g = (Graphics2D) old.create();
        try {
            c.g.clip(VIEW);
            long offset = scrollPixel() - 8;
            int first = rowAt(offset);
            int top = (int) (VIEW.y + top(first) - offset);
            for (int i = first; i <= rows.size() && top < VIEW.y + VIEW.height; i++) {
                boolean done = i < rows.size();
                Pair pair = done ? rows.get(i).pair : pending;
                if (pair == null) break;
                if (top + pair.height() > VIEW.y) {
                    pair.bubble.paint(c.g, top);
                    int y = top + pair.answerY();
                    badge(c, y - 25);
                    if (VIEW.contains(TEXT_X, y - 41, REPLY_WIDTH, ACTION_HEIGHT)) {
                        var times = details.times().apply(i);
                        if (times != null) {
                            timestamp(c, "提问", times.askedAt(), 198, y - 19);
                            timestamp(c, "首答", times.answeredAt(), 423, y - 19);
                        }
                        if (done && details.hasActivity().test(i)) activityAction(c, hovered, i, y - 41);
                    }
                    if (pair == selected && hasSelection()) {
                        pair.answer.paint(c, TEXT_X, y, Math.min(anchor, caret), Math.max(anchor, caret));
                    } else if (pair.answer != null) pair.answer.paint(c, TEXT_X, y);
                    int footer = top + pair.footerY();
                    if (done) {
                        action(c, hovered, i, false, RIGHT - pair.bubble.width - 88, top + pair.bubble.height - 42);
                        action(c, hovered, i, true, COPY_X, footer);
                        if (footer >= VIEW.y && footer + ACTION_HEIGHT <= VIEW.y + VIEW.height) {
                            var links = details.sources().apply(i);
                            int x = COPY_X + ACTION_WIDTH + 8;
                            if (!links.isEmpty()) sourceAction(c, hovered, i, links.size(), x, footer);
                            else if (details.searched().test(i)) c.text("已搜索，未收到可核对的链接", x + 9, footer + 22, 17, MUTED);
                        }
                    } else if (busy && reading != null) {
                        // Reuse the footer so page and clock updates never move a reader's scroll position.
                        String status = pair.answer == null ? reading.page() : "正在回复…  ·  " + reading.page();
                        c.text(status, TEXT_X, footer + 18, 18, INK);
                        c.text(reading.detail(), TEXT_X, footer + 41, 16, MUTED);
                    } else if (busy) {
                        c.text(pair.answer == null ? "正在思考…" : "正在回复…", TEXT_X, footer + 21, 18, MUTED);
                    } else {
                        c.text("回复中断，这一轮不会带入后续对话。", TEXT_X, footer + 21, 17, new Color(0x93512b));
                    }
                }
                top += pair.height();
            }
            if (maximum > 0) {
                int height = (int) Math.max(32, VIEW.height * VIEW.height / (maximum + VIEW.height));
                int y = VIEW.y + (int) Math.round(position * (VIEW.height - height) / maximum);
                c.g.setColor(new Color(0x704c776b, true));
                c.g.fillRoundRect(821, y, 5, height, 5, 5);
                if (scrollPixel() < maximum) latest(c, hovered);
            }
        } finally {
            c.g.dispose();
            c.g = old;
        }
    }

    private static void timestamp(StudioCanvas c, String label, Instant instant, int x, int y) {
        if (instant == null) return;
        String text = label + "  " + StudioChatPage.CLOCK.format(instant);
        int size = 15;
        while (size > 12 && c.width(text, size) > 216) size--;
        c.text(text, x, y, size, MUTED);
    }

    private static void activityAction(StudioCanvas c, String hovered, int index, int y) {
        int x = RIGHT - 112;
        if (!actionLabel(c, hovered, "chat_activity_" + index, "本轮活动", x, y, 112)) return;
        var g = c.g;
        var previous = g.getStroke();
        g.setStroke(new BasicStroke(1.5f));
        g.drawOval(x + 9, y + 8, 16, 16);
        g.drawLine(x + 17, y + 11, x + 17, y + 16);
        g.drawLine(x + 17, y + 16, x + 21, y + 19);
        g.setStroke(previous);
    }

    private static void badge(StudioCanvas c, int y) {
        var g = c.g;
        int x = 84;
        g.setColor(INK);
        g.fillOval(x - 17, y - 17, 34, 34);
        g.setColor(GOLD);
        g.drawOval(x - 15, y - 15, 30, 30);
        var star = new Path2D.Double();
        star.moveTo(x + 11, y);
        for (int i = 1; i < 16; i++) {
            double angle = i * Math.PI / 8;
            double radius = i % 4 == 0 ? 11 : i % 2 == 0 ? 7 : 3.5;
            star.lineTo(x + Math.cos(angle) * radius, y + Math.sin(angle) * radius);
        }
        star.closePath();
        g.fill(star);
        g.setColor(INK);
        g.fillOval(x - 2, y - 2, 4, 4);
        c.title("莱雯婷", TEXT_X, y + 8, 22, INK);
    }

    private static boolean actionLabel(StudioCanvas c, String hovered, String id, String label, int x, int y, int width) {
        if (!c.g.getClipBounds().contains(x, y, width, ACTION_HEIGHT)) return false;
        c.area(id, x, y, width, ACTION_HEIGHT, true);
        var g = c.g;
        boolean hot = id.equals(hovered);
        if (hot) {
            g.setColor(new Color(0xd6e6d9));
            g.fillRoundRect(x, y, width, ACTION_HEIGHT, 14, 14);
        }
        c.text(label, x + 32, y + 22, 17, hot ? INK : MUTED);
        return true;
    }

    private static void sourceAction(StudioCanvas c, String hovered, int index, int count, int x, int y) {
        String label = "来源 " + count;
        if (!actionLabel(c, hovered, "chat_sources_" + index, label, x, y, 42 + c.width(label, 17))) return;
        var g = c.g;
        var previous = g.getStroke();
        g.setStroke(new BasicStroke(1.5f));
        g.drawOval(x + 9, y + 8, 16, 16);
        g.drawOval(x + 13, y + 8, 8, 16);
        g.drawLine(x + 9, y + 16, x + 25, y + 16);
        g.setStroke(previous);
    }

    private static void action(StudioCanvas c, String hovered, int index, boolean copy, int x, int y) {
        String id = (copy ? "chat_copy_" : "chat_edit_") + index;
        if (!actionLabel(c, hovered, id, copy ? "复制" : "编辑", x, y, ACTION_WIDTH)) return;
        var g = c.g;
        var previous = g.getStroke();
        g.setStroke(new BasicStroke(1.6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        if (copy) {
            g.drawRoundRect(x + 9, y + 11, 12, 14, 3, 3);
            g.drawPolyline(new int[]{x + 13, x + 13, x + 25, x + 25, x + 24},
                    new int[]{y + 8, y + 7, y + 7, y + 21, y + 21}, 5);
        } else {
            g.drawPolygon(new int[]{x + 9, x + 10, x + 22, x + 26, x + 14},
                    new int[]{y + 24, y + 19, y + 7, y + 11, y + 23}, 5);
            g.drawLine(x + 19, y + 10, x + 23, y + 14);
        }
        g.setStroke(previous);
    }

    // A narrow gutter keeps the jump button clear of both the message and its actions.
    private static void latest(StudioCanvas c, String hovered) {
        var g = c.g;
        if (!g.getClipBounds().contains(LATEST)) return;
        int x = LATEST.x, y = LATEST.y;
        c.area("chat_bottom", x, y, LATEST.width, LATEST.height, false);
        g.setColor(SHADE);
        g.fillOval(x, y + 2, 36, 36);
        g.setColor("chat_bottom".equals(hovered) ? GOLD : new Color(0xfffbed));
        g.fillOval(x, y, 36, 36);
        g.setColor(new Color(0xc6a067));
        g.drawOval(x, y, 35, 35);
        g.setColor(INK);
        g.setStroke(new BasicStroke(2, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.drawLine(x + 18, y + 10, x + 18, y + 25);
        g.drawLine(x + 12, y + 19, x + 18, y + 25);
        g.drawLine(x + 24, y + 19, x + 18, y + 25);
    }
}
