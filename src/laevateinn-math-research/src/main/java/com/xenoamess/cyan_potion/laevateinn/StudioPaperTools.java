package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import java.awt.Color;

/** Desk tools for the selected edition. Rendering never starts a scan or exports files. */
final class StudioPaperTools {
    private static final Color INK = new Color(0x143e37), GOLD = new Color(0x97601e);
    private static final Color RULE = new Color(0xccb487), MUTED = new Color(0x57685f);

    private StudioPaperTools() { }

    static void paint(StudioCanvas c, ResearchSession s) {
        boolean saved = s.paper != null && s.edition > 0 && s.edition <= s.paper.versions().size()
                && s.paper.versions().get(s.edition - 1).number() == s.edition;
        boolean hasRecord = StudioResearch.hasRecord(s);
        boolean editable = saved && s.edition == s.paper.versions().size()
                && s.kind == Notebook.Kind.NOTES && hasRecord;
        boolean imported = s.kind == Notebook.Kind.IMPORTED;
        boolean pdf = saved && s.paper.versions().get(s.edition - 1).pdf().isPresent();
        boolean missingImport = imported && !pdf && !s.legacyText;
        boolean old = saved && s.edition < s.paper.versions().size();
        StudioPaperHeader.paint(c, s, StudioPaperHeader.Tab.TOOLS);
        if (saved) {
            String status = imported ? c.tr("ui.paperTools.importingReplicasReadOnlyMode") : old ? c.tr("ui.paperTools.historicalVersionsReadOnly")
                    : editable ? c.tr("ui.desk.localDraft") : s.kind == Notebook.Kind.COMPLETED ? c.tr("ui.paperTools.shelvedReadOnly") : c.tr("ui.desk.readOnly");
            c.title(c.format("library.edition", "edition", s.edition) + status, 68, 213, 23, INK);
        } else {
            String status = s.paper == null ? c.tr("ui.paperTools.pleaseFirstSelectThePaper")
                    : hasRecord && s.paper.versions().isEmpty() ? c.tr("ui.paperTools.theFirstVersionHasNot") : c.tr("ui.paperTools.noSavedVersionsHaveBeen");
            c.title(status, 68, 213, 23, INK);
        }
        if (s.execution.debugEnabled()) c.button("literature_watch", c.tr("ui.paperTools.literatureWatch"), 824, 182, 150, 45, false, false);
        if (s.paper != null) {
            if (!imported || saved)
                c.button("folder", imported ? c.tr("ui.paperTools.openTheReplicaDirectory") : c.tr("ui.paperTools.openThePaperCatalog"), 989, 182, 184, 45, false, true);
            c.button("manuscript_back", c.tr("ui.paperTools.returnTheManuscript"), 1188, 182, 187, 45, true, false);
        }

        c.g.setColor(RULE);
        c.g.drawLine(798, 253, 798, 712);
        section(c, hasRecord ? c.tr("ui.paperTools.researchPapers") : c.tr("ui.paperTools.manuscriptReview"), 68, 272, 769);
        if (hasRecord) {
            c.button("manuscript", c.tr("ui.paperTools.manuscriptOperations"), 68, 294, 138, 44, false, false);
            c.button("research_record", c.tr("ui.conversationDesk.researchLog"), 218, 294, 138, 44, false, false);
            if (s.progress.isEmpty()) c.button("timeline", c.tr("caption.researchSession.researchProcess"), 368, 294, 138, 44, false, false);
        } else if (imported && saved) c.button("assistants", c.tr("ui.assistants.researchAssistant"), 68, 294, 138, 44, false, false);
        if (saved && !imported && s.edition > 1)
            c.button("diff", c.tr("ui.desk.compareWithThePreviousVersion"), hasRecord ? 518 : 68, 294, 131, 44, false, false);
        if (old) c.button("newer", c.tr("ui.desk.nextVersion"), hasRecord ? 661 : 218, 294, 108, 44, false, false);

        if (editable) {
            entry(c, "preflight", c.tr("ui.paperTools.sourceCodePreCheck"), c.tr("ui.paperTools.onlyTheReadOnlyVersion"), 363, false);
            entry(c, "citations", c.tr("ui.paperTools.referenceIndex"), c.tr("ui.paperTools.locateCitationAndReferenceKeys"), 433, false);
        } else {
            c.title(c.tr("ui.paperTools.sourceCodePreCheckingAnd"), 68, 390, 21, MUTED);
            String hint;
            if (missingImport) hint = c.tr("ui.paperTools.failedToImportTheReplicas");
            else if (!saved) hint = c.tr("ui.paperTools.onceTheFirstDraftOf");
            else if (s.legacyText) hint = c.tr("ui.paperTools.historicalMaterialsAreForReference");
            else if (imported) hint = c.tr("ui.paperTools.onlyPdfFilesHaveBeen");
            else if (s.kind == Notebook.Kind.COMPLETED) hint = c.tr("ui.paperTools.thePaperBeingShelvedIs");
            else if (old && hasRecord) {
                hint = c.tr("ui.paperTools.bothChecksAreOnlyApplicable")
                        + s.paper.versions().size() + c.tr("ui.paperTools.afterLoadingTheVersionOpen");
            } else hint = c.tr("ui.paperTools.thisNoteLacksResearchRecords");
            c.lines(hint, 68, 431, 701, 19, 2, MUTED);
        }
        section(c, c.tr("ui.paperTools.localEnvironment"), 68, 534, 769);
        entry(c, "check_library", c.tr("ui.desk.checkThePaperDatabase"), c.tr("ui.paperTools.readOnlyCheckOfThe"), 559, false);
        entry(c, "tools_scan", c.tr("ui.paperTools.researchToolsForFindingInformation"), c.tr("ui.paperTools.theToolForSearchingOn"), 629, true);

        section(c, c.tr("ui.paperTools.originalManuscriptSnapshot"), 824, 272, 1375);
        String archive = saved ? String.format(java.util.Locale.ROOT, "editions/v%03d/", s.edition) : "";
        if (missingImport) {
            c.lines(c.tr("ui.paperTools.noPdfHasBeenFound"), 824, 325, 551, 19, 2, MUTED);
            if (saved) c.text(c.tr("ui.paperTools.pleaseCheckTheMissingFiles") + archive + "main.pdf", 824, 404, 17, MUTED);
        } else if (saved) {
            if (s.legacyText && !pdf) {
                c.lines(c.tr("ui.paperTools.thisEditionContainsOldDrafts"), 824, 325, 551, 19, 2, MUTED);
                c.text(c.tr("ui.paperTools.mainTextPosition") + archive + "main.tex", 824, 404, 17, MUTED);
            } else {
                String contents = imported ? c.tr("ui.paperTools.onlyACopyOfThe")
                        : pdf ? c.tr("ui.paperTools.byDefaultTheSourceCode") : c.tr("ui.paperTools.onlyTheSourceCodeFor");
                c.button("export_zip", c.tr("ui.paperTools.exportTheManuscriptSnapshot"), 824, 294, 184, 45, true, true);
                c.lines(contents + c.tr("ui.paperTools.theFileMayContainBylines"), 824, 387, 551, 19, 2, INK);
                c.text(c.tr("ui.paperTools.thisVersionOfTheArchive") + archive + (imported ? "main.pdf" : "main.tex"), 824, 464, 17, MUTED);
            }
        } else {
            c.lines(s.paper == null ? c.tr("ui.paperTools.pleaseOpenThePaperOn") : c.tr("ui.paperTools.afterSavingTheFirstDraft"),
                    824, 325, 551, 19, 2, MUTED);
        }
        section(c, c.tr("ui.paperTools.maskingAndReproductionPackages"), 824, 534, 1375);
        c.publicationButton(s, "verify_zip", c.tr("ui.library.rebuildZip"), 824, 559, 184, 49, false);
        if (saved && !imported) c.publicationButton(s, "rebuild_zip", c.tr("ui.paperTools.rebuildTheMaskingPackage"), 1024, 559, 184, 49, false);
        c.lines(c.tr("ui.paperTools.selectAnExistingMaskingPackage"), 824, 659, 551, 18, 2, INK);
        footer(c, s);
    }

    private static void section(StudioCanvas c, String title, int x, int y, int right) {
        c.title(title, x, y, 23, GOLD);
        c.g.setColor(RULE);
        c.g.drawLine(x + c.width(title, 23) + 20, y - 8, right, y - 8);
    }

    private static void entry(StudioCanvas c, String id, String label, String note, int y, boolean nativeOnly) {
        c.button(id, label, 68, y, 184, 49, false, nativeOnly);
        c.lines(note, 272, y + 31, 496, 18, 2, INK);
    }

    private static void footer(StudioCanvas c, ResearchSession s) {
        c.g.setColor(RULE);
        c.g.drawLine(68, 737, 1375, 737);
        boolean busy = !s.progress.isEmpty();
        boolean replying = !busy && s.chat.busy();
        String message = s.displayMessage();
        int width = s.canQueueConversation() ? 795 : s.canSteer() || replying ? 947 : 1090;
        int y = message.contains("\n") || c.width(message, 18) > width - 6 ? 782 : 812;
        c.lines(message, 68, y, width, 18, 3, MUTED);
        if (s.canQueueConversation()) c.button("next_message", s.hasQueuedConversation() ? c.tr("ui.room.editTheQueue") : c.tr("caption.chat.queue"),
                894, 782, 130, 47, false, true);
        if (s.canSteer()) c.button("steer", c.tr("ui.room.steer"), 1040, 782, 130, 47, true, true);
        else if (replying) c.button("cancel", c.tr("ui.room.stopReply"), 1040, 782, 130, 47, false, true);
        if (busy) c.button("cancel", c.tr("ui.accountInput.cancel"), 1188, 782, 187, 47, false, true);
        else c.button("chat", s.chat.anyBusy() ? c.tr("ui.room.backToChat") : c.caption(StudioCanvas.chatLabel(s)),
                1188, 782, 187, 47, false, true);
    }
}
