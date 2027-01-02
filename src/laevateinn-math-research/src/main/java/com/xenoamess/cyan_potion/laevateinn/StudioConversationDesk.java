package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore.Paper;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import java.awt.Color;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** View state is local to a particular collection and manuscript. Never use the general chat thread here. */
final class StudioConversationDesk implements AutoCloseable {
    private static final Color INK = new Color(0x143e37), GOLD = new Color(0x92591a), RULE = new Color(0xcfb989);
    private record Key(Path shelf, String id) {}
    record Place(int edition, int page, int zoom, int offset) {}
    private final Map<Key, View> views = new HashMap<>();
    private int serial;
    boolean focused, dragging;

    static final class View {
        final StudioDeskComposer composer = new StudioDeskComposer();
        final StudioDeskFeed feed = new StudioDeskFeed();
        final StudioDeskActivity events;
        final StudioTaskClock clock = new StudioTaskClock();
        private long lastSecond;
        private String round = "";

        void progress(int step, int group, int attempt) {
            String incoming = step + "/" + group + "/" + attempt;
            long now = System.nanoTime();
            if (incoming.equals(round)) clock.event(now);
            else clock.start(now);
            round = incoming;
        }

        boolean tick(long now) {
            long second = now / 1_000_000_000L;
            if (lastSecond == second) return false;
            lastSecond = second;
            return true;
        }
        final int scope;
        int selected = -1;
        boolean collapsed, reading;
        Place place;
        String notice = "";
        private ResearchRun checkpoint;
        private Paper paper;
        private Object times;
        private String activity;
        private boolean english;
        private List<StudioDeskEntries.Entry> entries;
        private long revision;
        private Set<UUID> receipts = Set.of();

        View(StudioDeskActivity events, int scope) {
            this.events = events;
            this.scope = scope;
        }

        List<StudioDeskEntries.Entry> rows(ResearchSession s) {
            String live = s.automating() ? s.automationLine() : "";
            long change = events.revision();
            Set<UUID> delivered = s.confirmedInstructions();
            if (checkpoint != s.run || paper != s.paper || times != s.deskTimes || english != s.language.english()
                    || !live.equals(activity) || change != revision || !receipts.equals(delivered)) {
                entries = events.merge(StudioDeskEntries.build(s, delivered));
                english = s.language.english();
                receipts = delivered;
                revision = change;
                checkpoint = s.run;
                paper = s.paper;
                times = s.deskTimes;
                activity = live;
            }
            return entries;
        }
    }

    View view(ResearchSession s, String id) {
        return views.computeIfAbsent(new Key(s.collection, id), key -> new View(
                new StudioDeskActivity(s.profile, key.shelf(), id), ++serial + 500_000_000));
    }

    View current(ResearchSession s) { return view(s, s.paper.id()); }

    static boolean active(ResearchSession s) {
        return !s.manuscriptTools && s.screen == ResearchSession.Screen.DESK && StudioResearch.hasRecord(s);
    }

    static boolean editable(ResearchSession s) {
        return active(s) && editableAfterReading(s);
    }

    static boolean editableAfterReading(ResearchSession s) {
        return s.kind == Notebook.Kind.NOTES
                && switch (s.run.phase()) {
                    case POOL, SHELVED, FAILED -> false;
                    default -> true;
                };
    }

    void blur() { focused = dragging = false; }

    void bookmark(ResearchSession s) {
        if (StudioDeskPdf.active(s) && s.pdf != null)
            current(s).place = new Place(s.edition, s.page, s.readZoom, s.readOffset);
    }

    void paint(StudioCanvas c, ResearchSession s) {
        var v = current(s);
        StudioPaperHeader.paint(c, s, StudioPaperHeader.Tab.CONVERSATION);
        boolean live = s.automating() && !StudioResearch.currentActivity(s.run, s.automationLine()).isEmpty();
        boolean references = s.run.awaitingReferenceChoice();
        boolean choice = ResearchPilot.awaitingChoice(s.run);
        String state = choice ? c.tr("caption.deskEntries.waitForYourChoice") : c.caption(StudioResources.status(s.run, live));
        var mood = choice ? StudioMood.CURIOUS : live ? StudioMood.FOCUSED
                : switch (s.run.phase()) {
                    case FAILED -> StudioMood.WORRIED;
                    case SHELVED -> StudioMood.PROUD;
                    default -> StudioMood.LISTENING;
                };
        mood.paint(c.g, 66, 171, 40);
        c.boundedTitle(c.format("research.step", "number", s.run.step(), "state", state), 115, 201, 21, 226, INK);
        String info = !v.notice.isBlank() ? v.notice : s.automationLine();
        if (choice && v.notice.isBlank()) info = references
                ? c.tr("ui.conversationDesk.evenAfterLeavingOneWill") : c.tr("ui.conversationDesk.pleaseAnswerBelowAfterSubmission");
        if (info.isBlank()) info = ReportText.display(c.language, () -> StudioReview.interruptionNotice(s.run));
        if (info.isBlank()) info = StudioResearch.attempts(c, s.run);
        int width = v.collapsed ? 1306 : 846;
        boolean thread = editable(s) && !s.automating() && s.progress.isEmpty()
                && s.activePaperMode == StudioExecution.Mode.CODEX;
        int infoWidth = width - 409 - (thread ? 109 : 0);
        boolean longNotice = !v.notice.isBlank() && (info.contains("\n") || c.width(info, 16) > infoWidth - 6);
        if (live && !choice && v.notice.isBlank()) {
            String activity = StudioResearch.currentActivity(s.run, info);
            String timing = v.clock.show(c.language, System.nanoTime());
            c.boundedText(timing, 350, 184, 14, width - 409, GOLD);
            c.boundedText(StudioActivityStyle.progress(c.language, activity), 350, 204, 15, width - 409, INK);
        } else if (longNotice) c.lines(c.caption(info), 350, 185, infoWidth, 14, 2, GOLD);
        else c.lines(c.caption(info), 350, 200, infoWidth, 16, 1, GOLD);
        if (thread) c.button("desk_threads", c.tr("threads.writer"), 68 + width - 218, 176, 100, 32, false, true);
        c.button("desk_graph", v.collapsed ? c.tr("ui.conversationDesk.showSteps") : c.tr("ui.conversationDesk.hideSteps"), 68 + width - 109, 176, 109, 32, false, false);
        if (!v.collapsed) {
            c.g.setColor(RULE);
            c.g.drawLine(929, 187, 929, 851);
            StudioDeskGraph.paint(c, s, v.selected, 945, 187, 434, 613);
        }
        boolean edit = editable(s);
        int feedHeight = edit ? 488 : 625;
        boolean proposal = edit && !references && s.run.proposal().isPresent();
        boolean queued = edit && !references && s.run.queuedMessage().isPresent();
        if (edit && (references || proposal || queued)) feedHeight -= 58;
        v.feed.paint(c, v.rows(s), 68, 215, width, feedHeight, s.questions.inline.current(s));
        if (edit) {
            boolean canSend = !references || s.progress.isEmpty() && !s.automating();
            if (references) {
                int half = (width - 14) / 2;
                referenceButton(c, "desk_reference_retry", c.tr("ui.conversationDesk.tryAgainPleaseRecheckThe"), 68, half, true, canSend);
                referenceButton(c, "desk_reference_next", c.tr("ui.conversationDesk.jumpToStep7Keep"), 68 + half + 14, half, false, canSend);
            }
            if (proposal || queued) {
                int buttons = (proposal ? 2 : 0) + (queued ? 1 : 0);
                int part = (width + 14) / buttons;
                if (proposal) {
                    referenceButton(c, "desk_change", c.tr("ui.conversationDesk.checkAndConfirmTheChanges"), 68, part - 14, true, true);
                    referenceButton(c, "desk_decline", c.tr("ui.conversationDesk.keepTheOriginalRequirementsIntact"), 68 + part, part - 14, false, true);
                }
                if (queued) referenceButton(c, "desk_recall", c.tr("ui.conversationDesk.recallTheLastMessageIn"),
                        68 + part * (buttons - 1), part - 14, false, true);
            }
            String hint = v.events.failed() ? c.tr("ui.conversationDesk.failedToWriteTheProgress")
                    : references ? c.tr("ui.conversationDesk.youCanAlsoWriteDown")
                    : choice ? c.tr("ui.conversationDesk.iWillRespondHereAfter")
                    : !s.automating() ? c.tr("ui.conversationDesk.theSteerWillBeSaved")
                    : c.tr("ui.conversationDesk.theConversationIsOnlySent");
            v.composer.paint(c, 68, 715, width, 145, focused, canSend, hint);
        }
        if (!v.collapsed) {
            c.button("chat", c.tr("ui.conversationDesk.private") + c.caption(StudioCanvas.chatLabel(s)), 948, 811, 205, 42, false, true);
            c.button("research_record", c.tr("ui.conversationDesk.researchLog"), 1167, 811, 205, 42, false, false);
        }
    }

    private static void referenceButton(StudioCanvas c, String id, String label, int x, int width,
                                        boolean gold, boolean enabled) {
        if (enabled) c.button(id, label, x, 657, width, 44, gold, true);
        else c.disabledButton(label, x, 657, width, 44);
    }

    @Override public void close() {
        views.values().forEach(v -> v.events.close());
        views.clear();
        blur();
    }
}
