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
        final int scope;
        int selected = -1;
        boolean collapsed, reading;
        Place place;
        String notice = "";
        private ResearchRun checkpoint;
        private Paper paper;
        private Object times;
        private String activity;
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
            if (checkpoint != s.run || paper != s.paper || times != s.deskTimes
                    || !live.equals(activity) || change != revision || !receipts.equals(delivered)) {
                entries = events.merge(StudioDeskEntries.build(s, delivered));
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
        return s.kind == Notebook.Kind.NOTES && !s.execution.legacy(s.activePaperMode)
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
        String state = choice ? "等你选择" : StudioResources.status(s.run, live);
        c.title("第 " + s.run.step() + " 步  ·  " + state, 69, 201, 21, INK);
        String info = !v.notice.isBlank() ? v.notice : s.automationLine();
        if (choice && v.notice.isBlank()) info = references
                ? "离开后仍会等待。跳过不算核验通过。" : "请在下方回答，发送后自动继续。";
        if (info.isBlank()) info = StudioReview.interruptionNotice(s.run);
        if (info.isBlank()) info = StudioResearch.attempts(s.run);
        int width = v.collapsed ? 1306 : 846;
        boolean longNotice = !v.notice.isBlank() && (info.contains("\n") || c.width(info, 16) > width - 415);
        if (longNotice) c.lines(info, 350, 185, width - 409, 14, 2, GOLD);
        else c.lines(info, 350, 200, width - 409, 16, 1, GOLD);
        c.button("desk_graph", v.collapsed ? "显示节点" : "收起节点", 68 + width - 109, 176, 109, 32, false, false);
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
        v.feed.paint(c, v.rows(s), 68, 215, width, feedHeight);
        if (edit) {
            boolean canSend = !references || s.progress.isEmpty() && !s.automating();
            if (references) {
                int half = (width - 14) / 2;
                referenceButton(c, "desk_reference_retry", "再试一次  ·  重新核对引用", 68, half, true, canSend);
                referenceButton(c, "desk_reference_next", "跳到第 7 步  ·  保留未核项", 68 + half + 14, half, false, canSend);
            }
            if (proposal || queued) {
                int buttons = (proposal ? 2 : 0) + (queued ? 1 : 0);
                int part = (width + 14) / buttons;
                if (proposal) {
                    referenceButton(c, "desk_change", "查看并确认变更", 68, part - 14, true, true);
                    referenceButton(c, "desk_decline", "保留原要求", 68 + part, part - 14, false, true);
                }
                if (queued) referenceButton(c, "desk_recall", "撤回末条排队消息",
                        68 + part * (buttons - 1), part - 14, false, true);
            }
            String hint = v.events.failed() ? "本机进度记录写入失败，离开前请检查存档。"
                    : references ? "也可以写下其他做法，发送后立即交给 Codex。"
                    : choice ? "在这里回答，发送后会按你的选择继续研究。"
                    : !s.automating() ? "插话保存在本篇，研究继续时送达。"
                    : "对话仅发给本篇主笔，研究变更需确认。";
            v.composer.paint(c, 68, 715, width, 145, focused, canSend, hint);
        }
        if (!v.collapsed) {
            c.button("chat", "单独" + StudioCanvas.chatLabel(s), 948, 811, 205, 42, false, true);
            c.button("research_record", "研究记录", 1167, 811, 205, 42, false, false);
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
