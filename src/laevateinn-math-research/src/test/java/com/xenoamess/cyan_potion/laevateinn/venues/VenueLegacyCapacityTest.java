package com.xenoamess.cyan_potion.laevateinn.venues;

import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Delivery;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Event;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Registration;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Type;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class VenueLegacyCapacityTest {
    @TempDir Path profile;

    private String report(int capacity) throws Exception {
        String template = VenueForm.template();
        String form = template.substring(0, template.indexOf("[期刊]\n")) + """
                [期刊]
                期刊=Test Journal
                路线=常规
                级别=主投
                分区体系=练习分区
                学科=数学
                分区版本=练习版
                分区=三区
                匹配=是
                理由=该刊近期刊登过同类短文
                AI研究=允许
                AI写作=允许
                AI披露=要求
                AI署名=禁止
                AI代投=禁止
                名额=%d
                冷却天数=0
                冷却适用=否
                触发条件=决定日
                开放获取=否
                费用=0
                币种=USD
                来源=https://example.invalid/guide | 合成指南 | 2000-01-01 | 2099-12-31
                """.formatted(capacity);
        var request = VenueForm.parseForSave(form, "current", "draft").request();
        var decision = VenueDesk.planner(Path.of("."), profile).compare(request);
        return VenueReport.render(request, decision);
    }

    @Test void theReportCannotClaimExactAvailabilityOrAnEmptyJournalUntilThePlanCloses() throws Exception {
        var ledger = new SubmissionLedger(profile);
        var registration = new Registration(UUID.randomUUID(), "private-paper", "Placeholder", "regular");
        ledger.open(registration, new Event(UUID.randomUUID(), Type.PLANNED, null,
                new Delivery(1, "", ""), null, null, null));
        var file = profile.resolve("submissions/ledger.json");
        Files.writeString(file, Files.readString(file).replace("Placeholder", "—"));
        String blocked = report(1);
        assertTrue(blocked.contains("暂无首投建议"));
        String open = report(2);
        assertTrue(open.contains("首投建议  Test Journal"));
        for (String text : new String[]{blocked, open}) {
            assertTrue(text.contains("刊名无法识别"), text);
            assertFalse(text.contains("扣除其他稿件后剩"), text);
            assertFalse(text.contains("同刊暂无其他在投或计划"), text);
            assertFalse(text.contains("private-paper"));
        }
        ledger.record(registration.id(), Event.decision(UUID.randomUUID(), Type.CANCELLED, null, null));
        String available = report(1);
        assertTrue(available.contains("扣除其他稿件后剩 1 个名额"));
        assertTrue(available.contains("同刊暂无其他在投或计划"));
    }
}
