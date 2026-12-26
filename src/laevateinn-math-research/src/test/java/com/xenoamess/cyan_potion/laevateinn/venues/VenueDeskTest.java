package com.xenoamess.cyan_potion.laevateinn.venues;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Delivery;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Event;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Evidence;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Registration;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Type;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class VenueDeskTest {
    private static final Path HOME = Path.of(".");
    private static final String ID = "venue-test";
    private static final String ROUTE = """
            [期刊]
            期刊=Synthetic Alpha
            路线=regular
            级别=主投
            分区体系=样例
            学科=数学
            分区版本=样例年
            分区=三区
            匹配=是
            理由=学科一致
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
            来源=https://synthetic.invalid/guide?lang=en | 合成核查记录 | 2000-01-01 | 2099-10-01
            """;

    @TempDir Path profile;

    private Notebook start() throws IOException {
        var book = new Notebook(HOME, profile, profile.resolve("shelf"));
        book.store().create(ID, "A synthetic manuscript");
        book.store().saveDraft(ID, "A sample lemma", null);
        return book;
    }

    private String template(Notebook book) throws IOException {
        return VenueDesk.template(book, ID, 1, HOME, profile);
    }

    private String form(Notebook book) throws IOException {
        String original = template(book);
        return original.substring(0, original.indexOf("\n[期刊]") + 1) + ROUTE;
    }

    private String save(Notebook book, String form) throws IOException {
        return VenueDesk.save(book, ID, 1, HOME, profile, form);
    }

    @Test void preferencesReservationsAndRealSubmissionLedgerShareOnePlan() throws IOException {
        var book = start();
        String empty = VenueDesk.report(book, ID, 1, HOME, profile);
        assertTrue(empty.contains("尚未录入"));
        String original = form(book) + ROUTE.replace("Alpha", "Beta").replace("费用=0", "费用=980");
        String report = save(book, original.replace("\n", "\r\n"));
        assertTrue(report.contains("首投建议  Synthetic Alpha"), report);
        assertTrue(report.contains("已占计划名额  Synthetic Alpha"));
        assertFalse(report.contains("synthetic.invalid"));
        assertTrue(save(book, original).startsWith("未保存"));
        String choice = template(book).replace("首投=自动", "首投=Synthetic Beta | regular");
        String blocked = save(book, choice.replace("优先免费\n要求", "只投免费\n要求"));
        assertTrue(blocked.contains("指定路线不可用"), blocked);
        assertTrue(blocked.contains("已占计划名额  Synthetic Alpha"));
        String changed = save(book, template(book).replace("只投免费\n要求", "优先免费\n要求"));
        assertTrue(changed.contains("已占计划名额  Synthetic Beta"), changed);
        var ledger = new SubmissionLedger(profile);
        assertTrue(ledger.timelines().isEmpty());
        ledger.open(new Registration(UUID.randomUUID(), "other", "Synthetic Alpha", "Article"),
                new Event(UUID.randomUUID(), Type.SUBMITTED, null, new Delivery(1, "", ""), null,
                        new Evidence("private-receipt", true), null));
        String refreshed = VenueDesk.report(book, ID, 1, HOME, profile);
        assertTrue(refreshed.contains("期刊等待名额已满"), refreshed);
        assertFalse(refreshed.contains("private-receipt"));
        String cancelled = save(book, template(book).replace("首投=Synthetic Beta | regular", "首投=取消计划"));
        assertTrue(cancelled.contains("已释放"), cancelled);
        assertFalse(VenueDesk.report(book, ID, 1, HOME, profile).contains("已占计划名额"));
        assertEquals(1, ledger.timelines().size());
    }

    @Test void bindingRejectsAnotherEditionAndOlderDraftsRemainReadable() throws IOException {
        var book = start();
        String first = save(book, form(book).replace("2099-10-01", "2001-10-01"));
        assertTrue(first.contains("暂无首投建议") && first.contains("需复核"), first);
        String prior = template(book);
        book.store().saveDraft(ID, "A sample lemma", null);
        assertTrue(save(book, prior).contains("最新稿"));
        assertTrue(VenueDesk.save(book, ID, 2, HOME, profile, prior).contains("变动"));
        assertTrue(VenueDesk.report(book, ID, 1, HOME, profile).contains("历史稿只读"));
        assertTrue(VenueDesk.report(book, ID, 2, HOME, profile).contains("尚未录入"));
        assertThrows(IOException.class, () -> VenueDesk.report(book, ID, 3, HOME, profile));
    }

    @Test void newerVersionCanFreeItsOwnPriorReservationWithoutChangingAnActualSubmission() throws IOException {
        var book = start();
        assertTrue(save(book, form(book)).contains("已占计划名额"));
        book.store().saveDraft(ID, "A revised argument", null);
        String fresh = VenueDesk.template(book, ID, 2, HOME, profile);
        String cancellation = fresh.substring(0, fresh.indexOf("\n[期刊]") + 1).replace("首投=自动", "首投=取消计划") + ROUTE;
        assertTrue(VenueDesk.save(book, ID, 2, HOME, profile, cancellation).contains("已释放"));
        var ledger = new SubmissionLedger(profile);
        ledger.open(new Registration(UUID.randomUUID(), ID, "Synthetic Alpha", "Article"),
                new Event(UUID.randomUUID(), Type.PLANNED, null, new Delivery(2, "", ""), null,
                        new Evidence("private-receipt", true), null));
        String attempt = VenueDesk.template(book, ID, 2, HOME, profile);
        assertTrue(VenueDesk.save(book, ID, 2, HOME, profile, attempt).startsWith("未保存"));
        assertTrue(ledger.timelines().getFirst().occupiesSlot());
    }

    @Test void inputErrorsDoNotReplaceEvidenceAndBudgetIncludesNonRefundableFees() throws IOException {
        var book = start();
        String initial = template(book);
        String complete = form(book);
        for (String invalid : new String[]{
                complete.replace("期刊=", "期刊=Mail@example.invalid\n期刊="),
                complete.replace("首投=自动", "首投=unknown | unknown"),
                complete.replace("实际AI辅助=研究和写作", "实际AI辅助="),
                complete.replace("预算上限=", "预算上限=1000"),
                complete.replace("已付=0", "已付=-4"),
                complete.replace("预算币种=", "预算币种=000"),
                complete.replace("来源=", "来源=javascript:")}) {
            String message = save(book, invalid);
            assertTrue(message.startsWith("未保存"), message);
            assertFalse(message.contains("Mail"));
            assertEquals(initial, template(book));
        }
        String limited = complete.replace("费用偏好=优先免费", "费用偏好=设上限")
                .replace("预算上限=", "预算上限=1000").replace("预算币种=", "预算币种=USD")
                .replace("已付=0", "已付=50").replace("费用=0", "费用=980");
        String report = save(book, limited);
        assertTrue(report.contains("计入已付费用后超出上限"), report);
        assertFalse(report.contains("已占计划名额"));
    }
}
