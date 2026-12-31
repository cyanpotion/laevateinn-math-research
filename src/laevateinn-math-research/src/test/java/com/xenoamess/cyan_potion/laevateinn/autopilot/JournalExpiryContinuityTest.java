package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.venues.VenueAutomation;
import com.xenoamess.cyan_potion.laevateinn.venues.VenueDesk;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Isolated;

import java.io.IOException;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.TimeZone;

import static org.junit.jupiter.api.Assertions.*;

@Isolated("Simulate a local date rollover in this JVM only")
class JournalExpiryContinuityTest {
    @Test void optimizationCanReopenTheSelectedRouteWithoutRenewingItsSources(@TempDir Path profile) throws Exception {
        var original = TimeZone.getDefault();
        try {
            // Pick two adjacent local dates away from midnight, without changing the host clock.
            int utc = LocalTime.now(ZoneOffset.UTC).getHour();
            int offset = utc < 12 ? -2 - utc : 22 - utc;
            TimeZone.setDefault(TimeZone.getTimeZone(ZoneOffset.ofHours(offset)));
            var today = LocalDate.now();
            var home = Path.of(".");
            var book = new Notebook(home, profile, profile.resolve("collection"));
            var id = book.start(book.topics().add("Trees", "Is the path unique?").id(), "stable").id();
            book.store().saveDraft(id, "Two distinct paths would contain a cycle.", null);
            var revision = Stage.revisionOf(book, id);
            var rules = book.rules().snapshot(2, RuleLoader.Role.COORDINATOR).digest();
            var survey = book.saveRun(id, ResearchRun.start(id, 2).dispatch(revision, rules));
            var data = JournalStageTest.sample();
            for (var row : data.required("routes")) {
                for (String key : JournalStage.SOURCES) {
                    var value = row.required(key).textValue();
                    ((ObjectNode) row).put(key, value.substring(0, value.lastIndexOf('|') + 1) + " 未注明");
                }
            }
            var evidence = new JournalStage().apply(new Stage.Context(book, home, profile, survey, 1, 70, revision),
                    new Stage.Answer(data, "synthetic-survey", true), null);
            assertTrue(evidence.gaps().isEmpty(), evidence.gaps()::toString);
            var ready = book.saveRun(id, survey.finish(survey.pending().id(), new StepReport(revision, "选刊完成",
                    StepReport.Meaning.COMPLETE, "选刊完成", List.of(), evidence.receipts())));
            assertEquals(ResearchRun.Action.PASS, ready.history().getLast().action());
            assertEquals(2, ready.history().getLast().step());
            assertEquals(3, ready.step());
            var optimize = new OptimizeStage();
            var current = new Stage.Context(book, home, profile, ready, 1, 70, revision);
            var choice = JournalStage.firstChoice(current);
            assertEquals("Example 1", choice.journal());
            assertTrue(optimize.context(current).contains(choice.journal()));
            var archive = book.store().readCommittedEvidence(id, JournalStage.FILE).orElseThrow();

            TimeZone.setDefault(TimeZone.getTimeZone(ZoneOffset.ofHours(offset + 4)));
            assertEquals(today.plusDays(1), LocalDate.now());
            var reopened = new Notebook(home, profile, profile.resolve("collection"));
            var desk = new VenueAutomation(reopened, id, 1, home, profile);
            assertTrue(desk.registered().isPresent());
            assertTrue(desk.deskPlan().decision().recommendation().isPresent());
            var next = new Stage.Context(reopened, home, profile, reopened.run(id).orElseThrow(), 1, 70, revision);
            assertEquals(ready, next.run());
            assertEquals(choice, JournalStage.firstChoice(next));
            assertThrows(IOException.class, () -> JournalStage.submissionChoice(next));
            var input = optimize.context(next);
            assertTrue(input.contains("\"journal\":\"" + choice.journal() + "\""));
            assertTrue(input.contains("\"route\":\"" + choice.route() + "\""));
            assertArrayEquals(archive, reopened.store().readCommittedEvidence(id, JournalStage.FILE).orElseThrow());

            // A historical target cannot restore a reservation the player has since released.
            var form = VenueDesk.template(reopened, id, 1, home, profile).replace("首投=自动", "首投=取消计划");
            assertTrue(VenueDesk.save(reopened, id, 1, home, profile, form).contains("已释放"));
            assertThrows(IOException.class, () -> optimize.context(next));
        } finally {
            TimeZone.setDefault(original);
        }
    }
}
