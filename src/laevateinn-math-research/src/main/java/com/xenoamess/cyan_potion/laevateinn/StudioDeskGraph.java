package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Action;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Event;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Status;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;

import java.awt.BasicStroke;
import java.awt.Color;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;

import static com.xenoamess.cyan_potion.laevateinn.ReportText.format;
import static com.xenoamess.cyan_potion.laevateinn.ReportText.reportText;

/** Read-only projection of this paper's checkpoint. Selecting evidence never changes the workflow. */
final class StudioDeskGraph {
    private static final String[] NAMES = {"选题", "开题与初稿", "选刊", "优化", "形式化", "反复审稿", "引用核验", "经验与上架"};
    private static final String[] MATERIALS = {"原题、来源与选题依据", "前作对照、初稿、编译与 PDF", "期刊匹配、分区、费用与政策",
            "修订前后差异与目标评估", "本机 Lean、Comparator 与独立复核", "同版独立意见、评分与修改记录",
            "原文、初核与盲核、分歧处理", "终稿、经验与核验清单"};
    private static final Color INK = new Color(0x143e37), GREEN = new Color(0x1b6654), MUTED = new Color(0x57695e),
            GOLD = new Color(0x885519), RUST = new Color(0xa13d24), RULE = new Color(0xd7c8a6);
    private static final BasicStroke SOLID = new BasicStroke(2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND);
    private static final BasicStroke DASH = new BasicStroke(1.5f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_ROUND,
            1f, new float[]{4, 4}, 0);

    private StudioDeskGraph() {}

    enum State { DONE, ACTIVE, WAIT, INTERRUPTED, FUTURE }
    record Node(State state, String label, String work, String evidence) {}
    record Graph(List<Node> nodes, int returnFrom, String returnReason) {}

    static void paint(StudioCanvas c, ResearchSession s, int selected, int x, int y, int width, int height) {
        var parent = c.g;
        c.g = (java.awt.Graphics2D) parent.create();
        try {
            c.g.clipRect(x, y, width, height);
            c.g.setColor(new Color(0xfaf5e6));
            c.g.fillRoundRect(x, y, width, height, 20, 20);
            c.g.setColor(RULE);
            c.g.drawRoundRect(x, y, width - 1, height - 1, 20, 20);
            c.title(c.tr("ui.deskGraph.steps"), x + 19, y + 36, 23, INK);
            if (!StudioResearch.hasRecord(s)) {
                c.text(c.tr("ui.deskGraph.thereAreNoResearchRecords"), x + 19, y + 76, 17, MUTED);
                return;
            }
            int latest = s.paper.versions().size();
            var graph = ReportText.project(c.language, () ->
                    graph(s.run, latest, !s.question.isBlank(), s.automating() ? s.automationLine() : ""));
            int expanded = selected >= 0 && selected < NAMES.length ? selected : s.run.step();
            int count = (int) graph.nodes().stream().filter(n -> n.state() == State.DONE).count();
            String summary = (latest == 0 ? c.tr("ui.deskGraph.noDraft") : c.format("deskLog.edition", "edition", latest))
                    + c.tr("ui.deskGraph.completed") + count + " / 8";
            c.text(summary, x + width - c.width(summary, 16) - 19, y + 34, 16, MUTED);
            c.g.setColor(RULE);
            c.g.fillRoundRect(x + 19, y + 49, width - 38, 5, 5, 5);
            c.g.setColor(GREEN);
            c.g.fillRoundRect(x + 19, y + 49, (width - 38) * count / NAMES.length, 5, 5, 5);

            int extra = 86;
            int row = (height - 60 - extra - 36) / NAMES.length;
            int[] centers = new int[NAMES.length];
            for (int i = 0; i < NAMES.length; i++) {
                centers[i] = y + 60 + i * row + row / 2 + (i > expanded ? extra : 0);
                if (i == 0) continue;
                boolean complete = graph.nodes().get(i - 1).state() == State.DONE;
                c.g.setColor(complete ? GREEN : new Color(0xb8baab));
                c.g.setStroke(complete ? SOLID : DASH);
                c.g.drawLine(x + 34, centers[i - 1], x + 34, centers[i]);
            }
            for (int i = 0; i < NAMES.length; i++) {
                var node = graph.nodes().get(i);
                row(c, node, i, i == s.run.step(), i == expanded, x + 10, centers[i], width - 42, row - 6);
                if (i == expanded) {
                    int top = centers[i] + row / 2 + 2;
                    c.g.setColor(new Color(0xfffdf6));
                    c.g.fillRoundRect(x + 55, top, width - 87, extra - 4, 12, 12);
                    c.g.setColor(RULE);
                    c.g.drawRoundRect(x + 55, top, width - 87, extra - 4, 12, 12);
                    int available = width - 116;
                    String work = node.state() == State.ACTIVE
                            ? StudioActivityStyle.progress(c.language, node.work()) : c.caption(node.work());
                    String evidence = c.caption(node.evidence());
                    int size = c.width(work, 16) > available - 6 && c.width(work, 15) <= available - 6 ? 15 : 16;
                    boolean twoLines = work.contains("\n") || c.width(work, size) > available - 6;
                    boolean shortEvidence = c.width(evidence, 15) <= available - 6;
                    int start = top + (!twoLines && shortEvidence ? 30 : 22);
                    c.lines(work, x + 67, start, available, size, 2, INK);
                    c.lines(evidence, x + 67, twoLines ? top + 70 : start + 26,
                            available, 15, twoLines ? 1 : 2, MUTED);
                }
            }
            returns(c, centers, graph.returnFrom(), x + width - 31);
            boolean back = graph.returnFrom() != 0;
            c.lines(back ? graph.returnReason() : c.tr("ui.deskGraph.pickAStepToSee"), x + 20, y + height - 15,
                    width - 44, 15, 1, back ? RUST : MUTED);
        } finally {
            c.g.dispose();
            c.g = parent;
        }
    }

    private static void row(StudioCanvas c, Node node, int index, boolean current, boolean open,
                            int x, int cy, int width, int height) {
        String id = "desk_step_" + index;
        int y = cy - height / 2;
        c.area(id, x, y, width, height, false);
        boolean hot = c.hovered(id);
        boolean done = node.state() == State.DONE;
        Color color = switch (node.state()) {
            case DONE -> GREEN;
            case ACTIVE -> GOLD;
            case INTERRUPTED -> RUST;
            case WAIT -> current ? GOLD : MUTED;
            case FUTURE -> MUTED;
        };
        c.g.setStroke(new BasicStroke(1.3f));
        if (open || current || hot) {
            c.g.setColor(!current || done ? new Color(0xfffdf5)
                    : node.state() == State.INTERRUPTED ? new Color(0xffebe1) : new Color(0xffefc7));
            c.g.fillRoundRect(x, y, width, height, 15, 15);
            c.g.setColor(hot || current ? color : RULE);
            c.g.drawRoundRect(x, y, width, height, 15, 15);
        }
        c.g.setColor(done ? GREEN : new Color(0xfffbee));
        c.g.fillOval(x + 8, cy - 16, 32, 32);
        c.g.setColor(color);
        c.g.drawOval(x + 8, cy - 16, 32, 32);
        c.text("" + index, x + 24 - c.width("" + index, 18) / 2, cy + 6, 18, done ? Color.WHITE : color);
        String name = c.caption(NAMES[index]);
        int nameWidth = Math.min(c.width(name, 19), (width - 110) / 2);
        String status = c.fitLabel(c.caption(node.label()), 16, width - 115 - nameWidth);
        int label = x + width - 33 - c.width(status, 16);
        c.boundedText(name, x + 52, cy + 7, 19, label - x - 82, node.state() == State.FUTURE ? MUTED : INK);
        c.text(status, label, cy + 6, 16, color);
        int cx = label - 15;
        c.g.setStroke(SOLID);
        switch (node.state()) {
            case DONE -> {
                c.g.drawLine(cx - 6, cy, cx - 2, cy + 4);
                c.g.drawLine(cx - 2, cy + 4, cx + 6, cy - 5);
            }
            case ACTIVE -> c.g.fillPolygon(new int[]{cx - 4, cx - 4, cx + 6}, new int[]{cy - 6, cy + 6, cy}, 3);
            case INTERRUPTED -> {
                c.g.drawOval(cx - 7, cy - 7, 14, 14);
                c.g.drawLine(cx, cy - 4, cx, cy);
                c.g.fillOval(cx - 1, cy + 2, 3, 3);
            }
            case WAIT -> {
                c.g.drawOval(cx - 7, cy - 7, 14, 14);
                c.g.drawLine(cx, cy - 4, cx, cy);
                c.g.drawLine(cx, cy, cx + 3, cy + 2);
            }
            case FUTURE -> c.g.drawOval(cx - 4, cy - 4, 8, 8);
        }
        int end = x + width - 16, d = open ? -2 : 2;
        c.g.drawLine(end - 5, cy - d, end, cy + d);
        c.g.drawLine(end, cy + d, end + 5, cy - d);
    }

    private static void returns(StudioCanvas c, int[] centers, int from, int x) {
        for (int source = 6; source >= 5; source--) {
            int y = centers[4] + (source == 5 ? 6 : -6);
            int right = x + (source == 5 ? 11 : 20);
            c.g.setColor(from == source ? RUST : RULE);
            c.g.setStroke(from == source ? SOLID : DASH);
            c.g.drawPolyline(new int[]{x, right, right, x + 1}, new int[]{centers[source], centers[source], y, y}, 4);
            c.g.fillPolygon(new int[]{x, x + 6, x + 6}, new int[]{y, y - 4, y + 4}, 3);
        }
    }

    private static String evidence(Event event, boolean passed) {
        if (event == null) return "";
        var report = event.report();
        int edition = StudioTimeline.edition(report.revision());
        if (edition == 0) return "回执版本待核对";
        String version = editionLabel(edition);
        if (passed) {
            if (event.step() == 4 && report.receipts().stream().noneMatch(r -> r.check() == StepReport.Check.MODEL_OPINION))
                return version + reportText("通过本机核验 · 未记录独立复核");
            return version + reportText("通过 · ") + reportText(MATERIALS[event.step()]);
        }
        var checks = EnumSet.noneOf(StepReport.Check.class);
        var invalid = EnumSet.noneOf(StepReport.Check.class);
        for (var receipt : report.receipts()) {
            if (!checks.add(receipt.check()) || !report.revision().equals(receipt.revision())) invalid.add(receipt.check());
        }
        checks.removeAll(invalid);
        return version + (checks.isEmpty() ? reportText("暂无可核对的回执") : reportText("回执 · ")
                + String.join(reportText("、"), checks.stream().map(check -> reportText(check.description())).toList()));
    }

    private static String editionLabel(int edition) {
        return format("deskLog.edition", "第 " + edition + " 版", "edition", edition);
    }

    private static String pendingEvidence(int step) {
        return reportText("待核 · ") + reportText(MATERIALS[step]);
    }

    // Only a matching live activity can turn a reservation into an ongoing operation.
    private static Node current(ResearchRun run, String live, Action last, String evidence) {
        if (run.awaitingReferenceChoice())
            return new Node(State.WAIT, "等你选择", "引用尚未核实。离开研究桌后仍会等待。", evidence);
        String activity = StudioResearch.currentActivity(run, live);
        if (run.pending() != null && (run.phase() == Status.UNKNOWN || activity.isEmpty())) {
            String reason = StudioReview.interruptionNotice(run);
            if (reason.isEmpty()) reason = "尚未确认进程或回执，保留本轮名额。";
            return new Node(run.pendingIssue() == null ? State.WAIT : State.INTERRUPTED, "原请求待核对", reason, evidence);
        }
        return switch (run.status()) {
            case READY -> {
                String notice = StudioReview.stepNotice(run);
                if (notice.isEmpty() && run.step() == 4) notice = StudioDesk.proofProgress(run);
                if (notice.isEmpty() && !run.gaps().isEmpty())
                    notice = format("deskLog.remaining", "本步仍有 " + run.gaps().size() + " 项待核对", "count", run.gaps().size());
                if (notice.isEmpty()) notice = format("deskLog.next", "下一轮 · 第 " + run.group() + " 组第 " + (run.used() + 1) + " 轮",
                        "group", run.group(), "round", run.used() + 1);
                yield new Node(State.WAIT, "等待调度", notice, evidence);
            }
            case PENDING -> new Node(State.ACTIVE, "进行中", activity, evidence);
            case BLOCKED -> {
                String reason = StudioReview.stepNotice(run);
                if (reason.isEmpty()) reason = switch (last) {
                    case INTERRUPT -> "没有收到本轮结束回执";
                    case REJECT -> "本轮请求未受理";
                    case RECHECK -> "上架前需重新核对本版引用";
                    case null, default -> format("deskLog.remaining", "本步还有 " + run.gaps().size() + " 项待核对",
                            "count", run.gaps().size());
                };
                yield new Node(State.INTERRUPTED, last == Action.INTERRUPT ? "本轮中断" : "遇到阻碍", reason, evidence);
            }
            case PAUSED, STOPPED -> new Node(State.WAIT, run.status() == Status.PAUSED ? "已暂停" : "已停止",
                    "进度已保留，继续前不会发出新请求。", evidence);
            case LIMIT -> {
                String notice = StudioReview.stepNotice(run);
                yield new Node(State.WAIT, "等待续组", notice.isEmpty() ? "本组轮次已用完，进度已保留。" : notice, evidence);
            }
            case COLLISION -> new Node(State.INTERRUPTED, "撞题待核对", "请核对前作覆盖范围和本篇目标。", evidence);
            case FAILED -> new Node(State.INTERRUPTED, "已终止", "稿件和证据已保留，本篇未上架。", evidence);
            case SHELVED -> new Node(State.DONE, "已上架", "终稿已收录到本机书架。", evidence);
            case POOL -> new Node(State.DONE, "已入池", "本轮题卡已收入思维池。", evidence);
            case UNKNOWN -> throw new IllegalStateException();
        };
    }

    // Journal snapshots are immutable. Keep only the labels between frames, never a paper or its history.
    private record Cache(WeakReference<ResearchRun> run, int edition, boolean topic, boolean english, String live, Graph graph) {}
    private static Cache previous;

    static synchronized Graph graph(ResearchRun run, int latest, boolean topic, String live) {
        boolean english = ReportText.english();
        if (previous != null && previous.run.refersTo(run) && latest == previous.edition
                && topic == previous.topic && english == previous.english) {
            if (run.phase() != Status.PENDING || live.equals(previous.live)) return previous.graph;
            var graph = previous.graph;
            var nodes = new ArrayList<>(graph.nodes());
            nodes.set(run.step(), current(run, live, null, nodes.get(run.step()).evidence()));
            previous = new Cache(previous.run, latest, topic, english, live,
                    new Graph(List.copyOf(nodes), graph.returnFrom(), graph.returnReason()));
            return previous.graph;
        }
        var reports = new Event[NAMES.length];
        var skipped = run.skipped();
        boolean previousAudit = false;
        Event edit = null;
        Action last = null;
        String revision = run.pending() == null ? "" : run.pending().revision();
        String supplementary = "";
        for (int index = run.history().size() - 1; index >= 0; index--) {
            var event = run.history().get(index);
            if (event.action() == Action.DERIVE) break;
            if (event.action() == Action.REAUDIT) previousAudit = true;
            int step = event.step();
            if (step < 0 || step >= NAMES.length || previousAudit && step >= 6) continue;
            if (step == run.step() && last == null && event.action() != Action.INSTRUCT
                    && event.action() != Action.PAUSE && event.action() != Action.STOP && event.action() != Action.RESUME)
                last = event.action();
            if (event.action() == Action.REPROVE || ResearchRun.requiresRevisionProof(event)) {
                if (edit == null) edit = event;
                if (revision.isEmpty() && event.proofRevision() != null) revision = event.proofRevision();
            }
            if (event.report() == null || event.attempt() == null || event.attempt().step() != step
                    || event.attempt().group() != event.group() || event.action() == Action.QUARANTINE) continue;
            if (revision.isEmpty()) revision = event.report().revision();
            if (reports[step] == null) reports[step] = event;
            // After a citation edit the two new reviews are journalled under step six, not five.
            if (step == 6 && supplementary.isEmpty() && event.report().revision().equals(revision)
                    && event.report().receipts().size() == StepReport.required(5).size()) {
                supplementary = StudioReview.supplementaryRecord(run.history(), index);
            }
        }
        int edition = StudioTimeline.edition(revision);
        boolean currentEdition = edition > 0 && edition == latest;
        int from = 0;
        String reason = "";
        if (edit != null && (run.step() == 4 || run.phase() == Status.LIMIT && reports[run.step()] == edit)) {
            boolean local = edit.action() == Action.REPROVE;
            String changed = local ? edit.proofRevision() : edit.report().revision();
            if (changed.equals(revision) && (edition == 0 || currentEdition)) {
                from = edit.step();
                String version = edition == 0 ? reportText("新版") : editionLabel(edition);
                reason = format(local ? "deskLog.changed" : "deskLog.revised",
                        "第 " + from + (local ? " 步发现换版" : " 步修稿") + "，" + version + "回到第 4 步补证",
                        "step", from, "version", version);
            }
        }
        var nodes = new ArrayList<Node>();
        for (int i = 0; i < NAMES.length; i++) {
            Event event = reports[i];
            boolean passed = event != null && event.action() == Action.PASS && event.gaps().isEmpty()
                    && event.report().gaps(i).isEmpty();
            String detail = evidence(event, passed);
            boolean same = currentEdition && event != null && event.report().revision().equals(revision);
            if (skipped.contains(i)) {
                nodes.add(new Node(State.WAIT, "已跳过", "人工跳过，未核实本步材料。", detail));
            } else if (i == run.step()) {
                if (detail.isEmpty()) detail = pendingEvidence(i);
                else if (i >= 4 && !same) {
                    if (i == 4 && passed && StudioTimeline.edition(event.report().revision()) > 0) {
                        int prior = StudioTimeline.edition(event.report().revision());
                        detail = format("deskLog.localCheck", "第 " + prior + " 版已通过本机核验", "edition", prior);
                    }
                    detail = reportText("历史记录 · ") + detail;
                }
                nodes.add(current(run, live, last, detail));
            } else if (i == 0) {
                nodes.add(new Node(topic ? State.DONE : State.WAIT, topic ? "已选题" : "待核对",
                        topic ? "已关联本篇原题，选题依据见对话开头。" : "本篇没有关联题卡。", ""));
            } else if (i == 6 && run.auditNeedsRecheck()) {
                nodes.add(new Node(State.WAIT, "待重核", "原核验记录已保留，须重新核对引用。", detail));
            } else if (from != 0 && (i == from || i == 4 || i == 5 && from == 6)) {
                nodes.add(new Node(State.WAIT, i == 5 && from == 6 ? "新版待补审" : "新版待核", reason, detail));
            } else if (i == 5 && currentEdition && !supplementary.isEmpty()) {
                nodes.add(new Node(State.DONE, "补审通过", supplementary,
                        format("deskLog.extraReview", "第 " + edition + " 版 · 第 6 步内补审", "edition", edition)));
            } else if (passed) {
                boolean old = i >= 4 && !same;
                nodes.add(new Node(old ? State.WAIT : State.DONE, old ? "版本待核" : "已通过",
                        old ? "原验收仅适用于当时稿件。" : i == 4 ? "本机检查 · 未执行官方核验" : "核验依据", detail));
            } else if (i < run.step()) {
                nodes.add(new Node(State.WAIT, "无验收记录", "本目标没有本步通过记录。", detail));
            } else {
                nodes.add(new Node(State.FUTURE, "待开始",
                        format("deskLog.dependsOn", "等待第 " + (i - 1) + " 步完成", "step", i - 1), pendingEvidence(i)));
            }
        }
        previous = new Cache(new WeakReference<>(run), latest, topic, english, live, new Graph(List.copyOf(nodes), from, reason));
        return previous.graph;
    }
}
