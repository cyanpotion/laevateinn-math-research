package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Action;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Attempt;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.Set;

/** Read only local coordinator receipts. Never display instruction text, reply text or identifiers. */
final class StudioInstructions {
    private StudioInstructions() { }

    static void append(StringBuilder text, ResearchRun run, int count) {
        if (count == 0) return;
        var notes = new ArrayList<Note>(count);
        int included = 0, attempted = 0;
        Attempt active = null;
        for (int i = 0; i < run.history().size(); i++) {
            var event = run.history().get(i);
            var attempt = event.attempt();
            if (event.action() == Action.DERIVE) {
                // The coordinator receives only the notes since the last change of target.
                markUnknown(notes, included, attempted);
                included = attempted = notes.size();
                active = null;
            } else if (event.action() == Action.INSTRUCT) {
                notes.add(new Note(event));
            } else if (event.action() == Action.DISPATCH) {
                active = attempt != null && attempt.instructionCount() == notes.size()
                        && attempt.step() == event.step() && attempt.group() == event.group()
                        && attempt.id().equals(run.id() + "-attempt-" + (i + 1)) ? attempt : null;
            } else if (active != null && active.equals(attempt) && (event.report() != null
                    || event.action() == Action.UNKNOWN || event.action() == Action.INTERRUPT)) {
                attempted = active.instructionCount();
                var receipt = event.instructionReceipt();
                if (receipt != null && (active.calls() == null
                        || active.calls().coordinator().equals(receipt.coordinator()))) {
                    if (receipt.answered()) {
                        while (included < attempted) notes.get(included++).later = active;
                    }
                    Set<String> confirmed = new HashSet<>();
                    for (var id : receipt.sameTurn()) confirmed.add(id.toString());
                    for (int j = attempted; j < notes.size(); j++) {
                        var note = notes.get(j);
                        if (active.equals(note.event.attempt()) && note.event.instruction() != null
                                && confirmed.contains(note.event.instruction().id())) note.sameTurn = true;
                    }
                }
                active = null;
            } else if (event.action() == Action.REJECT) {
                active = null;
            }
        }
        markUnknown(notes, included, active == null ? attempted : active.instructionCount());

        text.append("\n\n插话回执  ·  按本地指令编号，仅核对协调请求");
        for (int end = notes.size(); end > 0;) {
            String status = notes.get(end - 1).status();
            int first = end;
            while (first > 1 && status.equals(notes.get(first - 2).status())) first--;
            text.append("\n第 ").append(first);
            if (first != end) text.append(" 至 ").append(end);
            text.append(" 条  ·  ").append(status).append("  ·  尚无采纳依据");
            end = first - 1;
        }
    }

    private static void markUnknown(ArrayList<Note> notes, int start, int end) {
        for (int i = start; i < end; i++) notes.get(i).unknown = true;
    }

    private static final class Note {
        private final ResearchRun.Event event;
        private Attempt later;
        private boolean sameTurn, unknown;

        Note(ResearchRun.Event event) { this.event = event; }

        String status() {
            String live = sameTurn ? "同轮已送达" : event.attempt() != null ? "同轮送达未知" : "";
            if (later != null) return (live.isEmpty() ? "" : live + "，") + "已进入后续轮（第 "
                    + later.step() + " 步 " + later.group() + " 组第 " + later.number() + " 次）";
            if (!live.isEmpty()) return live;
            return unknown ? "送达未知" : "仅本地记录";
        }
    }
}
