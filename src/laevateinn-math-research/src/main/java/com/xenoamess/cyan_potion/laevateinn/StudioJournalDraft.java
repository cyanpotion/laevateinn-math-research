package com.xenoamess.cyan_potion.laevateinn;

import static com.xenoamess.cyan_potion.laevateinn.ReportText.reportText;

import com.xenoamess.cyan_potion.laevateinn.autopilot.JournalDraft;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;

import java.io.IOException;

/** Only the local report worker reads the unadopted survey. */
final class StudioJournalDraft {
    static final String TITLE = "选刊草案 · 只读";
    private static final String UNAVAILABLE = "无法核对最近的选刊草案，请重新打开本篇研究记录。";

    private StudioJournalDraft() { }

    static boolean available(ResearchRun run) {
        return JournalDraft.latestIndex(run) >= 0;
    }

    static String report(Notebook book, ResearchRun run) {
        int index = JournalDraft.latestIndex(run);
        if (index < 0) return reportText(UNAVAILABLE);
        try {
            var draft = JournalDraft.read(book, run, index);
            return draft.isEmpty() ? reportText(UNAVAILABLE) : draft.orElseThrow().report();
        } catch (IOException | SecurityException unavailable) {
            return reportText(UNAVAILABLE);
        }
    }
}
