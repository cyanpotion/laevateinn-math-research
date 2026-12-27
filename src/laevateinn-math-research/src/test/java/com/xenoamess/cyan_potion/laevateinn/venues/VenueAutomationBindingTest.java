package com.xenoamess.cyan_potion.laevateinn.venues;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class VenueAutomationBindingTest {
    private static final Path HOME = Path.of(".");
    @TempDir Path profile;

    private Notebook notebook() throws IOException {
        return new Notebook(HOME, profile, profile.resolve("collection"));
    }

    private VenueAutomation desk(String id, int edition) throws IOException {
        return new VenueAutomation(notebook(), id, edition, HOME, profile);
    }

    private static VenueAutomation.Plan survey(VenueAutomation desk, String journal) throws IOException {
        var route = new HashMap<>(Map.of("期刊", journal, "路线", "regular", "级别", "主投", "分区体系", "样例",
                "学科", "数学", "分区版本", "样本", "分区", "三区", "匹配", "是", "理由", "学科一致", "开放获取", "否"));
        route.putAll(Map.of("AI研究", "允许", "AI写作", "允许", "AI披露", "要求", "AI署名", "禁止", "AI代投", "禁止",
                "费用", "0", "币种", "USD", "名额", "1", "冷却天数", "0", "冷却适用", "否"));
        route.put("来源", "https://synthetic.invalid/guide | 练习指南全页 | 2000-01-01 | 2099-12-31");
        return desk.survey(List.of(route));
    }

    @Test void aLateSurveyCannotRollBackThePlanSavedFromANewerEdition() throws IOException {
        var book = notebook();
        String id = book.start(book.topics().add("Paths", "Count paths?").id(), "stable").id();
        book.saveDraft(id, "Paths", "We count paths.");
        var first = desk(id, 1);
        var original = survey(first, "First Journal");
        var rules = original.decision().rulesDigest();
        var initial = first.reserve(original, rules, true).plan().checkedSlot();
        var old = desk(id, 1);
        var late = survey(old, "Late Journal");

        notebook().saveDraft(id, 1, "Paths", "We count paths.");
        assertEquals(initial, desk(id, 1).deskPlan().checkedSlot());
        var current = desk(id, 2);
        var fresh = survey(current, "Second Journal");
        var reservation = current.reserve(fresh, rules, true);

        assertThrows(IOException.class, () -> old.reserve(late, rules, true));
        assertEquals(old.generation(), desk(id, 1).generation());
        assertEquals(reservation.plan().checkedSlot(), desk(id, 2).registered().orElseThrow());
        assertEquals(reservation.generation(), desk(id, 2).generation());
    }

    @Test void reusingAnEarlierSurveyInTheNewDeskDoesNotWriteItsFormOrOccupyASlot() throws IOException {
        var store = notebook().store();
        store.create("p", "Synthetic");
        store.saveDraft("p", "A sample lemma", null);
        var late = survey(desk("p", 1), "First Journal");
        store.saveDraft("p", "A sample lemma", null);
        var current = desk("p", 2);
        assertThrows(IOException.class, () -> current.reserve(late, late.decision().rulesDigest(), true));
        assertEquals(current.generation(), desk("p", 2).generation());
        assertTrue(desk("p", 2).registered().isEmpty());
    }

    @Test void identicalDraftsInSeparatePapersCannotShareAReservation() throws IOException {
        var store = notebook().store();
        for (String id : List.of("alpha", "beta")) {
            store.create(id, "Synthetic " + id);
            store.saveDraft(id, "A sample lemma", null);
        }
        var alpha = desk("alpha", 1);
        var beta = desk("beta", 1);
        var fromAlpha = survey(alpha, "First Journal");
        var fromBeta = survey(beta, "Second Journal");
        assertEquals(fromAlpha.request().revision(), fromBeta.request().revision());
        String rules = fromBeta.decision().rulesDigest();
        assertThrows(IOException.class, () -> beta.reserve(fromAlpha, rules, true));
        assertEquals(beta.generation(), desk("beta", 1).generation());
        assertTrue(desk("alpha", 1).registered().isEmpty());
        assertTrue(desk("beta", 1).registered().isEmpty());
        assertEquals("beta", beta.reserve(fromBeta, rules, true).plan().checkedSlot().paperId());
    }

    @Test void aFailedRevisionCheckUnderTheWriterLockPreservesTheFormAndSkipsReservation() throws IOException {
        var store = new VenueStore(profile, "paper", "v1");
        store.save(store.read().token(), "原选刊表");
        var original = store.read();
        var changed = new IOException("稿件版本已变更");
        var failure = assertThrows(IOException.class, () -> store.save(original.token(), "迟到的调查", () -> {
            try (var channel = FileChannel.open(profile.resolve("venues/write.lock"), StandardOpenOption.WRITE)) {
                assertThrows(OverlappingFileLockException.class, channel::tryLock);
            }
            assertEquals(original, store.read());
            throw changed;
        }, () -> fail("不能登记过期计划")));
        assertSame(changed, failure);
        assertEquals(original, store.read());
    }
}
