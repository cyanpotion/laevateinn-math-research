package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.budget.BudgetLog;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;

import java.io.IOException;
import java.nio.file.Path;
import java.util.UUID;

/** A redacted snapshot for a single reservation. A planned call need never have been sent. */
record StudioReceiptStatus(Chain independent, Chain coordinator) {
    private enum Mark {
        SINGLE(""), LEGACY(""), UNREADABLE(""),
        ABSENT("未匹配到记录"), UNKNOWN("受理未知"), REJECTED("记录为未受理"),
        COMPLETED("已受理"), FAILED("已受理，未取得完整结果");

        final String text;
        Mark(String text) { this.text = text; }
        boolean accepted() { return this == COMPLETED || this == FAILED; }
    }

    private record Chain(Mark mark, int attempts, int unknown) {
        String text() {
            if (attempts < 2) return mark.text;
            String detail = "";
            if (unknown > 0 && mark.accepted()) detail = "，另有 " + unknown + " 笔受理未知";
            if (mark == Mark.UNKNOWN && unknown < attempts) detail = "，另有 " + (attempts - unknown) + " 笔未受理";
            return mark.text + "（重连 " + (attempts - 1) + " 次" + detail + "）";
        }
    }

    static StudioReceiptStatus unavailable(ResearchRun run) {
        var mark = run == null || !StudioReview.mayHaveTwoRequests(run) ? Mark.SINGLE
                : run.pending() == null || run.pending().calls() == null ? Mark.LEGACY : Mark.UNREADABLE;
        var empty = new Chain(mark, 0, 0);
        return new StudioReceiptStatus(empty, empty);
    }

    static StudioReceiptStatus read(Path profile, ResearchRun run) {
        if (run.pending().calls() == null) return unavailable(run);
        try {
            return match(BudgetLog.load(profile), run);
        } catch (IOException | RuntimeException failure) {
            return unavailable(run);
        }
    }

    static StudioReceiptStatus read(Path profile, Path collection, ResearchRun run) {
        if (StudioReview.mayHaveTwoRequests(run)) return read(profile, run);
        try {
            return match(profile, collection, run, null);
        } catch (IOException | RuntimeException failure) {
            var damaged = new Chain(Mark.UNREADABLE, 0, 0);
            return new StudioReceiptStatus(damaged, damaged);
        }
    }

    // Re-read the same local pointer under the budget lease before confirming a refusal.
    static StudioReceiptStatus match(Path profile, Path collection, ResearchRun run, BudgetLog locked)
            throws IOException {
        if (StudioReview.mayHaveTwoRequests(run)) return match(locked, run);
        var first = StudioDispatchReceipt.forReview(profile, collection, run);
        if (first.isEmpty()) return unavailable(run);
        var log = locked == null ? BudgetLog.load(profile) : locked;
        return new StudioReceiptStatus(new Chain(Mark.SINGLE, 0, 0),
                match(log, run, "coordinator", first.get()));
    }

    static StudioReceiptStatus match(BudgetLog log, ResearchRun run) {
        var calls = run.pending().calls();
        if (calls == null) return unavailable(run);
        return new StudioReceiptStatus(match(log, run, "independent", calls.independent()),
                match(log, run, "coordinator", calls.coordinator()));
    }

    // BudgetLog validates the order and ownership of each one-to-one link. Only follow
    // explicit predecessors of this reservation, never nearby calls or tool continuations.
    private static Chain match(BudgetLog log, ResearchRun run, String role, UUID root) {
        String id = root.toString();
        Mark mark = Mark.ABSENT;
        int attempts = 0, unknown = 0;
        for (var receipt : log.receipts()) {
            var request = receipt.request();
            if (!request.paper().equals(run.id()) || request.step() != run.step()
                    || !role.equals(request.role())) continue;
            var previous = receipt.reconnectOf();
            if (attempts == 0) {
                if (previous != null || !id.equals(request.requestId())) continue;
            } else if (previous == null || !id.equals(previous.toString())) continue;
            id = request.requestId();
            attempts++;
            switch (receipt.usage().outcome()) {
                case COMPLETED -> mark = Mark.COMPLETED;
                case FAILED -> { if (mark != Mark.COMPLETED) mark = Mark.FAILED; }
                case UNKNOWN -> {
                    unknown++;
                    if (!mark.accepted()) mark = Mark.UNKNOWN;
                }
                case REJECTED -> { if (mark == Mark.ABSENT) mark = Mark.REJECTED; }
            }
        }
        return new Chain(mark, attempts, unknown);
    }

    String summary() {
        return switch (independent.mark()) {
            case SINGLE -> coordinator.mark() == Mark.SINGLE ? ""
                    : "# 本机预算回执 · 首个请求 " + coordinator.text() + "\n";
            case LEGACY -> "# 旧记录未预留分项编号，无法关联本机预算回执。请人工核对本轮所有请求。\n";
            case UNREADABLE -> "# 本机预算记录无法读取，请先核对本机档案。\n";
            default -> "# 本机预算回执 · 独立请求 " + independent.text() + " · 协调请求 " + coordinator.text() + "\n"
                    + "# 预留编号不代表已发送。受理未知或未匹配到记录均不能判定是否受理。\n";
        };
    }

    String releaseBlock() {
        if (independent.mark() == Mark.UNREADABLE) return "无法核对本机预算，暂不能释放本轮名额";
        return independent.mark().accepted() || coordinator.mark().accepted() ? "本轮已有受理记录，不能释放名额" : "";
    }
}
