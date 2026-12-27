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
        boolean uncertain = false, held = false;
        for (int i = 0; i < run.history().size(); i++) {
            var event = run.history().get(i);
            var attempt = event.attempt();
            if (event.action() == Action.DERIVE) {
                // The coordinator receives only the notes since the last change of target.
                markUnknown(notes, included, attempted);
                included = attempted = notes.size();
                active = null;
            } else if (event.action() == Action.INSTRUCT) {
                // The pilot only steers a pending request while it is not on hold.
                notes.add(new Note(!uncertain && !held && active != null && active.equals(attempt)
                        && event.instruction() != null ? event.instruction().id() : null));
            } else if (event.action() == Action.PAUSE || event.action() == Action.STOP) {
                held = true;
            } else if (event.action() == Action.RESUME) {
                held = false;
            } else if (event.action() == Action.DISPATCH) {
                uncertain = false;
                active = attempt != null && attempt.instructionCount() == notes.size()
                        && attempt.step() == event.step() && attempt.group() == event.group()
                        && attempt.id().equals(run.id() + "-attempt-" + (i + 1)) ? attempt : null;
            } else if (active != null && active.equals(attempt) && (event.report() != null
                    || event.action() == Action.UNKNOWN || event.action() == Action.INTERRUPT)) {
                int reserved = active.instructionCount();
                var receipt = event.instructionReceipt();
                if (receipt != null && (active.calls() == null
                        || active.calls().coordinator().equals(receipt.coordinator()))) {
                    if (receipt.answered()) {
                        while (included < reserved) notes.get(included++).later = active;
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
                for (int j = active.instructionCount(); j < notes.size(); j++) notes.get(j).liveId = null;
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
        private String liveId;
        private Attempt later;
        private boolean sameTurn, unknown;

        Note(String liveId) { this.liveId = liveId; }

        String status() {
            String live = sameTurn ? "同轮已送达" : liveId != null ? "同轮送达未知" : "";
            if (later != null) return (live.isEmpty() ? "" : live + "，") + "已进入后续轮（第 "
                    + later.step() + " 步 " + later.group() + " 组第 " + later.number() + " 次）";
            if (!live.isEmpty()) return live;
            return unknown ? "送达未知" : "仅本地记录";
        }
    }
}
