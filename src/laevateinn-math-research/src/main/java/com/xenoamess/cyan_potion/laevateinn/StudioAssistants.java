package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;

import java.awt.Color;
import java.util.List;

/** The left column opens a report. Only the desktop may open a form in the right column. */
final class StudioAssistants {
    private static final Color INK = new Color(0x143e37), GOLD = new Color(0x97601e);
    private static final Color RULE = new Color(0xccb487), MUTED = new Color(0x57685f);

    private record Entry(String key, String name, String description, String action) { }

    private static final List<Entry> ENTRIES = List.of(
            new Entry("prior", "前作对照", "比较前人结果与本文的条件和结论。", "填写对照"),
            new Entry("claims", "数学结论", "梳理定理、引理和待补的证明。", "整理结论"),
            new Entry("venues", "期刊选择", "比较候选期刊，记录投稿政策出处。", "记录政策"),
            new Entry("auditdesk", "审稿轮次", "对照历次评分，跟进审稿意见。", "录入评分"),
            new Entry("refdesk", "引用核验", "逐处核对引用，记录原文依据。", "记录证据"),
            new Entry("leandesk", "Lean 草稿", "整理证明草稿，保存时不会运行 Lean。", "编辑草稿"),
            new Entry("texdesk", "TeX 原稿", "查看本版排版源码和正文。", "编辑原稿"),
            new Entry("lessonsdesk", "研究经验", "记下解题思路、弯路和改进办法。", "写下经验"),
            new Entry("preprints", "预印本预检", "检查公开信息，填写后不会发布。", "填写信息"),
            new Entry("letters", "投稿附信", "说明论文贡献，独立准备投稿信。", "编辑附信"),
            new Entry("ideas", "猜想簿", "收集猜想、反例和待验证的思路。", "记录猜想"),
            new Entry("meetings", "圆桌讨论", "整理不同观点和有待解决的分歧。", "整理讨论"),
            new Entry("crosspaper", "跨文检索", "按词句搜索本篇或本机书架。", "输入关键词"),
            new Entry("bibdesk", "文献库", "整理文献条目和引用键。", "整理文献"),
            new Entry("sources", "资料档案", "记录研究资料的来源和用途。", "登记资料"),
            new Entry("revisiondesk", "修订说明", "说明每条审稿意见对应的修改。", "编写说明"));
    private static final int PER_PAGE = 4;
    static final int PAGES = Math.ceilDiv(ENTRIES.size(), PER_PAGE);

    private StudioAssistants() { }

    // Rendering only consults the open session. Each desk rechecks the archived files when used.
    private static String restriction(ResearchSession s, String key) {
        if (!s.progress.isEmpty()) return "请稍候";
        if (s.edition != s.paper.versions().size() && !key.equals("ideas")) return "历史版只读";
        boolean imported = s.kind == Notebook.Kind.IMPORTED;
        boolean missingPdf = s.paper.versions().get(s.edition - 1).pdf().isEmpty();
        return switch (key) {
            case "claims", "leandesk" -> s.kind == Notebook.Kind.NOTES ? null : "需研究笔记";
            case "texdesk" -> s.kind == Notebook.Kind.NOTES && s.run != null ? null : "需可编辑原稿";
            case "refdesk", "revisiondesk" -> imported ? "需正文原稿" : null;
            case "preprints" -> missingPdf ? "需归档 PDF" : null;
            case "letters", "ideas" -> imported && missingPdf ? "需归档 PDF" : null;
            default -> null;
        };
    }

    static void paint(StudioCanvas c, ResearchSession s, int page) {
        int current = Math.clamp(page, 0, PAGES - 1);
        c.title(c.tr("ui.assistants.researchAssistant"), 78, 159, 36, INK);
        c.text(c.tr("caption.accountActions.line") + (current + 1) + " / " + PAGES + c.tr("caption.chat.pages"), 733, 155, 19, GOLD);
        if (s.paper == null) {
            c.text(c.tr("ui.assistants.pleaseOpenAPaperFrom"), 82, 204, 20, MUTED);
            return;
        }
        c.lines(s.paper.title(), 81, 201, 743, 21, 1, INK);
        var editions = s.paper.versions();
        if (s.edition < 1 || s.edition > editions.size() || editions.get(s.edition - 1).number() != s.edition) {
            c.text(editions.isEmpty() ? c.tr("ui.assistants.afterSavingTheFirstVersion") : c.tr("ui.assistants.pleaseFirstSelectTheSaved"),
                    82, 256, 19, MUTED);
            return;
        }
        boolean latest = s.edition == editions.size();
        boolean ready = s.progress.isEmpty();
        if (ready) c.button("excerpt_index", c.tr("caption.researchSession.excerptIndex"), 552, 122, 152, 44, false, false);
        c.text(c.format("library.edition", "edition", s.edition) + (latest ? c.tr("ui.assistants.latestVersion") : c.tr("ui.assistants.historicalVersions")), 256, 156, 18, GOLD);
        c.title(c.tr("ui.assistants.browseReports"), 82, 249, 22, GOLD);
        c.title(c.tr("ui.assistants.uses"), 294, 249, 22, GOLD);
        c.title(c.tr("ui.assistants.localOperations"), 679, 249, 22, GOLD);
        int first = current * PER_PAGE;
        for (int i = 0; i < PER_PAGE && first + i < ENTRIES.size(); i++) {
            var item = ENTRIES.get(first + i);
            int y = 283 + i * 84;
            c.g.setColor(RULE);
            c.g.drawLine(82, y - 17, 833, y - 17);
            if (ready) c.button("helper_" + item.key(), c.caption(item.name()), 82, y, 184, 49, false, false);
            else c.text(c.caption(item.name()), 83, y + 32, 20, MUTED);
            String reason = restriction(s, item.key());
            if (!latest && item.key().equals("ideas") && reason == null) {
                c.lines(c.tr("ui.assistants.searchForPredictionsInThis"), 294, y + 31, 368, 18, 1, INK);
                c.button("edit_" + StudioAssistantActions.IDEA_HISTORY, c.tr("ui.assistants.searchingAndReviewing"), 677, y, 156, 49, false, true);
                continue;
            }
            if (item.key().equals("claims") && StudioProofCorrection.available(s)) {
                c.lines(c.tr("ui.assistants.verification"), 294, y + 17, 58, 17, 2, INK);
                c.button(StudioProofCorrection.TRIAL, c.tr("ui.assistants.trialCompilationInTemporaryStorage"), 361, y, 144, 49, false, true);
                c.button(StudioProofCorrection.BUTTON, c.tr("ui.assistants.proofreadingTemporaryStorage"), 519, y, 144, 49, false, true);
            } else if (item.key().equals("auditdesk") && reason == null && s.edition > 1 && s.editor != null) {
                c.lines(c.format("assistants.reviewVersions", "current", s.edition, "previous", s.edition - 1),
                        294, y + 17, 216, 17, 2, INK);
                c.button("edit_" + StudioAssistantActions.PREVIOUS_REVIEW, c.tr("caption.researchSession.reEvaluationOfPreviousVersions"), 519, y, 144, 49, false, true);
            } else if (c.language.english()) {
                c.lines(c.caption(item.description()), 294, y + 17, 368, 17, 2, INK);
            } else c.lines(c.caption(item.description()), 294, y + 31, 368, 18, 1, INK);
            if (reason == null) c.button("edit_" + item.key(), c.caption(item.action()), 677, y, 156, 49, true, true);
            else c.text(c.caption(reason), 680, y + 31, 18, MUTED);
        }
        c.g.setColor(RULE);
        c.g.drawLine(82, 603, 833, 603);
        if (!ready) {
            c.text(c.tr("ui.assistants.theTaskIsCurrentlyBeing"), 83, 663, 18, MUTED);
            return;
        }
        String hint = !latest ? c.tr("ui.assistants.theseHistoricalVersionsAreFor")
                : s.kind == Notebook.Kind.IMPORTED ? c.tr("ui.assistants.importingPdfsIsOnlyAvailable")
                : s.kind == Notebook.Kind.COMPLETED ? c.tr("ui.assistants.shelvedAdditionalInformationIsAvailable")
                : c.tr("ui.assistants.clickOnTheLeftSide");
        c.lines(c.caption(hint), 83, 654, 476, 17, 2, MUTED);
        if (current > 0) c.button("help_prev", c.tr("ui.accounts.prev"), 572, 630, 122, 48, false, false);
        if (current + 1 < PAGES) c.button("help_next", c.tr("ui.accounts.next"), 711, 630, 122, 48, false, false);
    }
}
