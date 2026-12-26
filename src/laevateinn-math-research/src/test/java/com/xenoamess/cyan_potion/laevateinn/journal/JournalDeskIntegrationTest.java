package com.xenoamess.cyan_potion.laevateinn.journal;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Delivery;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Event;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Evidence;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Registration;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Type;
import com.xenoamess.cyan_potion.laevateinn.venues.VenueDesk;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class JournalDeskIntegrationTest {
    private static final String PAPER = "sample";
    private static final String ROUTE = """
            [期刊]
            期刊=Sample Journal
            别名=S. Journal
            路线=regular
            级别=主投
            分区体系=样例
            学科=数学
            分区版本=测试
            分区=三区
            匹配=是
            理由=稿型合适
            AI研究=允许
            AI写作=允许
            AI披露=要求
            AI署名=禁止
            AI代投=禁止
            名额=1
            冷却天数=14
            冷却适用=是
            触发条件=拒稿日
            起算日期=
            开放获取=否
            费用=0
            币种=USD
            来源=https://synthetic.invalid/guide | 测试指南第 1 页 | 2000-01-01 | 2099-12-31
            """;

    @TempDir Path profile;

    private Notebook prepare() throws IOException {
        var notebook = new Notebook(profile, profile);
        notebook.store().create(PAPER, "Example");
        notebook.store().saveDraft(PAPER, "Sample draft", null);
        Path rules = Path.of("math_research_public");
        for (String path : new RuleLoader(rules).snapshot(2, RuleLoader.Role.COORDINATOR).paths()) {
            Path target = profile.resolve(rules).resolve(path);
            Files.createDirectories(target.getParent());
            Files.copy(rules.resolve(path), target);
        }
        return notebook;
    }

    private String save(Notebook notebook, String route) throws IOException {
        String template = VenueDesk.template(notebook, PAPER, 1, profile, profile);
        return VenueDesk.save(notebook, PAPER, 1, profile, profile,
                template.substring(0, template.indexOf("\n[期刊]") + 1) + route);
    }

    @Test void publicTableRefreshesLookupHintsWithoutReplacingVerifiedRankingOrOccupancy() throws IOException {
        Notebook notebook = prepare();
        Path pool = profile.resolve("math_research_public/docs/research/JOURNAL_POOL.md");
        String row = "| synthetic | S. Journal | 1 区 | 0000-0019 |\n";
        Files.writeString(pool, row);
        String route = ROUTE.replace("冷却适用=是", "冷却适用=否");
        String first = save(notebook, route);
        assertTrue(first.contains("ISSN 线索 0000-0019"), first);
        assertTrue(first.contains("三区") && !first.contains("1 区"));
        assertTrue(first.contains("本篇已占计划名额"));
        Files.writeString(pool, row.replace("0019", "0000"));
        String refreshed = VenueDesk.report(notebook, PAPER, 1, profile, profile);
        assertTrue(refreshed.contains("ISSN 线索 0000-0000"));
        assertFalse(refreshed.contains("0000-0019"));
        assertTrue(save(notebook, route + "ISSN=0000-0019\n").contains("与所填编号不同"));
        assertFalse(save(notebook, route + "ISSN=00000000\n").contains("ISSN 线索"));
    }

    @Test void blankDateUsesConfirmedMatchingTriggerAndRechecksAfterCorrection() throws IOException {
        Notebook notebook = prepare();
        var ledger = new SubmissionLedger(profile);
        UUID id = UUID.randomUUID();
        var at = ZonedDateTime.now(ZoneId.of("Asia/Shanghai")).minusDays(2);
        var source = new Evidence("private-record", true);
        ledger.open(new Registration(id, "prior", "S. Journal", "article"),
                new Event(UUID.randomUUID(), Type.SUBMITTED, at.minusDays(20), new Delivery(1, "", ""), null, source, null));
        var unconfirmed = Event.decision(UUID.randomUUID(), Type.REJECTED, at, new Evidence("pending", false));
        ledger.record(id, unconfirmed);
        String before = save(notebook, ROUTE);
        assertTrue(before.contains("缺少冷却期起算日期"), before);
        ledger.correct(id, unconfirmed.id(), Event.decision(UUID.randomUUID(), Type.REJECTED, at, source), "已核对");
        String revised = VenueDesk.report(notebook, PAPER, 1, profile, profile);
        assertTrue(revised.contains("核实的拒稿日 " + at.toLocalDate()), revised);
        assertTrue(revised.contains("期满 " + at.toLocalDate().plusDays(14)));
        assertFalse(revised.contains("本篇已占计划名额"));
        assertFalse(revised.contains("private-record"));
        assertTrue(save(notebook, ROUTE.replace("拒稿日", "撤回日")).contains("缺少冷却期起算日期"));
        assertTrue(save(notebook, ROUTE.replace("拒稿日", "投稿日")).contains("本篇已占计划名额"));
    }
}
