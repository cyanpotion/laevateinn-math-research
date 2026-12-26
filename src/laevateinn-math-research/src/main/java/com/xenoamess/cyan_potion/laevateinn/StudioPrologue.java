package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.io.IOException;
import java.util.List;

/** Local, replayable scene. Only the parent session can leave the room or open the topic pool. */
final class StudioPrologue {
    private record Line(String speaker, String text) {}
    private record Question(String title, String question) {}
    private record Script(List<Line> lines, Question question) {}

    private static final Color GOLD = new Color(0xffdd95);
    private static final Color PAPER = new Color(0xfff7e2);
    private static final Color MINT = new Color(0xa1e8d3);
    private static final Color INK = new Color(0x10322e);
    private static final int TREE_APPEARS = 6, PATHS_APPEAR = 8;

    private final Script script;
    private final List<Line> lesson;
    private boolean explaining;
    private int page;

    StudioPrologue() throws IOException {
        try (var input = StudioPrologue.class.getResourceAsStream("/story/prologue.json")) {
            if (input == null) throw new IOException("缺少序章剧本");
            script = new ObjectMapper().readValue(input, Script.class);
        }
        lesson = List.of(
                new Line("莱雯婷", script.question().question()),
                new Line("莱雯婷", "我把中间这个路口叫作 O。你从 A 走到 B，我从 C 走到 D。"),
                new Line("莱雯婷", "咱们都走了两条边。想多走一步，就得折回 O，第二次经过它了。"),
                new Line("莱雯婷", "所以两条路都已经最长了。你看，咱们共用了一个点，一条边也没共用。"));
    }

    void restart() {
        explaining = false;
        page = 0;
    }

    void explain() {
        explaining = true;
        page = 0;
    }

    void next() {
        if (!last()) page++;
    }

    private List<Line> lines() {
        return explaining ? lesson : script.lines();
    }

    private boolean last() {
        return page == lines().size() - 1;
    }

    void paint(StudioCanvas c) {
        // Advance the light with the first two captions, so no timer is needed for replay.
        if (!explaining && page < 2) {
            c.g.setColor(new Color(4, 22, 26, page == 0 ? 132 : 58));
            c.g.fillRect(0, 0, 1440, 900);
        }
        c.g.setPaint(new GradientPaint(320, 0, new Color(5, 28, 28, 144), 730, 0, new Color(5, 28, 28, 0)));
        c.g.fillRect(0, 0, 730, 900);
        c.button("prologue_skip", explaining || last() ? "回研究室" : "跳过序章", 1252, 32, 146, 48, false, false);
        chapter(c);
        dialogue(c);
    }

    private void chapter(StudioCanvas c) {
        var g = c.g;
        g.setColor(GOLD);
        g.drawOval(85, 75, 25, 25);
        g.drawOval(101, 75, 25, 25);
        c.text(explaining ? "博士讲堂" : "序　章", 145, 96, 22, GOLD);
        g.drawLine(254, 88, 540, 88);
        g.fillPolygon(new int[]{545, 551, 557, 551}, new int[]{88, 82, 88, 94}, 4);

        if (explaining || page >= TREE_APPEARS && !last()) {
            c.title(explaining ? script.question().title() : "纸角的小树", 82, 163, 37, PAPER);
            tree(c, explaining ? page > 0 : page >= PATHS_APPEAR);
            if (explaining && page >= 2) c.text("两路各长　2 条边", 382, 399, 22, PAPER);
            if (explaining && last()) c.text("共同经过　0 条边", 382, 438, 22, PAPER);
        } else {
            c.title("纸和笔都有", 81, 214, 62, PAPER);
            g.setFont(new Font("Serif", Font.ITALIC, 26));
            g.setColor(GOLD);
            g.drawString("Mathematical Days with Dr. Lævateinn", 85, 267);
            if (last()) {
                c.button("prologue_pool", "我先去选题", 86, 351, 222, 59, true, false);
                c.button("prologue_explain", "听博士讲完", 328, 351, 222, 59, false, false);
            }
        }
    }

    /** The two paths also differ by line style. Their only common vertex is O. */
    private static void tree(StudioCanvas c, boolean trace) {
        Graphics2D g = (Graphics2D) c.g.create();
        try {
            g.setStroke(new BasicStroke(4, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g.setColor(trace ? GOLD : PAPER);
            g.drawLine(211, 238, 211, 336);
            g.drawLine(211, 336, 113, 336);
            g.fillOval(204, 231, 14, 14);
            g.fillOval(106, 329, 14, 14);
            if (trace) {
                g.drawLine(384, 263, 423, 263);
                c.text("A — O — B", 439, 271, 22, GOLD);
                g.setColor(MINT);
                g.setStroke(new BasicStroke(4, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND,
                        1, new float[]{7, 9}, 0));
                g.drawLine(384, 313, 423, 313);
                c.text("C — O — D", 439, 321, 22, MINT);
            }
            g.drawLine(211, 336, 309, 336);
            g.drawLine(211, 336, 211, 434);
            g.fillOval(302, 329, 14, 14);
            g.fillOval(204, 427, 14, 14);
            g.setColor(PAPER);
            g.fillOval(193, 318, 36, 36);
            c.text("O", 202, 344, 22, INK);
            c.text("A", 203, 219, 23, PAPER);
            c.text("B", 78, 344, 23, PAPER);
            c.text("C", 328, 344, 23, PAPER);
            c.text("D", 202, 472, 23, PAPER);
        } finally {
            g.dispose();
        }
    }

    private void dialogue(StudioCanvas c) {
        var g = c.g;
        var line = lines().get(page);
        g.setPaint(new GradientPaint(0, 615, new Color(3, 22, 21, 0), 0, 754, new Color(3, 22, 21, 235)));
        g.fillRect(0, 615, 1440, 285);
        c.title(line.speaker(), 84, 759, 31, GOLD);
        g.drawLine(211, 750, 1151, 750);
        c.text("%02d  /  %02d".formatted(page + 1, lines().size()), 1202, 756, 19, GOLD);
        c.lines(line.text(), 85, 812, 1070, 27, 2, PAPER);
        if (!last()) c.button("prologue_next", "下一句", 1198, 785, 161, 56, true, false);
        else if (explaining) c.button("prologue_pool", "去选题", 1198, 785, 161, 56, true, false);
    }
}
