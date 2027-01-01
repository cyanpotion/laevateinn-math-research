package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import java.awt.Color;

/** The paper's conversation and its PDF share the same title and view selector. */
final class StudioDeskPdf {
    private static final Color INK = new Color(0x143e37), GOLD = new Color(0x89591c);
    private static final Color RULE = new Color(0xccb487), MUTED = new Color(0x52665c);

    private StudioDeskPdf() { }

    static boolean active(ResearchSession s) {
        return s.screen == ResearchSession.Screen.READER && s.reading == null && StudioResearch.hasRecord(s);
    }

    // Use only the shelf snapshot while painting. A source-only save must not displace a readable PDF.
    static int adjacent(ResearchSession s, int direction) {
        if (direction == 0 || s.paper == null) return 0;
        int step = Integer.signum(direction);
        return readable(s, s.edition + step, step);
    }

    static int latest(ResearchSession s) {
        return s.paper == null ? 0 : readable(s, s.paper.versions().size(), -1);
    }

    private static int readable(ResearchSession s, int from, int step) {
        var versions = s.paper.versions();
        for (int number = from; number > 0 && number <= versions.size(); number += step) {
            var v = versions.get(number - 1);
            if (v.number() == number && v.pdf().isPresent()) return number;
        }
        return 0;
    }

    static void paint(StudioCanvas c, ResearchSession s, boolean visible) {
        boolean busy = !s.progress.isEmpty();
        StudioPaperHeader.paint(c, s, StudioPaperHeader.Tab.PDF);
        if (visible) {
            c.publicationButton(s, "chat", c.tr("ui.deskPdf.explainItSeparately"), 1276, 680, 104, 40, false);
            String status = s.edition < s.paper.versions().size() ? c.tr("caption.assistants.historicalVersionIsReadOnly")
                    : s.kind == Notebook.Kind.COMPLETED ? c.tr("caption.desk.hasBeenShelved") : c.tr("ui.deskPdf.latestArchives");
            c.text(status, 64, 241, 16, GOLD);
            c.text(c.tr("ui.deskPdf.leftAndRightKeysFor"), 62, 540, 15, INK);
            c.text(c.tr("ui.deskPdf.useTheUpAndDown"), 62, 566, 15, INK);
            c.text(c.tr("ui.deskPdf.pressEscToReturnTo"), 62, 592, 15, INK);
        }

        int latest = latest(s);
        if (!visible) {
            String hint = latest == 0 ? c.tr("ui.deskPdf.thePdfHasNotBeen") : c.tr("ui.deskPdf.noPdfFilesAvailableFor");
            c.text(hint, 720 - c.width(hint, 24) / 2, 474, 24, MUTED);
            if (latest == 0) {
                footer(c, s, busy, false);
                return;
            }
        }
        c.g.setColor(RULE);
        c.g.drawLine(60, 801, 1380, 801);
        if (adjacent(s, -1) != 0) c.button("older", c.tr("ui.desk.previousVersion"), 60, 812, 112, 44, false, false);
        else c.disabledButton(c.tr("ui.desk.previousVersion"), 60, 812, 112, 44);
        if (adjacent(s, 1) != 0) c.button("newer", c.tr("ui.desk.nextVersion"), 184, 812, 112, 44, false, false);
        else c.disabledButton(c.tr("ui.desk.nextVersion"), 184, 812, 112, 44);
        if (s.edition > 1) c.button("diff", c.tr("ui.deskPdf.comparisonOfPreviousVersionsOf"), 308, 812, 126, 44, false, false);
        if (latest > 0 && latest != s.edition) c.text(c.tr("caption.accountActions.line") + latest + c.tr("ui.deskPdf.theVersionIsReadable"), 456, 841, 20, GOLD);
        footer(c, s, busy, visible);
    }

    private static void footer(StudioCanvas c, ResearchSession s, boolean busy, boolean visible) {
        String message = s.displayMessage();
        int y = message.contains("\n") || c.width(message, 16) > 532 ? 829 : 840;
        c.lines(message, 640, y, 538, 16, 2, MUTED);
        if (busy) c.button("cancel", c.tr("ui.accountInput.cancel"), 1196, 812, 179, 44, false, true);
        else if (visible) c.button("desk_cite", s.readTools.passage(s) == null ? c.tr("ui.deskPdf.citingQuestionsFromThisPage") : c.tr("ui.deskPdf.quotingThisParagraphToAsk"),
                1196, 812, 179, 44, true, true);
    }
}
