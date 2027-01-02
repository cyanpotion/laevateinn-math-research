package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.i18n.I18n;
import java.awt.Color;
import java.text.BreakIterator;
import java.util.Locale;
import java.time.LocalDate;
import java.time.MonthDay;

/** A replayable moment. No AI, permanent choices, affection change or research instructions. */
final class StudioMoment {
    private static final MonthDay BIRTHDAY = MonthDay.of(3, 14);
    private static final int COUNT = 10, CAKE = 9;
    private static final Color INK = new Color(0x143E37), GOLD = new Color(0x92591C);
    private static final StudioMood[] LEFT = { StudioMood.CALM, StudioMood.DELIGHTED, StudioMood.RELIEVED,
            StudioMood.SHY, StudioMood.WINK, StudioMood.ENCOURAGING, StudioMood.SLEEPY, StudioMood.INSIGHT,
            StudioMood.HAPPY, StudioMood.SHY };
    private static final StudioMood[] RIGHT = { StudioMood.HAPPY, StudioMood.CURIOUS, StudioMood.DETERMINED,
            StudioMood.FOCUSED, StudioMood.THINKING, StudioMood.CALM, StudioMood.WINK, StudioMood.FOCUSED,
            StudioMood.PROUD, StudioMood.DELIGHTED };

    private final int page;
    private final String book, choices;
    private final int stage;
    private int selected;

    StudioMoment(LocalDate date, int index, double affection) {
        boolean birthday = BIRTHDAY.equals(MonthDay.from(date));
        long first = birthday ? CAKE : date.toEpochDay();
        // Avoid a duplicate on either side of a birthday, both on restart and across midnight.
        if (date.getMonth() == BIRTHDAY.getMonth()) {
            int side = date.getDayOfMonth() - BIRTHDAY.getDayOfMonth();
            if (Math.abs(side) == 1 && (Math.floorMod(first, COUNT) == CAKE
                    || Math.floorMod(first + side, COUNT) == CAKE)) first -= 2L * side;
        }
        page = Math.floorMod(first + index, COUNT);
        choices = "bookmark." + page + ".";
        book = birthday && page == CAKE ? "bookmark.10." : choices;
        stage = !Double.isFinite(affection) || affection < 3 ? 0
                : affection < 10 ? 1 : affection < 30 ? 2 : affection < 50 ? 3 : 4;
    }

    static String next(LocalDate date, int index, double affection) {
        return new StudioMoment(date, index, affection).read(StudioLanguage.chinese());
    }

    String read(I18n texts) {
        return texts.get(book + "title") + "\n\n" + texts.get(book + "scene")
                + "\n\n“" + texts.get(book + stage) + "”";
    }

    private String reply(I18n texts) {
        return texts.get(selected == 0 ? book + stage : choices + (selected == 1 ? "replyLeft" : "replyRight"));
    }

    void respond(ResearchSession s, int choice) {
        selected = choice;
        s.voice.stop();
        if (selected != 0) s.voice.say(s, new Object(), reply(s.language.texts()), true, false);
    }

    // These are short, curated sentences. Keep closing punctuation with the preceding word
    // and use similar line lengths when the last word would otherwise sit on its own.
    private static void prose(StudioCanvas c, String text, int x, int y, int width, int size) {
        var breaks = BreakIterator.getLineInstance(c.language.english() ? Locale.ENGLISH : Locale.CHINA);
        breaks.setText(text);
        int start = 0;
        while (start < text.length()) {
            int remaining = c.width(text.substring(start), size);
            int rows = Math.ceilDiv(remaining, width);
            int target = rows > 1 ? Math.min(width, remaining / rows + size) : width;
            int end = breaks.following(start);
            for (int next = breaks.next(); next != BreakIterator.DONE; next = breaks.next()) {
                int used = c.width(text.substring(start, next).stripTrailing(), size);
                if (used > width || used > target && remaining - used < (rows - 1) * target) break;
                end = next;
            }
            c.text(text.substring(start, end).strip(), x, y, size, INK);
            start = end;
            y += size + 8;
        }
    }

    void paint(StudioCanvas c) {
        c.title(c.tr("bookmark.title"), 78, 156, 32, INK);
        c.button("report_close", c.tr("ui.calendarView.close"), 680, 122, 137, 42, false, false);
        c.boundedTitle(c.tr(book + "title"), 80, 217, 26, 720, GOLD);
        prose(c, c.tr(book + "scene"), 80, 263, 724, 20);
        var mood = selected == 0 ? StudioMood.LISTENING : selected == 1 ? LEFT[page] : RIGHT[page];
        mood.paint(c.g, 80, 425, 128);
        prose(c, "“" + reply(c.language.texts()) + "”", 235, 462, 565, 21);
        if (selected == 0) {
            c.button("moment_left", c.tr(choices + "left"), 80, 580, 358, 50, false, false);
            c.button("moment_right", c.tr(choices + "right"), 458, 580, 358, 50, false, false);
        } else {
            c.boundedText(c.tr(choices + (selected == 1 ? "left" : "right")), 80, 613, 20, 355, GOLD);
            c.button("moment_again", c.tr("bookmark.again"), 458, 580, 358, 50, false, false);
        }
        c.button("moment_next", c.tr("bookmark.next"), 458, 651, 358, 50, true, false);
    }
}
