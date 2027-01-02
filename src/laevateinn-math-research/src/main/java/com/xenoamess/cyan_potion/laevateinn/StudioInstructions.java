package com.xenoamess.cyan_potion.laevateinn;

import static com.xenoamess.cyan_potion.laevateinn.ReportText.reportText;

import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Action;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Attempt;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.IntPredicate;

/** Read only local coordinator receipts. Never display instruction text, reply text or identifiers. */
final class StudioInstructions {
    private StudioInstructions() { }

    static void append(StringBuilder text, ResearchRun run, int count) {
        if (count == 0) return;
        var notes = notes(run, index -> false);
        text.append(reportText("\n\n插话回执  ·  按本地指令编号，仅核对协调请求"));
        for (int end = notes.size(); end > 0;) {
            String status = notes.get(end - 1).status();
            int first = end;
            while (first > 1 && status.equals(notes.get(first - 2).status())) first--;
            text.append(reportText("\n第 ")).append(first);
            if (first != end) text.append(reportText(" 至 ")).append(end);
            text.append(reportText(" 条  ·  ")).append(status).append(reportText("  ·  尚无采纳依据"));
            end = first - 1;
        }
    }

    /** One receipt per INSTRUCT, in journal order. A delivery and an answer can occur in different rounds. */
    static List<Note> notes(ResearchRun run, IntPredicate hasReply) {
        var notes = new ArrayList<Note>();
        int included = 0, attempted = 0, answered = 0, requirements = 0, reserved = 0;
        Attempt active = null;
        boolean uncertain = false, held = false;
        for (int i = 0; i < run.history().size(); i++) {
            var event = run.history().get(i);
            var attempt = event.attempt();
            if (event.action() == Action.DERIVE) {
                // The coordinator receives only the notes since the last change of target.
                markUnknown(notes, included, attempted);
                included = attempted = answered = notes.size();
                active = null;
            } else if (event.action() == Action.INSTRUCT) {
                // The pilot only steers a pending request while it is not on hold.
                if (!event.conversation()) requirements++;
                notes.add(new Note(!uncertain && !held && active != null && active.equals(attempt)
                        && event.instruction() != null && (event.instruction().requirement()
                        || event.instruction().kind() == ResearchRun.MessageKind.CHAT) ? event.instruction().id() : null));
            } else if (event.action() == Action.PAUSE || event.action() == Action.STOP) {
                held = true;
            } else if (event.action() == Action.RESUME) {
                held = false;
            } else if (event.action() == Action.DISPATCH) {
                uncertain = false;
                reserved = notes.size();
                active = attempt != null && attempt.instructionCount() == requirements
                        && attempt.step() == event.step() && attempt.group() == event.group()
                        && attempt.id().equals(run.id() + "-attempt-" + (i + 1)) ? attempt : null;
            } else if (active != null && active.equals(attempt) && (event.report() != null
                    || event.action() == Action.UNKNOWN || event.action() == Action.INTERRUPT)) {
                var receipt = event.instructionReceipt();
                if (receipt != null && (active.calls() == null
                        || active.calls().coordinator().equals(receipt.coordinator()))) {
                    if (receipt.answered()) {
                        while (included < reserved) notes.get(included++).later = active;
                        // Acknowledging a steer doesn't establish that the reply addressed it. Wait for
                        // a coordinator answer that started with these instructions and wasn't isolated.
                        if (answered < reserved && event.action() != Action.QUARANTINE && event.report() != null
                                && hasReply.test(i)) {
                            while (answered < reserved) notes.get(answered++).replyIndex = i;
                        }
                    }
                    Set<String> confirmed = new HashSet<>();
                    for (var id : receipt.sameTurn()) confirmed.add(id.toString());
                    for (int j = reserved; j < notes.size(); j++) {
                        var note = notes.get(j);
                        if (confirmed.contains(note.liveId)) note.sameTurn = true;
                    }
                }
                // UNKNOWN keeps the reservation open for a later receipt or a confirmed refusal.
                uncertain = event.action() == Action.UNKNOWN;
                if (!uncertain) {
                    attempted = reserved;
                    active = null;
                }
            } else if (event.action() == Action.REJECT && active != null && active.equals(attempt)) {
                for (int j = reserved; j < notes.size(); j++) notes.get(j).liveId = null;
                active = null;
            }
        }
        markUnknown(notes, included, active == null ? attempted : reserved);
        return notes;
    }

    private static void markUnknown(ArrayList<Note> notes, int start, int end) {
        for (int i = start; i < end; i++) notes.get(i).unknown = true;
    }

    static final class Note {
        private String liveId;
        private Attempt later;
        private boolean sameTurn, unknown;
        private int replyIndex = -1;

        Note(String liveId) { this.liveId = liveId; }

        int replyIndex() { return replyIndex; }

        String delivery(String waiting) {
            return delivery(waiting, Set.of());
        }

        String delivery(String waiting, Set<String> confirmed) {
            if (sentThisRound(confirmed)) return reportText("本轮已送达");
            if (later != null) return reportText("后续轮已送达");
            if (!waiting.isEmpty()) return reportText("已记录 · ") + waiting + reportText("，下一轮送达");
            return liveId != null || unknown ? reportText("已记录 · 送达待核对") : reportText("已记录");
        }

        private boolean sentThisRound(Set<String> confirmed) {
            return sameTurn || liveId != null && confirmed.contains(liveId);
        }

        boolean delivered(Set<String> confirmed) {
            return sentThisRound(confirmed) || later != null;
        }

        String status() {
            String live = sameTurn ? reportText("同轮已送达") : liveId != null ? reportText("同轮送达未知") : "";
            if (later != null) return (live.isEmpty() ? "" : live + reportText("，")) + reportText("已进入后续轮（第 ")
                    + later.step() + reportText(" 步 ") + later.group() + reportText(" 组第 ") + later.number() + reportText(" 次）");
            if (!live.isEmpty()) return live;
            return unknown ? reportText("送达未知") : reportText("仅本地记录");
        }
    }
}
