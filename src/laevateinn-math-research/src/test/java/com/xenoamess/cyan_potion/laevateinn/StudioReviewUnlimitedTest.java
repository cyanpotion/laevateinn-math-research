package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Status;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

final class StudioReviewUnlimitedTest {
    private static ResearchRun reopen(ResearchRun run) throws IOException {
        var mapper = new ObjectMapper();
        return mapper.readValue(mapper.writeValueAsBytes(run), ResearchRun.class);
    }

    private static ResearchRun choose(ResearchRun run, String choice) {
        return StudioReview.apply(run, StudioReview.template(run).replaceFirst("选择=", "选择=" + choice));
    }

    @ParameterizedTest @ValueSource(ints = {1, 5, 6})
    void unresolvedRoundStaysReservedAcrossRestartAndRecoveryNeverRequiresRenewal(int step) throws IOException {
        var pending = ResearchRun.start("paper", step).dispatch("v1", "rules");
        var unknown = reopen(pending.uncertain(pending.pending().id()));
        var sheet = StudioReview.receiptTemplate(unknown);
        for (var text : List.of(sheet, StudioReview.template(unknown))) {
            assertTrue(text.contains("已用 0 轮，轮次不限"), text);
            assertFalse(text.contains("-1") || text.contains("最后一个名额") || text.contains("续组"), text);
        }
        var lost = StudioReview.reconcile(unknown, sheet.replaceFirst("选择=", "选择=确认结果丢失"));
        var blocked = choose(reopen(lost.stop()), "恢复");
        assertEquals(Status.BLOCKED, blocked.status());
        var text = StudioReview.template(blocked);
        assertTrue(text.contains("已用 1 轮，轮次不限") && text.contains("「重试本轮」"), text);
        assertFalse(text.contains("重新授权") || text.contains("「已解除」"), text);
        assertFalse(text.contains("还剩") || text.contains("用完") || text.contains("续组"), text);
        var ready = choose(blocked, "重试本轮");
        assertEquals(Status.READY, ready.status());
        assertEquals(1, ready.used());
        assertEquals(1, ready.total());
        assertNull(ready.pending());
        assertThrows(IllegalArgumentException.class, () -> choose(ready, "续组 1000"));
    }

    @Test void unlimitedRoundsDoNotRemoveTheLocalRequestBudgetOrConsumeARejectedAttempt() {
        var sent = ResearchRun.start("paper", 5).dispatch("v1", "rules");
        var blocked = sent.reject(sent.pending().id(), ResearchPilot.budgetGap(List.of()));
        var text = StudioReview.template(blocked);
        assertTrue(text.contains("已用 0 轮，轮次不限") && text.contains(StudioBudget.REVIEW_MINIMUM), text);
        assertFalse(text.contains("还剩 -") || text.contains("续组"), text);
        assertEquals(0, choose(blocked, "重试本轮").used());
    }

    @Test void aLargeExplicitRenewalKeepsTheFinitePaperDefaultAndItsRemainingCount() throws IOException {
        var sent = ResearchRun.start("paper", 4, 1).dispatch("v1", "rules");
        var capped = reopen(sent.finish(sent.pending().id(), StepReport.unverified("v1", "缺少证据")));
        var renewed = reopen(choose(capped, "续组　１０００"));
        assertEquals(1, renewed.limit());
        assertEquals(1000, renewed.groupLimit());
        assertTrue(StudioReview.template(renewed).contains("第 1 组 · 续组 1000 轮"));
        var pending = renewed.dispatch("v1", "rules");
        var blocked = pending.interrupted(pending.pending().id(), "中断");
        var text = StudioReview.template(blocked);
        assertTrue(text.contains("已用 1/1000 次") && text.contains("还剩 999 次"), text);
        assertEquals(1, choose(blocked, "重试本轮").used());
    }
}
