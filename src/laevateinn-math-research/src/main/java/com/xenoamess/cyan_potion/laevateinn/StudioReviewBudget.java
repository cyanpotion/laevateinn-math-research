package com.xenoamess.cyan_potion.laevateinn;

import static com.xenoamess.cyan_potion.laevateinn.ReportText.reportText;

import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;

/** A final accepted call can leave no group slot for a handoff. Keep recovery available in the journal. */
final class StudioReviewBudget {
    private StudioReviewBudget() {}

    static String rateLimit(ResearchRun run) {
        if (run.step() == 0 || !ResearchPilot.rateLimited(run)) return "";
        String resume = run.hold() == ResearchRun.Hold.NONE ? "" : reportText("先在「研究记录」点「恢复研究」，再");
        String extension = StudioResearch.exhausted(run) ? reportText("本组次数已用完。继续前还需在「调整轮次」选择「续组」。") : "";
        return reportText("本轮服务限流，尚未确认额度耗尽。请先等待或核对原账号的用量。"
                + "服务恢复后，") + resume + reportText("在「查看阻碍」选择「重试本轮」。") + extension;
    }
}
