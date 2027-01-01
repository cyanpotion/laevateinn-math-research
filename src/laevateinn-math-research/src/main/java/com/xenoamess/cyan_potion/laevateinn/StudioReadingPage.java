package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.StudioReadingArchive.Entry;
import com.xenoamess.cyan_potion.laevateinn.sources.ReadingPassages.Passage;

import java.awt.Color;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Paper view of the selected passage. No text leaves the local reader. */
final class StudioReadingPage {
    private static final Color INK = new Color(0x143E37), GOLD = new Color(0x8A541B),
            MUTED = new Color(0x51645B), RULE = new Color(0xCCB487), ALERT = new Color(0x963F2A),
            PAPER = new Color(0xFFFCF2);
    private static final int LEFT = 64, TOP = 176, WIDTH = 1312, HEIGHT = 398, GAP = 16;
    private static final String EMPTY = "本段尚无译文。可以先在本机修订，或点「翻译本段」预览原文。";

    private record Pane(String title, List<String> lines) {}
    private Passage passage;
    private Entry entry;
    private String mode;
    private boolean compact;
    private Pane first, second;
    private List<String> automaticWarnings, revisionWarnings;
    private String warning, moreWarnings;
    private int screen, screens = 1;

    void reset() { screen = 0; }

    void turn(int delta) {
        screen = Math.clamp((long) screen + delta, 0, screens - 1);
    }

    void paint(StudioCanvas c, Passage p, Entry value, String view, int index, int count, int completed,
               List<Integer> unreadable, boolean idle) {
        boolean changed = !p.equals(passage) || !Objects.equals(value, entry);
        if (changed) {
            passage = p;
            entry = value;
            automaticWarnings = warnings(value == null ? "" : value.translation());
            revisionWarnings = warnings(value == null ? "" : value.revision());
        }
        if (changed || !view.equals(mode) || c.compactReader != compact) {
            mode = view;
            compact = c.compactReader;
            layout(c);
            reset();
        }
        c.title(c.tr("ui.readingPage.guidedReadingInChinese"), LEFT, 145, 32, INK);
        c.text(c.tr("ui.readingPage.pdfPage") + p.page() + c.tr("ui.readingPage.pageNumber") + p.part() + c.tr("caption.chat.chats"), 216, 143, 18, GOLD);
        c.text(c.tr("ui.readingPage.entireText") + (index + 1) + " / " + count + c.tr("caption.chat.chats"), 487, 143, 18, INK);
        c.text(c.tr("ui.readingPage.alreadyTranslated") + completed + " / " + count + c.tr("caption.chat.chats"), 693, 143, 18, INK);
        button(c, "source", c.tr("ui.readingPage.originalText"), 900, 115, 110, idle);
        button(c, "chinese", c.tr("ui.readingPage.chinese"), 1022, 115, 110, idle);
        button(c, "parallel", c.tr("ui.readingPage.comparison"), 1144, 115, 110, idle);
        button(c, "notes", c.tr("ui.readingPage.annotation"), 1266, 115, 110, idle);

        int height = stacked() ? (HEIGHT - GAP) / 2 : HEIGHT;
        draw(c, first, LEFT, TOP, height);
        if (second != null) {
            if (compact) draw(c, second, LEFT, TOP + height + GAP, height);
            else draw(c, second, LEFT + width() + GAP, TOP, height);
        }
        notices(c, unreadable);
        button(c, "prev", c.tr("ui.readingPage.thePreviousParagraph"), LEFT, 672, 108, idle && index > 0);
        button(c, "next", c.tr("ui.readingPage.theNextParagraph"), 184, 672, 108, idle && index + 1 < count);
        button(c, "jump", c.tr("ui.readingPage.pageSkipping"), 304, 672, 90, idle);
        button(c, "up", c.tr("ui.readingPage.displayOnScreen"), 446, 672, 90, idle && screen > 0);
        String position = (screen + 1) + " / " + screens;
        c.text(position, 601 - c.width(position, 18) / 2, 700, 18, MUTED);
        button(c, "down", c.tr("ui.readingPage.bottomScreen"), 666, 672, 90, idle && screen + 1 < screens);
        button(c, "edit", c.tr("ui.readingPage.revisingTheTranslationText"), 808, 672, 125, idle);
        button(c, "translate", c.tr("ui.readingPage.translateThisParagraph"), 945, 672, 133, idle);
        button(c, "all", c.tr("ui.readingPage.translateTheEntireText"), 1090, 672, 133, idle);
        button(c, "pdf", c.tr("ui.readingPage.backToTheOriginalPage"), 1235, 672, 141, idle);
    }

    private void button(StudioCanvas c, String id, String label, int x, int y, int width, boolean enabled) {
        if (enabled) c.button("reading_" + id, label, x, y, width, 44, mode.equals(id), true);
        else c.disabledButton(label, x, y, width, 44);
    }

    private List<String> warnings(String text) {
        return text.isBlank() ? List.of() : StudioTranslation.warnings(passage.text(), text);
    }

    private boolean stacked() { return compact && second != null; }
    private int width() { return compact || second == null ? WIDTH : (WIDTH - GAP) / 2; }
    private int rows() { return stacked() ? 4 : 11; }
    private int font() { return compact ? 23 : 21; }

    private void layout(StudioCanvas c) {
        String auto = entry == null ? "" : entry.translation();
        String mine = entry == null ? "" : entry.revision();
        String note = entry == null ? "" : entry.note();
        boolean revised = !mine.isBlank(), both = revised && !auto.isBlank();
        String title = revised ? c.tr("ui.readingPage.myTranslation") : auto.isBlank() ? c.tr("ui.readingPage.chineseTranslation") : c.tr("ui.readingPage.automaticTranslation");
        String text = revised ? mine : auto.isBlank() ? EMPTY : auto;
        boolean pair = mode.equals("parallel") || mode.equals("chinese") && both;
        int extent = (pair && !compact ? (WIDTH - GAP) / 2 : WIDTH) - 48;
        var metrics = c.metrics(font());
        second = null;
        switch (mode) {
            case "source" -> first = new Pane(c.tr("ui.readingPage.originalText"), StudioTransferPanel.wrap(metrics, passage.text(), extent));
            case "notes" -> first = new Pane(c.tr("ui.readingPage.laevateinnSAnnotations"), StudioTransferPanel.wrap(metrics,
                    note.isBlank() ? c.tr("ui.readingPage.thisParagraphHasNotYet") : note, extent));
            case "parallel" -> {
                first = new Pane(c.tr("ui.readingPage.originalText"), StudioTransferPanel.wrap(metrics, passage.text(), extent));
                if (both) title += c.tr("ui.readingPage.clickOnChineseToView");
                second = new Pane(title, StudioTransferPanel.wrap(metrics, text, extent));
            }
            case "chinese" -> {
                first = new Pane(title, StudioTransferPanel.wrap(metrics, text, extent));
                if (both) second = new Pane(c.tr("ui.readingPage.automaticTranslation"), StudioTransferPanel.wrap(metrics, auto, extent));
            }
            default -> throw new IllegalArgumentException("未知伴读模式");
        }
        screens = Math.max(pages(first), second == null ? 1 : pages(second));
        var hints = revised ? revisionWarnings : automaticWarnings;
        if (mode.equals("chinese") && both) {
            hints = Stream.concat(hints.stream(), automaticWarnings.stream()).distinct().toList();
        }
        // The seven possible checks fit in two lines without breaking a sentence.
        warning = String.join(" ", hints.subList(0, Math.min(4, hints.size())));
        moreWarnings = hints.size() > 4 ? String.join(" ", hints.subList(4, hints.size())) : "";
    }

    private int pages(Pane pane) { return Math.max(1, Math.ceilDiv(pane.lines.size(), rows())); }

    private void draw(StudioCanvas c, Pane pane, int x, int y, int height) {
        // Keep the shorter column's final screen visible when paging through the longer one.
        int page = Math.min(screen, pages(pane) - 1);
        int width = width();
        var g = c.g;
        g.setColor(PAPER);
        g.fillRoundRect(x, y, width, height, 16, 16);
        g.setColor(RULE);
        g.drawRoundRect(x, y, width, height, 16, 16);
        g.drawLine(x + 20, y + 44, x + width - 20, y + 44);
        c.text(pane.title, x + 21, y + 31, 20, GOLD);
        if (second != null && screens > 1) {
            String position = (page + 1) + " / " + pages(pane);
            c.text(position, x + width - 20 - c.width(position, 17), y + 31, 17, MUTED);
        }
        var clip = g.getClip();
        try {
            g.clipRect(x + 6, y + 46, width - 12, height - 50);
            int start = page * rows();
            for (int i = 0; i < rows() && start + i < pane.lines.size(); i++) {
                c.text(pane.lines.get(start + i), x + 21, y + 74 + i * 30, font(), INK);
            }
        } finally {
            g.setClip(clip);
        }
    }

    private void notices(StudioCanvas c, List<Integer> unreadable) {
        String hint = warning.isEmpty() ? c.tr("ui.readingPage.theTranslationProvidedIsFor") : warning;
        c.text(hint, LEFT, 605, 18, warning.isEmpty() ? MUTED : ALERT);
        if (!moreWarnings.isEmpty()) c.text(moreWarnings, LEFT, 636, 18, ALERT);
        if (unreadable.isEmpty() && moreWarnings.isEmpty()) {
            c.text(c.tr("ui.readingPage.leftAndRightKeysSwitch"), LEFT, 636, 18, MUTED);
        } else if (!unreadable.isEmpty()) {
            int limit = moreWarnings.isEmpty() ? 6 : 2;
            String numbers = unreadable.stream().limit(limit).map(Object::toString).collect(Collectors.joining("、"));
            String pages = c.tr("caption.accountActions.line") + numbers + c.tr("caption.chat.pages") + (unreadable.size() > limit ? c.tr("ui.readingPage.wait") + unreadable.size() + c.tr("caption.chat.pages") : "");
            if (moreWarnings.isEmpty()) {
                c.text(pages + c.tr("ui.readingPage.noTextWasExtractedIt"), LEFT, 636, 18, GOLD);
            } else {
                String notice = c.tr("ui.readingPage.blankOrImagePagesNeed") + pages;
                c.text(notice, LEFT + WIDTH - c.width(notice, 16), 636, 16, GOLD);
            }
        }
        c.g.setColor(RULE);
        c.g.drawLine(LEFT, 653, LEFT + WIDTH, 653);
    }
}
