package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;

/** A final accepted call can leave no group slot for a handoff. Keep recovery available in the journal. */
final class StudioReviewBudget {
    private StudioReviewBudget() {}

    static String rateLimit(ResearchRun run) {
        if (run.step() != 6 || !ResearchPilot.rateLimited(run)) return "";
        String resume = run.hold() == ResearchRun.Hold.NONE ? "" : "先在「研究记录」点「恢复研究」，再";
        String extension = run.used() == run.groupLimit() ? "本组次数已用完。如需继续，再点「处理研究」选择「续组」。" : "";
        return "本轮服务限流，尚未确认额度耗尽。请先等待或核对原账号的用量。"
                + "确认服务恢复后，" + resume + "在「处理研究」选择「已解除」。" + extension;
    }
}
