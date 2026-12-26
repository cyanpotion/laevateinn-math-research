package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger;
import com.xenoamess.cyan_potion.laevateinn.venues.VenueDesk;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/** Reproduce an editor left open while another manuscript takes the requested journal's last slot. */
class ForumCheckpointTest {
    private static final Path GAME = Path.of(".");
    @TempDir Path profile;

    @Test void aBlockedManualSwitchRetainsThePriorEditionUntilReconfirmedAfterAnotherPaperReleases()
            throws IOException {
        Path shelf = profile.resolve("papers");
        var notebook = new Notebook(GAME, profile, shelf);
        for (String id : new String[]{"first", "second"}) {
            notebook.store().create(id, "Synthetic " + id);
            notebook.store().saveDraft(id, "A note on paths in trees.", null);
        }
        String alpha = journal("Alpha", "2099-12-31");
        String beta = journal("Beta", "2099-12-31");
        String original = VenueDesk.save(notebook, "first", 1, GAME, profile, header(notebook, "first", 1) + alpha);
        assertTrue(original.contains("已占计划名额  Alpha"), original);
        String staleCancel = VenueDesk.template(notebook, "first", 1, GAME, profile)
                .replace("首投=自动", "首投=取消计划");
        notebook.store().saveDraft("first", "The revised argument.", null);
        String switchRequest = header(notebook, "first", 2).replace("首投=自动", "首投=Beta | regular")
                + journal("Alpha", "2001-01-01") + beta;

        var competingDesk = new Notebook(GAME, profile, shelf);
        String occupied = VenueDesk.save(competingDesk, "second", 1, GAME, profile,
                header(competingDesk, "second", 1) + beta);
        assertTrue(occupied.contains("已占计划名额  Beta"), occupied);
        String blocked = VenueDesk.save(notebook, "first", 2, GAME, profile, switchRequest);
        assertTrue(blocked.contains("指定路线不可用"), blocked);
        assertTrue(blocked.contains("名额已满"));
        assertTrue(blocked.contains("本篇已占计划名额  Alpha"));
        assertTrue(blocked.contains("已占名额对应另一版稿件"));
        assertTrue(blocked.contains("含已过期记录"));

        String cancel = VenueDesk.template(competingDesk, "second", 1, GAME, profile)
                .replace("首投=自动", "首投=取消计划");
        assertTrue(VenueDesk.save(competingDesk, "second", 1, GAME, profile, cancel).contains("已释放"));
        var reopened = new Notebook(GAME, profile, shelf);
        String preview = VenueDesk.report(reopened, "first", 2, GAME, profile);
        assertTrue(preview.contains("玩家指定  Beta"), preview);
        assertTrue(preview.contains("名额尚未切换"));
        assertTrue(preview.contains("本篇已占计划名额  Alpha"));
        String current = VenueDesk.template(reopened, "first", 2, GAME, profile);
        String moved = VenueDesk.save(reopened, "first", 2, GAME, profile, current);
        assertTrue(moved.contains("本机计划已按玩家指定登记"), moved);
        assertTrue(moved.contains("本篇已占计划名额  Beta"));
        assertFalse(moved.contains("已占名额对应另一版稿件"));
        assertTrue(VenueDesk.save(notebook, "first", 1, GAME, profile, staleCancel).startsWith("未保存"));
        assertTrue(VenueDesk.report(reopened, "first", 2, GAME, profile).contains("本篇已占计划名额  Beta"));
        assertTrue(new SubmissionLedger(profile).timelines().isEmpty());
    }

    private String header(Notebook notebook, String id, int edition) throws IOException {
        String template = VenueDesk.template(notebook, id, edition, GAME, profile);
        return template.substring(0, template.indexOf("\n[期刊]") + 1);
    }

    private static String journal(String journal, String expiration) {
        return """
                [期刊]
                期刊=%s
                路线=regular
                级别=主投
                分区体系=合成
                学科=数学
                分区版本=样本
                分区=三区
                匹配=是
                理由=范围与稿件一致
                AI研究=允许
                AI写作=允许
                AI披露=要求
                AI署名=禁止
                AI代投=禁止
                名额=1
                冷却天数=0
                冷却适用=否
                触发条件=决定日
                开放获取=否
                费用=0
                币种=USD
                来源=https://policy.invalid/guide | 合成样本 | 2000-01-01 | %s
                """.formatted(journal, expiration);
    }
}
