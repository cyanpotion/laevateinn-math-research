package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.story.PathSlips;
import com.xenoamess.cyan_potion.laevateinn.story.StoryBook;
import com.xenoamess.cyan_potion.laevateinn.story.StoryJournal;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.Map;

/** The notebook is completely local. Only a separate explicit action can copy a question to the pool. */
final class StudioStory {
    private static final Color GOLD = new Color(0xffdd95);
    private static final Color PAPER = new Color(0xfff7e2);
    private static final Color INK = new Color(0x143e37);
    private static final Color MUTED = new Color(0x516658);
    private static final Color HONEY = new Color(0x895213);
    private enum View { INDEX, PAGE, SLIPS, QUESTION, END }
    private final Path profile;
    private final StoryJournal journal;
    private LocalDate birthdayCheckedOn;
    private boolean birthdayAvailable;
    private View view = View.INDEX;
    private StudioMusic.StoryCue theme;
    private int pair;
    private boolean replace;
    private String error = "";

    StudioStory(Path profile) {
        this.profile = profile;
        journal = new StoryJournal(profile);
    }

    void open(double affection, int completed, boolean spontaneous) throws IOException {
        try {
            journal.open(affection, completed, spontaneous);
            birthdayCheckedOn = null;
            refreshBirthday(LocalDate.now());
        } catch (IOException failure) {
            birthdayAvailable = false;
            throw failure;
        } finally {
            // A failed read closes the scene. Rejected arguments leave it open.
            if (journal.scene() == null) {
                view = View.INDEX;
                theme = null;
                error = "";
            }
        }
    }

    /** Keep an open insert readable. Only the index button changes at midnight. */
    boolean refreshBirthday(LocalDate today) {
        if (today.equals(birthdayCheckedOn)) return false;
        birthdayCheckedOn = today;
        boolean previous = birthdayAvailable;
        birthdayAvailable = StudioPost.birthdayAvailable(profile, today);
        return view == View.INDEX && previous != birthdayAvailable;
    }

    StudioMusic.StoryCue music() {
        // Turning straight from the centenary to the ending cuts the first theme to its opening.
        if (view == View.PAGE && "ending".equals(journal.scene().id())) return StudioMusic.STORY_QUIET;
        return theme;
    }

    Map<String, Object> state() {
        int chapter = journal.scene() == null ? 0 : StoryBook.chapters().indexOf(journal.scene()) + 1;
        return Map.of("view", view.name(), "chapter", chapter,
                "line", journal.scene() == null ? 0 : journal.page() + 1,
                "reply", journal.replying(), "ended", journal.ended(),
                "affection", journal.affection(), "papers", journal.papers());
    }

    String shortcut(String key) {
        return switch (key) {
            case "ESCAPE" -> switch (view) {
                case INDEX -> "room";
                case SLIPS, QUESTION -> "story_resume";
                default -> "story_menu";
            };
            case "SPACE", "ENTER" -> view == View.PAGE && journal.line().choices().isEmpty()
                    ? "story_next" : "";
            case "LEFT" -> view == View.SLIPS ? "story_pair_prev" : "";
            case "RIGHT" -> view == View.SLIPS ? "story_pair_next" : "";
            default -> "";
        };
    }

    void press(String id) throws IOException {
        error = "";
        if ("story_music_skip".equals(id) && theme != null && !theme.finished()) {
            theme = null;
            return;
        }
        try {
            switch (view) {
                case INDEX -> select(id);
                case PAGE -> turn(id);
                case SLIPS -> {
                    int count = PathSlips.outcomes(replace).size();
                    switch (id) {
                        case "story_pair_prev" -> pair = Math.floorMod(pair - 1, count);
                        case "story_pair_next" -> pair = (pair + 1) % count;
                        case "story_replace" -> { replace = !replace; pair = 0; }
                        case "story_resume" -> view = View.PAGE;
                        default -> throw new IllegalStateException();
                    }
                }
                case QUESTION -> {
                    if (!"story_resume".equals(id)) throw new IllegalStateException();
                    view = View.PAGE;
                }
                case END -> {
                    if (!"story_menu".equals(id)) throw new IllegalStateException();
                    theme = null;
                    view = View.INDEX;
                }
            }
        } catch (IOException failure) {
            error = "书签未保存，请回研究室重新打开笔记本。";
            throw failure;
        }
    }

    private void select(String id) {
        if (id.startsWith("story_chapter_")) {
            journal.begin(number(id));
        } else if (id.equals("story_birthday") && birthdayAvailable) {
            journal.beginBirthday(StudioBirthday.PAGE);
        } else if (id.equals("story_moment") && journal.invitation() != null) {
            journal.beginMoment(journal.invitation());
        } else if (id.startsWith("story_saved_")) {
            journal.beginMoment(StoryBook.moments().get(number(id)));
        } else throw new IllegalStateException();
        theme = null;
        view = View.PAGE;
    }

    private static int number(String id) {
        return Integer.parseInt(id.substring(id.lastIndexOf('_') + 1)) - 1;
    }

    private void turn(String id) throws IOException {
        if ("story_menu".equals(id)) {
            journal.close();
            view = View.INDEX;
        } else if ("story_keep".equals(id)) {
            journal.keep();
            view = View.INDEX;
        } else if (id.startsWith("story_choose_")) {
            journal.choose(number(id));
        } else if ("story_next".equals(id) || "story_skip".equals(id)) {
            boolean skip = id.equals("story_skip");
            if (journal.last() || skip) {
                String chapter = journal.scene().id();
                boolean end = chapter.equals("ending");
                journal.finish(skip);
                view = end ? View.END : View.INDEX;
                if (!skip && (end || chapter.equals("bookmarks"))) theme = StudioMusic.StoryCue.theme();
            } else journal.next();
        } else if (showSlips() && "story_experiment".equals(id)) {
            replace = false;
            pair = 0;
            view = View.SLIPS;
        } else if (showSlips() && "story_question".equals(id)) {
            view = View.QUESTION;
        } else throw new IllegalStateException();
    }

    private boolean showSlips() {
        return journal.scene().id().equals("slips") && journal.last();
    }

    void addQuestion(Notebook notebook) throws IOException {
        if (view != View.QUESTION || !showSlips()) throw new IllegalStateException();
        try {
            notebook.topics().add("树上两条最长路径的重合概率", StoryBook.question(), "莱雯婷的笔记");
        } catch (IllegalStateException duplicate) {
            error = "未添加。请先核对思维池和垃圾桶中是否已有此题。";
            throw duplicate;
        }
        journal.close();
        view = View.INDEX;
    }

    void paint(StudioCanvas c, boolean hasDesk) {
        var g = c.g;
        g.setPaint(new GradientPaint(130, 0, new Color(3, 22, 21, 205), 890, 0, new Color(3, 22, 21, 0)));
        g.fillRect(0, 0, 900, 900);
        switch (view) {
            case INDEX -> index(c);
            case PAGE -> page(c);
            case SLIPS -> slips(c);
            case QUESTION -> question(c);
            case END -> end(c, hasDesk);
        }
        if (theme != null && !theme.finished()) {
            c.button("story_music_skip", c.tr("ui.story.skipTheMusic"), 985, 168, 173, 48, false, false);
        }
        if (!error.isEmpty()) {
            g.setColor(INK);
            g.fillRoundRect(65, 16, 622, 44, 14, 14);
            c.text(error, 85, 46, 20, GOLD);
        }
    }

    private static void paper(StudioCanvas c) {
        var g = c.g;
        g.setColor(new Color(5, 15, 12, 130));
        g.fillRoundRect(55, 64, 685, 783, 30, 30);
        g.setPaint(new GradientPaint(47, 56, INK, 710, 813, new Color(0x306152)));
        g.fillRoundRect(46, 54, 683, 775, 30, 30);
        g.setColor(new Color(0xb39a63));
        g.drawRoundRect(53, 61, 669, 761, 22, 22);
        g.setColor(new Color(0xb9a781));
        g.fillRoundRect(82, 80, 626, 729, 12, 12);
        g.setPaint(new GradientPaint(74, 80, new Color(0xfffae9), 680, 792, new Color(0xf4e4c5)));
        g.fillRoundRect(76, 74, 626, 729, 12, 12);
        g.setColor(new Color(0x933729));
        g.fillPolygon(new int[]{614, 655, 655, 635, 614}, new int[]{74, 74, 147, 130, 147}, 5);
        g.setColor(GOLD);
        g.drawOval(624, 89, 14, 14);
        g.drawOval(631, 89, 14, 14);
    }

    private void index(StudioCanvas c) {
        paper(c);
        c.title(c.tr("ui.story.notebook"), 110, 136, 37, INK);
        c.text(journal.ended() ? c.tr("ui.story.mainStorylineCompletedYouCan") : c.tr("caption.storyBook.twoProofs"), 330, 134, 20, HONEY);
        String points = BigDecimal.valueOf(journal.affection()).stripTrailingZeros().toPlainString();
        double score = journal.affection();
        String stage = score >= 50 ? c.tr("ui.story.deepMutualUnderstanding") : score >= 30 ? c.tr("ui.story.sharingPastEvents")
                : score >= 10 ? c.tr("ui.story.close") : score >= 3 ? c.tr("ui.story.familiar") : c.tr("ui.story.justMet");
        c.text(c.format("story.progress", "score", points, "stage", stage, "count", journal.papers()), 112, 181, 20, MUTED);
        var chapters = StoryBook.chapters();
        for (int i = 0; i < chapters.size(); i++) {
            int y = 211 + 55 * i;
            var chapter = chapters.get(i);
            c.g.setColor(new Color(0xcfbc94));
            c.g.drawLine(111, y - 7, 667, y - 7);
            c.text(i == chapters.size() - 1 ? c.tr("ui.story.end") : "%02d".formatted(i + 1), 113, y + 29, 19, HONEY);
            if (journal.available(i)) {
                c.title(c.caption(chapter.title()), 166, y + 29, 23, INK);
                String label = journal.read(i) ? c.tr("ui.story.reread") : journal.bookmarked(i) ? c.tr("ui.story.resume")
                        : chapter.id().equals("ending") ? c.tr("ui.story.letSWatchItTonight") : c.tr("ui.story.open");
                c.button("story_chapter_" + (i + 1), label, 534, y, 130, 40, !journal.read(i), false);
            } else {
                c.text(c.tr("ui.story.locked"), 166, y + 28, 20, MUTED);
                String hint = !journal.read(i - 1) ? c.tr("ui.story.readPrevious")
                        : chapter.threshold() == 100 ? c.tr("ui.story.100Papers") : c.tr("ui.story.affinity") + chapter.threshold();
                c.text(hint, 468, y + 28, 19, MUTED);
            }
        }
        c.g.setColor(new Color(0xcfbc94));
        c.g.drawLine(111, 700, 667, 700);
        c.text(c.tr("ui.story.autosavedOnFirstReadReplays"), 111, 739, 19, INK);
        c.text(c.tr("ui.story.offlineStoryNoAiUse"), 111, 774, 18, MUTED);
        // Repeated clicks must not reach the page's close/skip controls or the room settings.
        c.button("room", c.tr("ui.prologue.studyEsc"), 1186, 168, 173, 48, false, false);
        int x = 780;
        if (journal.invitation() != null) {
            c.button("story_moment", c.tr("ui.story.openTheInsertPages"), 780, 612, 177, 50, true, false);
        }
        if (birthdayAvailable) {
            c.button("story_birthday", c.tr("ui.story.birthdayPage") + c.caption(StudioBirthday.PAGE.title()), 976, 612, 306, 50, false, false);
        }
        var moments = StoryBook.moments();
        for (int i = 0; i < moments.size(); i++) {
            var moment = moments.get(i);
            if (journal.kept(moment)) {
                c.button("story_saved_" + (i + 1), c.caption(moment.title()), x, 677, 190, 48, false, false);
                x += 201;
            }
        }
    }

    private void page(StudioCanvas c) {
        var chapter = journal.scene();
        boolean ending = chapter.id().equals("ending");
        boolean birthday = chapter == StudioBirthday.PAGE;
        boolean insert = birthday || journal.moment();
        if (ending && journal.page() < 2) {
            c.g.setColor(new Color(3, 14, 13, journal.page() == 0 ? 237 : 110));
            c.g.fillRect(0, 0, 1440, 900);
        }
        if (ending && journal.page() > 0 || chapter.id().equals("bookmarks") && journal.line().choices().isEmpty()) {
            bookshelf(c);
        }
        c.text(birthday ? c.tr("ui.story.birthdayInsert") : insert ? c.tr("ui.story.foldedPages") : ending ? c.tr("ui.story.epilogue") : c.tr("ui.story.notebook"), 87, 105, 23, GOLD);
        c.g.drawLine(249, 96, 566, 96);
        c.title(c.caption(chapter.title()), 84, 173, 41, PAPER);
        c.button("story_menu", insert ? c.tr("ui.story.closeTheFlapsOfThe") : c.tr("ui.story.later"), 1235, 40, 149, 48, false, false);
        if (!journal.last() && !journal.moment()) {
            c.button("story_skip", birthday ? c.tr("ui.story.skipTheInterleavedPages") : c.tr("ui.story.skipChapter"), 1235, 102, 149, 48, false, false);
        }
        if (showSlips()) {
            c.button("story_experiment", c.tr("ui.story.tryPullingThePaperStrip"), 86, 237, 183, 51, true, false);
            c.button("story_question", c.tr("ui.story.letSTakeALook"), 286, 237, 215, 51, false, false);
        }
        var line = journal.line();
        var choices = line.choices();
        for (int i = 0; i < choices.size(); i++) {
            c.button("story_choose_" + (i + 1), c.caption(choices.get(i).label()), 84, 363 + 70 * i, 486, 54, false, false);
        }
        c.g.setPaint(new GradientPaint(0, 570, new Color(3, 22, 21, 0), 0, 717, new Color(3, 22, 21, 240)));
        c.g.fillRect(0, 570, 1440, 330);
        c.title(c.caption(line.speaker()), 84, 716, 29, GOLD);
        c.g.drawLine(257, 707, 1130, 707);
        c.text("%02d  /  %02d".formatted(journal.page() + 1, chapter.pages().size()), 1212, 714, 20, GOLD);
        c.lines(c.caption(line.text()), 85, 773, 1050, 27, 3, PAPER);
        if (choices.isEmpty()) {
            String label = !journal.last() ? c.tr("ui.prologue.next") : ending ? c.tr("ui.story.putDownThePencil") : insert ? c.tr("ui.story.closeTheFlapsOfThe") : c.tr("ui.story.finishedReadingThisChapter");
            c.button("story_next", label, 1187, 744, 167, 53, true, false);
            if (journal.last() && journal.moment() && !journal.kept(chapter)) {
                c.button("story_keep", c.tr("ui.story.insertItIntoTheNotebook"), 1187, 813, 167, 50, false, false);
            } else c.text(c.tr("ui.prologue.spaceEnter"), 1208, 839, 18, PAPER);
        } else c.text(c.tr("ui.story.chooseASentenceToRespond"), 1219, 778, 19, GOLD);
    }

    private void slips(StudioCanvas c) {
        paper(c);
        c.title(c.tr("ui.story.sixPiecesOfPaper"), 110, 138, 37, INK);
        var outcomes = PathSlips.outcomes(replace);
        var draw = outcomes.get(pair);
        c.text(replace ? c.tr("ui.story.putBackAndDrawAgain") : c.tr("ui.story.notWithdrawalOnlyRecordedOnce"), 111, 187, 21, MUTED);
        c.text(c.tr("caption.accountActions.line") + (pair + 1) + " / " + outcomes.size() + c.tr("ui.story.pairs"), 504, 187, 18, HONEY);
        var blue = new Color(0x235f89);
        var red = new Color(0x9c3930);
        var both = new Color(0x734580);
        var g = (Graphics2D) c.g.create();
        try {
            int[] x = {248, 348, 248, 148};
            int[] y = {251, 351, 451, 351};
            for (int i = 0; i < 4; i++) {
                String leaf = String.valueOf((char) ('A' + i));
                boolean first = draw.first().contains(leaf);
                boolean second = draw.second().contains(leaf);
                g.setColor(first && second ? both : first ? blue : second ? red : new Color(0xb1ac9b));
                g.setStroke(new BasicStroke(first && second ? 11 : first || second ? 6 : 2));
                g.drawLine(248, 351, x[i], y[i]);
                g.fillOval(x[i] - 17, y[i] - 17, 34, 34);
                c.text(leaf, x[i] - 7, y[i] + 7, 20, first || second ? PAPER : INK);
            }
            g.setColor(INK);
            g.fillOval(230, 333, 36, 36);
            c.text("O", 240, 358, 20, PAPER);
        } finally {
            g.dispose();
        }
        c.title(c.tr("ui.story.theFirstOne") + draw.first(), 412, 305, 25, blue);
        c.title(c.tr("ui.story.theSecondOne") + draw.second(), 412, 359, 25, red);
        c.title(c.tr("ui.story.shared") + draw.sharedEdges() + c.tr("ui.story.oneSide"), 412, 413, 25, both);
        c.button("story_pair_prev", c.tr("ui.story.thePreviousPair"), 111, 506, 142, 46, false, false);
        c.button("story_pair_next", c.tr("ui.story.theNextPair"), 265, 506, 142, 46, true, false);
        c.button("story_replace", replace ? c.tr("ui.story.changeItToNotReturn") : c.tr("ui.story.changeToWithReplacement"), 419, 506, 245, 46, false, false);
        long shared = outcomes.stream().filter(p -> p.sharedEdges() > 0).count();
        c.text(c.tr("ui.story.theProbabilityOfSharingAt"), 111, 607, 23, INK);
        c.title(shared + " / " + outcomes.size() + (replace ? " = 5 / 6" : " = 4 / 5"), 432, 609, 26, HONEY);
        c.text(replace ? c.tr("ui.story.theSamePathCanBe")
                : c.tr("ui.story.theThreePairsOnlyShare"), 111, 652, 19, MUTED);
        c.button("story_resume", c.tr("ui.story.backToTheEnvelopeEsc"), 111, 704, 235, 51, false, false);
        c.text(c.tr("ui.story.theLeftAndRightArrow"), 422, 739, 20, MUTED);
    }

    private static void question(StudioCanvas c) {
        paper(c);
        c.title(c.tr("ui.story.questionsFromLaevateinnSNotes"), 110, 140, 36, INK);
        c.text(c.tr("ui.story.researchProposalNoUpdatesYet"), 112, 190, 21, HONEY);
        c.lines(c.caption(StoryBook.question()), 112, 251, 548, 23, 9, INK);
        c.g.setColor(new Color(0xcfbc94));
        c.g.drawLine(112, 550, 660, 550);
        c.text(c.tr("ui.story.clickAddToIdeaPool"), 112, 602, 20, MUTED);
        c.text(c.tr("ui.story.theOriginalQuestionIsRetained"), 112, 637, 20, MUTED);
        c.button("story_resume", c.tr("ui.story.backToTheEnvelopeEsc"), 111, 704, 235, 51, false, false);
        c.button("story_add", c.tr("ui.story.putIntoTheIdeaPool"), 367, 704, 292, 51, true, false);
    }

    /** An anonymous commemorative shelf. No title, author, or publication status is inferred. */
    private static void bookshelf(StudioCanvas c) {
        var g = (Graphics2D) c.g.create();
        try {
            Color[] colors = {new Color(0x75694c), new Color(0x3f726b), new Color(0x845843), new Color(0x526276)};
            g.setColor(new Color(2, 17, 15, 130));
            g.fillRoundRect(83, 218, 527, 314, 12, 12);
            for (int i = 0; i < 100; i++) {
                int x = 98 + 20 * (i % 25);
                int base = 288 + 75 * (i / 25);
                int h = 40 + (i * 31 % 22);
                g.setColor(colors[(i * 7 + i / 3) % colors.length]);
                g.fillRoundRect(x, base - h, 17, h, 5, 5);
                g.setColor(new Color(255, 217, 151, 170));
                g.drawLine(x + 3, base - 10, x + 13, base - 10);
                if (i % 25 == 24) {
                    g.setColor(new Color(0x916439));
                    g.fillRect(86, base, 521, 5);
                }
            }
            for (int x : new int[]{100, 581}) {
                g.setColor(new Color(0xa23e36));
                g.fillPolygon(new int[]{x, x + 13, x + 13, x + 6, x},
                        new int[]{264, 264, 320, 312, 320}, 5);
            }
        } finally {
            g.dispose();
        }
    }

    private static void end(StudioCanvas c, boolean hasDesk) {
        bookshelf(c);
        c.text(c.tr("ui.story.twoCertificatesMainStorylineCompleted"), 86, 102, 24, GOLD);
        c.title(c.tr("caption.storyBook.todayWhatDoWeWant"), 84, 176, 45, PAPER);
        c.g.setPaint(new GradientPaint(0, 556, new Color(3, 22, 21, 0), 0, 751, new Color(3, 22, 21, 242)));
        c.g.fillRect(0, 556, 1440, 344);
        c.title(c.tr("ui.story.bothPaperAndPensAre"), 84, 699, 31, GOLD);
        c.text(c.tr("ui.story.thisPageHasBeenOrganized"), 85, 751, 23, PAPER);
        c.button("room", c.tr("ui.story.returnToTheStudy"), 85, 791, 192, 54, !hasDesk, false);
        c.button("story_menu", c.tr("ui.story.notebook"), 296, 791, 210, 54, false, false);
        c.button("library", c.tr("ui.story.openTheBookshelf"), 526, 791, 207, 54, false, false);
        if (hasDesk) c.button("desk", c.tr("ui.story.continuingWithOurResearchEarlier"), 752, 791, 262, 54, true, false);
        else c.button("last_page", c.tr("ui.room.continueReading"), 752, 791, 262, 54, false, false);
    }
}
