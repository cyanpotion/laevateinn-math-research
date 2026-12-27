package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.venues.VenueAutomation;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class ResearchPilotJournalTest {
    private static final Path HOME = Path.of(".");
    @TempDir Path profile;
    private Notebook book;
    private String id, revision;

    private ResearchRun open(int limit) throws IOException {
        book = new Notebook(HOME, profile, profile.resolve("collection"));
        var topic = book.topics().add("Finite trees", "Is a path unique?");
        id = book.start(topic.id(), "stable", limit).id();
        book.saveDraft(id, "Trees", "A tree has a unique path between any two vertices.");
        revision = Stage.revisionOf(book, id);
        return book.saveRun(id, ResearchRun.start(id, 2, limit).instruct("survey", "核查选刊政策"));
    }

    private ResearchRun survey(ResearchRun ready, String summary, String gaps) throws Exception {
        var channel = new ResearchPilot.Channel() {
            @Override public boolean valid() { return true; }
            @Override public String send(UUID request, Message message, boolean search, boolean independent, int step) {
                assertTrue(search);
                assertEquals(2, step);
                return """
                        {"status":"COMPLETE","summary":"%s","quote":"选刊完成","gaps":%s,"data":%s}
                        """.formatted(summary, gaps, JournalStageTest.sample());
            }
        };
        try (var pilot = new ResearchPilot(book, HOME, profile, 1, Map.of(2, new JournalStage()), ignored -> {})) {
            var result = pilot.start(ready, 70, revision, channel).toCompletableFuture().get(60, TimeUnit.SECONDS);
            assertEquals(ResearchRun.Status.LIMIT, result.status());
            assertEquals(2, result.step());
            assertEquals(ResearchRun.Action.RETRY, result.history().getLast().action());
            return result;
        }
    }

    @Test void declaredGapsPreventAnyFirstChoiceOrReservation() throws Exception {
        var result = survey(open(1), "选刊完成", "[\"费用政策待核实\"]");
        assertTrue(result.gaps().contains("费用政策待核实"));
        var desk = new VenueAutomation(book, id, 1, HOME, profile);
        assertTrue(desk.registered().isEmpty());
        assertFalse(desk.hasRecord());
        assertTrue(book.store().readEvidence(id, JournalStage.FILE).isEmpty());
        assertTrue(book.store().readEvidence(id, JournalSearchReport.FILE).isEmpty());
        assertTrue(result.history().getLast().report().receipts().isEmpty());
    }

    @Test void contradictoryConclusionLeavesTheExistingSurveyAndSlotUntouched() throws Exception {
        var ready = open(2);
        String rules = book.rules().snapshot(2, RuleLoader.Role.COORDINATOR).digest();
        var pending = book.saveRun(id, ready.dispatch(revision, rules));
        var context = new Stage.Context(book, HOME, profile, pending, 1, 70, revision);
        var answer = new Stage.Answer(JournalStageTest.sample(), "earlier", true);
        assertTrue(new JournalStage().apply(context, answer, null).gaps().isEmpty());
        var archive = book.store().readEvidence(id, JournalStage.FILE).orElseThrow();
        var report = book.store().readEvidence(id, JournalSearchReport.FILE).orElseThrow();
        var before = new VenueAutomation(book, id, 1, HOME, profile);
        var retry = book.saveRun(id, pending.finish(pending.pending().id(), StepReport.unverified(revision, "待复查")));

        var result = survey(retry, "选刊完成，但尚未核实收费政策。", "[]");
        assertTrue(result.gaps().contains("回复仍含条件或未完成事项，请核对全文"));
        assertArrayEquals(archive, book.store().readEvidence(id, JournalStage.FILE).orElseThrow());
        assertArrayEquals(report, book.store().readEvidence(id, JournalSearchReport.FILE).orElseThrow());
        var after = new VenueAutomation(book, id, 1, HOME, profile);
        assertEquals(before.registered().orElseThrow(), after.registered().orElseThrow());
        assertEquals(before.generation(), after.generation());
        assertTrue(result.history().getLast().report().receipts().isEmpty());
    }
}
