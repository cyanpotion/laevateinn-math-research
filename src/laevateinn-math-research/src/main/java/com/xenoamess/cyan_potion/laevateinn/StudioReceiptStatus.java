package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.budget.BudgetLog;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;

import java.io.IOException;
import java.nio.file.Path;

/** A redacted snapshot for a single reservation. A planned call need never have been sent. */
record StudioReceiptStatus(Mark independent, Mark coordinator) {
    private enum Mark {
        SINGLE(""), LEGACY(""), UNREADABLE(""),
        ABSENT("未匹配到记录"), UNKNOWN("受理未知"), REJECTED("记录为未受理"),
        COMPLETED("已受理"), FAILED("已受理，未取得完整结果");

        final String text;
        Mark(String text) { this.text = text; }
        boolean accepted() { return this == COMPLETED || this == FAILED; }
    }

    static StudioReceiptStatus unavailable(ResearchRun run) {
        var mark = run == null || !StudioReview.mayHaveTwoRequests(run) ? Mark.SINGLE
                : run.pending() == null || run.pending().calls() == null ? Mark.LEGACY : Mark.UNREADABLE;
        return new StudioReceiptStatus(mark, mark);
    }

    static StudioReceiptStatus read(Path profile, ResearchRun run) {
        if (run.pending().calls() == null) return unavailable(run);
        try {
            return match(BudgetLog.load(profile), run);
        } catch (IOException | RuntimeException failure) {
            return unavailable(run);
        }
    }

    static StudioReceiptStatus match(BudgetLog log, ResearchRun run) {
        var calls = run.pending().calls();
        if (calls == null) return unavailable(run);
        var independent = Mark.ABSENT;
        var coordinator = Mark.ABSENT;
        String first = calls.independent().toString();
        String second = calls.coordinator().toString();
        for (var receipt : log.receipts()) {
            var request = receipt.request();
            if (!request.paper().equals(run.id()) || request.step() != run.step()) continue;
            var mark = switch (receipt.usage().outcome()) {
                case COMPLETED -> Mark.COMPLETED;
                case FAILED -> Mark.FAILED;
                case REJECTED -> Mark.REJECTED;
                case UNKNOWN -> Mark.UNKNOWN;
            };
            if (request.role().equals("independent") && first.equals(request.requestId())) independent = mark;
            if (request.role().equals("coordinator") && second.equals(request.requestId())) coordinator = mark;
        }
        return new StudioReceiptStatus(independent, coordinator);
    }

    String summary() {
        return switch (independent) {
            case SINGLE -> "";
            case LEGACY -> "# 旧记录未预留分项编号，无法关联本机预算回执。请人工核对本轮所有请求。\n";
            case UNREADABLE -> "# 本机预算记录无法读取，请先核对本机档案。\n";
            default -> "# 本机预算回执 · 独立请求 " + independent.text + " · 协调请求 " + coordinator.text + "\n"
                    + "# 预留编号不代表已发送。受理未知或未匹配到记录均不能判定是否受理。\n";
        };
    }

    String releaseBlock() {
        if (independent == Mark.UNREADABLE) return "无法核对本机预算，暂不能释放本轮名额";
        return independent.accepted() || coordinator.accepted() ? "本轮已有受理记录，不能释放名额" : "";
    }
}
