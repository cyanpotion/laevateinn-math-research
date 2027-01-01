package com.xenoamess.cyan_potion.laevateinn;

import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.font.LineBreakMeasurer;
import java.awt.font.TextAttribute;
import java.awt.font.TextLayout;
import java.text.AttributedString;
import java.text.BreakIterator;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/** The sheet index runs through the delivered letters only, including any continuation sheets. */
final class StudioLetterReader {
    private static final Color INK = new Color(0x143e37), BROWN = new Color(0x834e18);
    private static final int LEFT = 84, RIGHT = 838;
    private static final String SIGNATURE = "Lævateinn";
    // Delivery dates and anniversary dates use different formats in archived letters.
    private static final Pattern DATE = Pattern.compile(
            " · [+-]?[0-9]{1,9}(?:-[0-9]{2}-[0-9]{2}| 年 [0-9]{1,2} 月 [0-9]{1,2} 日)$");

    private StudioLetterReader() {}

    static void paint(StudioCanvas c, List<String> letters, int index) {
        var g = c.g;
        g.setColor(BROWN);
        g.drawRoundRect(LEFT, 130, 35, 23, 4, 4);
        g.drawLine(LEFT, 131, LEFT + 18, 144);
        g.drawLine(LEFT + 18, 144, LEFT + 35, 131);
        g.setColor(new Color(0xa14031));
        g.fillOval(LEFT + 14, 139, 8, 8);
        c.text(c.tr("ui.room.inbox"), 133, 150, 21, BROWN);
        Font body = g.getFont().deriveFont(Map.of(TextAttribute.TRACKING, .025f));
        if (letters.isEmpty()) {
            c.title(c.tr("ui.letterReader.thereAreNoLettersIn"), LEFT, 228, 30, INK);
            return;
        }
        int envelope = 0, page = Math.max(0, index);
        var layout = layout(c, g, body, letters.getFirst());
        while (page >= layout.sheets().size() && envelope + 1 < letters.size()) {
            page -= layout.sheets().size();
            layout = layout(c, g, body, letters.get(++envelope));
        }
        int sheets = layout.sheets().size();
        page = Math.min(page, sheets - 1);
        String title = layout.title();
        int count = title.codePointCount(0, title.length());
        if (count > 32) {
            var stamp = DATE.matcher(title);
            String date = stamp.find() ? stamp.group() : "";
            title = title.substring(0, title.offsetByCodePoints(0, 31 - date.length())) + "…" + date;
        }
        int titleSize = Math.clamp((RIGHT - LEFT - 12) / Math.max(1, count), 23, 32);
        c.title(title, LEFT, 199, titleSize, INK);
        g.setColor(new Color(0xc7a878));
        g.drawLine(LEFT, 217, RIGHT, 217);
        g.drawLine(LEFT, 642, RIGHT, 642);

        g.setColor(INK);
        for (Row row : layout.sheets().get(page)) row.text().draw(g, LEFT, row.y());
        if (page + 1 == sheets) {
            String signature = layout.signature();
            g.setFont(signature.equals(SIGNATURE) ? new Font("Serif", Font.ITALIC, 32) : body.deriveFont(22f));
            g.drawString(signature, RIGHT - g.getFontMetrics().stringWidth(signature), 616);
        }

        if (page > 0 || envelope > 0) {
            c.button("post_prev", page > 0 ? c.tr("ui.accounts.prev") : c.tr("ui.letterReader.thePreviousLetter"), LEFT, 663, 148, 46, false, false);
        }
        if (page + 1 < sheets || envelope + 1 < letters.size()) {
            c.button("post_next", page + 1 < sheets ? c.tr("ui.accounts.next") : c.tr("ui.letterReader.theNextLetter"), RIGHT - 148, 663, 148, 46, false, false);
        }
        g.setColor(BROWN);
        g.setFont(body.deriveFont(19f));
        String position = (envelope + 1) + "  /  " + letters.size();
        if (sheets > 1) position += c.tr("ui.letterReader.seal") + (page + 1) + " / " + sheets + c.tr("caption.chat.pages");
        g.drawString(position, (LEFT + RIGHT - g.getFontMetrics().stringWidth(position)) / 2, 693);
    }

    private record Row(TextLayout text, int y) {}
    private record Layout(String title, String signature, List<List<Row>> sheets) {}

    private static Layout layout(StudioCanvas c, Graphics2D g, Font base, String original) {
        var lines = original.lines().map(String::strip).filter(s -> !s.isEmpty()).map(c::caption).toList();
        String title = lines.isEmpty() ? "一封短信" : lines.getFirst();
        int stamp = title.indexOf(" · ");
        if (stamp > 0 && c.language.english()) {
            String date = title.substring(stamp + 3).replace(" 年 1 月 1 日", "-01-01").replace(" 年 3 月 14 日", "-03-14");
            title = c.caption(title.substring(0, stamp)) + " · " + date;
        }
        int end = lines.size();
        String signature = SIGNATURE;
        if (end > 1 && lines.getLast().length() <= 30
                && (lines.getLast().endsWith(SIGNATURE) || lines.getLast().endsWith("莱雯婷"))) {
            signature = lines.getLast();
            end--;
        }
        return new Layout(title, signature, body(g, base, lines.subList(Math.min(1, end), end)));
    }

    // Keep Chinese punctuation with its phrase and reserve the signature area even on narrow fonts.
    private static List<List<Row>> body(Graphics2D g, Font base, List<String> paragraphs) {
        fit: for (int size = 23; ; size--) {
            var font = base.deriveFont((float) size);
            var sheets = new ArrayList<List<Row>>();
            var rows = new ArrayList<Row>();
            int y = 232 + size;
            for (String paragraph : paragraphs) {
                var text = new AttributedString(paragraph);
                text.addAttribute(TextAttribute.FONT, font);
                var breaks = new LineBreakMeasurer(text.getIterator(),
                        BreakIterator.getLineInstance(Locale.CHINESE), g.getFontRenderContext());
                while (breaks.getPosition() < paragraph.length()) {
                    if (y > 579) {
                        if (size > 17) continue fit;
                        sheets.add(rows);
                        rows = new ArrayList<>();
                        y = 232 + size;
                    }
                    int start = breaks.getPosition();
                    var line = breaks.nextLayout(RIGHT - LEFT);
                    int tail = paragraph.length() - breaks.getPosition();
                    if (tail > 0 && tail <= 3) {
                        // Leave a phrase rather than one isolated character on the last line.
                        breaks.setPosition(start);
                        line = breaks.nextLayout(RIGHT - LEFT - 4 * size);
                    }
                    rows.add(new Row(line, y));
                    y += size + 8;
                }
                y += 6;
            }
            sheets.add(rows);
            return sheets;
        }
    }
}
