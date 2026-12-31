package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;

import java.awt.Color;

/** Keep the same manuscript, page selectors and research action in place across all three views. */
final class StudioPaperHeader {
    enum Tab { CONVERSATION, PDF, TOOLS }

    private static final Color INK = new Color(0x143e37), RULE = new Color(0xcfb989);
    private static final int Y = 110, HEIGHT = 45;

    private StudioPaperHeader() { }

    static void paint(StudioCanvas c, ResearchSession s, Tab selected) {
        boolean research = StudioResearch.hasRecord(s);
        if (s.paper != null) {
            var clip = c.g.getClip();
            try {
                c.g.clipRect(64, 106, 370, 51);
                c.lines(StudioPool.preview(s.displayTitle(s.paper)), 67, 142, 348, 25, 1, INK);
            } finally {
                c.g.setClip(clip);
            }
            c.button("paper_rename", "改名", 446, Y, 80, HEIGHT, false, true);
            c.button("project_zip", "导出论文工程", 540, Y, 184, HEIGHT, false, true);
        } else c.title("论文工具", 67, 142, 25, INK);
        if (research) tab(c, "reader_close", "研究对话", 740, selected == Tab.CONVERSATION);
        if (research || s.pdf != null && s.pages > 0) tab(c, "reader", "论文 PDF", 895, selected == Tab.PDF);
        tab(c, "paper_tools", "版本与工具", 1050, selected == Tab.TOOLS);
        if (research) primary(c, s);
        c.g.setColor(RULE);
        c.g.drawLine(66, 167, 1375, 167);
    }

    private static void tab(StudioCanvas c, String id, String label, int x, boolean selected) {
        if (!selected) {
            c.button(id, label, x, Y, 145, HEIGHT, false, false);
            return;
        }
        c.g.setColor(new Color(0xffe3ae));
        c.g.fillRoundRect(x, Y, 145, HEIGHT, 14, 14);
        c.g.setColor(INK);
        c.g.fillRoundRect(x + 12, Y + HEIGHT - 3, 121, 3, 3, 3);
        c.text(label, x + (145 - c.width(label, 22)) / 2, Y + 31, 22, INK);
    }

    private static void primary(StudioCanvas c, ResearchSession s) {
        if (s.kind != Notebook.Kind.NOTES || s.execution.legacy(s.activePaperMode)) return;
        var run = s.run;
        if (run.awaitingReferenceChoice()) return;
        var status = run.status();
        String id, text;
        if (status == ResearchRun.Status.PAUSED || status == ResearchRun.Status.STOPPED) {
            id = "desk_resume";
            text = "继续";
        } else if (s.automating() || s.awaitingOpening()) {
            id = "pause";
            text = "暂停";
        } else if (StudioReview.awaitingReceipt(run)) {
            id = "desk_receipt";
            text = "核对原请求";
        } else if (status == ResearchRun.Status.LIMIT || status == ResearchRun.Status.COLLISION) {
            id = "desk_decide";
            text = StudioResearch.decisionLabel(run);
        } else if (status == ResearchRun.Status.BLOCKED) {
            if (ResearchPilot.awaitingChoice(run)) return;
            id = "desk_retry";
            text = "重试本轮";
        } else if (status == ResearchRun.Status.READY) {
            id = "auto_start";
            text = run.history().isEmpty() ? "开始研究" : "继续研究";
        } else return;
        c.publicationButton(s, id, text, 1210, Y, 165, HEIGHT, !s.automating());
    }
}
