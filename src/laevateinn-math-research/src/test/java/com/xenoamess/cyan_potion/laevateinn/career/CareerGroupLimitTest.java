package com.xenoamess.cyan_potion.laevateinn.career;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class CareerGroupLimitTest {
    @TempDir Path home;

    private static ResearchRun retry(ResearchRun run) {
        var pending = run.dispatch("v", "rules");
        return pending.finish(pending.pending().id(), StepReport.unverified("v", "待补充"));
    }

    @ParameterizedTest @ValueSource(ints = {1, 3})
    void shelvingAndCreditUseTheFinalSettledSlotOfTheSelectedGroup(int rounds) throws Exception {
        var profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        var id = book.start(book.topics().add("Paths", "How many paths?").id(), "", 2).id();
        var first = retry(retry(ResearchRun.start(id, 7, 2)));
        var next = book.saveRun(id, first.extend(rounds));
        for (int i = 1; i < rounds; i++) next = retry(next);
        var pending = book.saveRun(id, next.dispatch("v", "rules"));
        assertEquals(rounds, pending.pending().number());
        var restored = new Notebook(home, profile).run(id).orElseThrow();
        var last = restored.interrupted(restored.pending().id(), "中断").recover();
        assertEquals(ResearchRun.Status.LIMIT, last.status());
        assertFalse(Career.finished(last));
        assertEquals(0, new Career(profile).refresh(book).completed());
        var shelved = book.saveRun(id, last.skip());
        var reopened = new Notebook(home, profile);
        assertEquals(Notebook.Kind.COMPLETED, reopened.kind(id));
        assertEquals(shelved, reopened.run(id).orElseThrow());
        assertTrue(Career.finished(shelved));
        assertEquals(2, shelved.limit());
        assertEquals(rounds, shelved.groupLimit());
        var summary = new Career(profile).refresh(reopened);
        assertEquals(1, summary.completed());
        assertEquals(Set.of(7), summary.completions().getFirst().skipped());
        assertEquals(summary, new Career(profile).refresh(reopened));
    }

    @Test void aSkipCannotBorrowThePriorGroupsSettlement() throws Exception {
        var book = new Notebook(home, home.resolve("profile"));
        var id = book.start(book.topics().add("Trees", "Count the leaves.").id(), "", 2).id();
        var next = book.saveRun(id, retry(retry(ResearchRun.start(id, 7, 2))).extend(1));
        var skip = retry(next).skip();
        var history = new ArrayList<>(next.history());
        history.add(skip.history().getLast());
        var forged = new ResearchRun(id, 2, 7, 2, 1, ResearchRun.Status.SHELVED,
                ResearchRun.Hold.NONE, null, skip.gaps(), history);
        assertFalse(Career.finished(forged));
        assertThrows(IOException.class, () -> book.saveRun(id, forged));
        assertEquals(Notebook.Kind.NOTES, book.kind(id));
        assertEquals(next, book.run(id).orElseThrow());
    }

    @Test void aPassHeldOnAnExtendedGroupCanOnlyBeResumedInThatGroup() {
        var pending = retry(ResearchRun.start("p", 7, 1)).extend(3).dispatch("v", "rules").pause();
        var receipts = StepReport.required(7).stream().map(c ->
                new StepReport.Receipt(c, "v", "local", c.name())).toList();
        var report = new StepReport("v", "整理完毕", StepReport.Meaning.COMPLETE, "整理完毕", List.of(), receipts);
        var held = pending.finish(pending.pending().id(), report);
        assertFalse(Career.finished(held));
        var resumed = held.resume();
        assertTrue(Career.finished(resumed));
        var history = new ArrayList<>(held.history());
        history.add(new ResearchRun.Event(ResearchRun.Action.RESUME, 7, 3, null, null, null, List.of()));
        var moved = new ResearchRun("p", 1, 7, 3, 1, resumed.phase(), resumed.hold(), null, List.of(), history);
        assertFalse(Career.finished(moved));
    }
}
