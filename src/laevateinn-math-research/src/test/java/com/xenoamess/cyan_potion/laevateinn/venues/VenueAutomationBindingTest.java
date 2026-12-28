package com.xenoamess.cyan_potion.laevateinn.venues;

import com.xenoamess.cyan_potion.laevateinn.journal.JournalPlanner.SelectionChanged;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleSelection;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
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
        return desk.survey(List.of(route(journal)));
    }

    private static Map<String, String> route(String journal) {
        var route = new HashMap<>(Map.of("期刊", journal, "路线", "regular", "级别", "主投", "分区体系", "样例",
                "学科", "数学", "分区版本", "样本", "分区", "三区", "匹配", "是", "理由", "学科一致", "开放获取", "否"));
        route.putAll(Map.of("AI研究", "允许", "AI写作", "允许", "AI披露", "要求", "AI署名", "禁止", "AI代投", "禁止",
                "费用", "0", "币种", "USD", "名额", "1", "冷却天数", "0", "冷却适用", "否"));
        route.put("来源", "https://synthetic.invalid/guide | 练习指南全页 | 2000-01-01 | 2099-12-31");
        return route;
    }

    @Test void anotherPaperTakingTheReviewedSlotDoesNotReserveTheFallbackOrWriteItsForm() throws IOException {
        var store = notebook().store();
        for (String id : List.of("waiting", "other")) {
            store.create(id, "Synthetic " + id);
            store.saveDraft(id, "A sample lemma", null);
        }
        var waiting = desk("waiting", 1);
        var routes = List.of(route("First Journal"), route("Fallback Journal"));
        var reviewed = waiting.survey(routes);
        assertEquals("First Journal", reviewed.selected().candidate().target().journal().name());
        var rules = reviewed.decision().rulesDigest();
        var other = desk("other", 1);
        var taken = other.reserve(survey(other, "First Journal"), rules, true).plan().checkedSlot();
        assertThrows(SelectionChanged.class, () -> waiting.reserve(reviewed, rules, true));
        var reopened = desk("waiting", 1);
        assertEquals(waiting.generation(), reopened.generation());
        assertFalse(reopened.hasRecord());
        assertTrue(reopened.registered().isEmpty());
        assertEquals(taken, desk("other", 1).registered().orElseThrow());
        var fresh = reopened.survey(routes);
        assertEquals("Fallback Journal", fresh.selected().candidate().target().journal().name());
        assertEquals(fresh.selected().candidate().target(), reopened.reserve(fresh, rules, true).plan().checkedSlot().target());
    }

    @Test void aReopenedDeskCannotReuseAProposalFromBeforeThePlayerChangedTheBudget() throws IOException {
        var book = notebook();
        book.store().create("paper", "Synthetic");
        book.store().saveDraft("paper", "A sample lemma", null);
        var route = route("Paid Journal");
        route.put("费用", "100");
        var before = desk("paper", 1);
        var proposal = before.survey(List.of(route));
        var rules = proposal.decision().rulesDigest();
        var header = VenueDesk.template(book, "paper", 1, HOME, profile).lines().findFirst().orElseThrow();
        var form = header + "\n" + proposal.survey().replace("费用偏好=优先免费", "费用偏好=只投免费");
        assertTrue(VenueDesk.save(book, "paper", 1, HOME, profile, form).startsWith("已保存"));
        var current = desk("paper", 1);
        assertTrue(current.registered().isEmpty());
        assertThrows(IOException.class, () -> before.reserve(proposal, rules, true));
        assertThrows(SelectionChanged.class, () -> current.reserve(proposal, rules, true));
        var after = desk("paper", 1);
        assertEquals(current.generation(), after.generation());
        assertTrue(after.registered().isEmpty());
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

    @Test void switchingLibrariesInvalidatesBothAnOpenEditorAndALateReservation(@TempDir Path library)
            throws IOException {
        var book = notebook();
        book.store().create("p", "Synthetic");
        book.store().saveDraft("p", "A sample lemma", null);
        var initial = desk("p", 1);
        var first = survey(initial, "First Journal");
        String bundled = first.decision().rulesDigest();
        var slot = initial.reserve(first, bundled, true).plan().checkedSlot();
        var pending = desk("p", 1);
        var late = survey(pending, "Late Journal");
        String editor = VenueDesk.template(book, "p", 1, HOME, profile);

        Files.writeString(library.resolve("rules.json"), """
                {"format":1,"common":[],"steps":{"2":["MEMORY.md"]}}
                """);
        Files.writeString(library.resolve("MEMORY.md"), """
                Unapproved note. 项目内同刊在投与已明确的投稿计划合计最多9篇，优先空刊。
                项目内同刊在投与已明确的投稿计划合计最多1篇，优先空刊。
                """);
        var selection = new RuleSelection(HOME, profile);
        selection.choosePrivate(library);
        assertThrows(IOException.class, () -> desk("p", 1));
        selection.approve(selection.preview("MEMORY.md", "2"));
        assertThrows(IOException.class, () -> pending.reserve(late, bundled, true));
        assertTrue(VenueDesk.save(book, "p", 1, HOME, profile, editor).startsWith("未保存"));

        var reopened = desk("p", 1);
        assertEquals(pending.generation(), reopened.generation());
        assertEquals(slot, reopened.registered().orElseThrow());
        var current = reopened.deskPlan();
        assertEquals(1, current.decision().projectLimit());
        assertThrows(IOException.class, current::checkedSlot);
        assertTrue(VenueDesk.report(book, "p", 1, HOME, profile).contains("第 2 步规范已变化"));
        String fresh = VenueDesk.template(book, "p", 1, HOME, profile);
        assertNotEquals(editor, fresh);
        assertEquals(editor.split("\n", 2)[1], fresh.split("\n", 2)[1]);
        selection.revoke("MEMORY.md");
        var gap = assertThrows(IOException.class, () -> survey(reopened, "Late Journal"));
        assertFalse(gap.getMessage().contains("MEMORY.md"));
        selection.approve(selection.preview("MEMORY.md", "2"));
        assertThrows(IOException.class, () -> reopened.reserve(current, current.decision().rulesDigest(), true));
        assertTrue(VenueDesk.save(book, "p", 1, HOME, profile, fresh).startsWith("未保存"));
        String reviewed = VenueDesk.template(book, "p", 1, HOME, profile);
        assertTrue(VenueDesk.save(book, "p", 1, HOME, profile, reviewed).startsWith("已保存"));
        var confirmed = desk("p", 1).deskPlan().checkedSlot();
        assertTrue(confirmed.evidence().startsWith(current.decision().rulesDigest() + "#"));

        selection.revoke("MEMORY.md");
        assertThrows(IOException.class, () -> VenueDesk.report(book, "p", 1, HOME, profile));
        String readOnly = VenueDesk.template(book, "p", 1, HOME, profile);
        assertTrue(readOnly.contains("仅供查阅") && readOnly.contains("First Journal"));
        assertFalse(readOnly.contains("Unapproved note"));
        selection.useBundled();
        assertEquals(confirmed, desk("p", 1).registered().orElseThrow());
        assertTrue(VenueDesk.save(book, "p", 1, HOME, profile, readOnly).startsWith("未保存"));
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
