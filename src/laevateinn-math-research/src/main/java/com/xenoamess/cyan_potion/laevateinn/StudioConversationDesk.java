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

    private static void primary(StudioCanvas c, ResearchSession s) {
        if (s.kind != Notebook.Kind.NOTES || !s.progress.isEmpty() || s.execution.legacy(s.activePaperMode)) return;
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
        c.button(id, text, 1210, 110, 165, 45, !s.automating(), true);
    }

    void paint(StudioCanvas c, ResearchSession s) {
        var v = current(s);
        StudioDeskPdf.paperTitle(c, s, 446);
        StudioPaperTools.projectButton(c, 540, 110);
        StudioDeskPdf.currentTab(c, "研究对话", 740);
        c.button("reader", "论文 PDF", 895, 110, 145, 45, false, false);
        c.button("paper_tools", "版本与工具", 1055, 110, 143, 45, false, false);
        primary(c, s);
        c.g.setColor(RULE);
        c.g.drawLine(66, 167, 1375, 167);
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
        c.lines(info, 350, 200, width - 409, 16, 1, GOLD);
        c.button("desk_graph", v.collapsed ? "显示节点" : "收起节点", 68 + width - 109, 176, 109, 32, false, false);
        if (!v.collapsed) {
            c.g.setColor(RULE);
            c.g.drawLine(929, 187, 929, 851);
            StudioDeskGraph.paint(c, s, v.selected, 945, 187, 434, 613);
        }
        boolean edit = editable(s);
        int feedHeight = edit ? 488 : 625;
        if (edit && references) feedHeight -= 58;
        v.feed.paint(c, v.rows(s), 68, 215, width, feedHeight);
        if (edit) {
            boolean canSend = !references || s.progress.isEmpty() && !s.automating();
            if (references) {
                int half = (width - 14) / 2;
                referenceButton(c, "desk_reference_retry", "再试一次  ·  重新核对引用", 68, half, true, canSend);
                referenceButton(c, "desk_reference_next", "跳到第 7 步  ·  保留未核项", 68 + half + 14, half, false, canSend);
            }
            String hint = v.events.failed() ? "本机进度记录写入失败，离开前请检查存档。"
                    : references ? "也可以写下其他做法，发送后立即交给 Codex。"
                    : choice ? "在这里回答，发送后会按你的选择继续研究。"
                    : !s.automating() ? "插话保存在本篇，研究继续时送达。"
                    : "使用所选账号和本篇工作目录，插话只影响本篇。";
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
