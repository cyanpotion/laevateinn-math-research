package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.xenoamess.cyan_potion.laevateinn.letters.LetterDesk;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class LetterDeskJournalTest {
    @Test void onlyASubmissionChoiceCanAddressANewLetterAndItsRouteIsNotAnArticleType(@TempDir Path root)
            throws Exception {
        var home = Path.of(".");
        var profile = root.resolve("profile");
        var book = new Notebook(home, profile, root.resolve("papers"));
        var id = book.start(book.topics().add("Trees", "Count edges").id(), "stable").id();
        book.saveDraft(id, "Counting edges", "A synthetic proof.");
        String revision = Stage.revisionOf(book, id);
        var rules = new RuleLoader(home.resolve("math_research_public")).snapshot(2, RuleLoader.Role.COORDINATOR);
        var run = ResearchRun.start(id, 2).dispatch(revision, rules.digest());
        book.saveRun(id, run);
        var context = new Stage.Context(book, home, profile, run, 1, 70, revision);
        var stage = new JournalStage();
        var data = JournalStageTest.sample();
        data.withArray("routes").remove(2);
        data.withArray("routes").remove(1);
        data.withObject("/routes/0").put("名额", "0").put("可预留", "否");
        var reference = stage.apply(context, new Stage.Answer(data, "writing", true), null);
        assertTrue(reference.gaps().isEmpty(), reference.gaps()::toString);
        assertEquals("Example 1", JournalStage.firstChoice(context).journal());
        assertTrue(LetterDesk.template(book, id, 1, home, profile).contains("[Target journal]"));

        data.withObject("/routes/0").put("名额", "1").put("可预留", "是");
        var checked = stage.apply(context, new Stage.Answer(data, "checked", true), null);
        assertTrue(checked.gaps().isEmpty(), checked.gaps()::toString);
        var ready = run.finish(run.pending().id(), new StepReport(revision, "选刊完成", StepReport.Meaning.COMPLETE,
                "选刊完成", List.of(), checked.receipts()));
        book.saveRun(id, ready);
        var reopened = new Notebook(home, profile, root.resolve("papers"));
        String form = LetterDesk.template(reopened, id, 1, home, profile);
        assertTrue(form.contains("Dear Editors of Example 1,"));
        assertTrue(form.contains("“Counting edges” for publication as [Article type]."));
        assertFalse(form.contains("regular") || form.contains("synthetic.invalid"));
        assertTrue(new SubmissionLedger(profile).timelines().isEmpty());
        assertTrue(LetterDesk.saved(reopened, id, 1, home, profile).isEmpty());
        assertEquals(ready, reopened.run(id).orElseThrow());
    }
}
