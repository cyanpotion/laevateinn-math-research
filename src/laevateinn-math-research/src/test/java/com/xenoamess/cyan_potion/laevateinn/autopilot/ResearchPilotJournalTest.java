package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.node.ObjectNode;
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

    private ResearchRun survey(ResearchRun ready, ObjectNode data, String gaps) throws Exception {
        return survey(ready, data, gaps, "选刊完成。");
    }

    private ResearchRun survey(ResearchRun ready, ObjectNode data, String gaps, String summary) throws Exception {
        var channel = new ResearchPilot.Channel() {
            @Override public boolean valid() { return true; }
            @Override public String send(UUID request, Message message, boolean search, boolean independent, int step) {
                assertTrue(search);
                assertFalse(independent);
                assertEquals(2, step);
                return """
                        {"status":"COMPLETE","summary":"%s","quote":"选刊完成","gaps":%s,"data":%s}
                        """.formatted(summary, gaps, data);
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

    @Test void aGeneralApprovalCannotOverrideTheSelectedRoutesFeeVeto() throws Exception {
        var data = JournalStageTest.sample();
        data.putObject("selfCheck").put("policy", true).put("cost", true).put("fit", true);
        ((ObjectNode) data.at("/routes/0")).put("费用有据", "否").put("可预留", "否");
        var result = survey(open(1), data, "[]", "选刊完成。首选刊费用缺证，请勿预留。");
        var report = result.history().getLast().report();
        assertTrue(report.receipts().isEmpty());
        assertTrue(report.localGaps().getFirst().startsWith("第 1 条的费用有据"));
        assertTrue(new VenueAutomation(book, id, 1, HOME, profile).registered().isEmpty());
        assertTrue(book.store().readEvidence(id, JournalStage.FILE).isEmpty());
        assertTrue(book.store().readEvidence(id, JournalSearchReport.FILE).isEmpty());
        assertTrue(JournalDraft.read(book, result, JournalDraft.latestIndex(result)).orElseThrow()
                .report().contains("费用有据  否"));
    }

    @Test void declaredGapsPreventAnyFirstChoiceOrReservation() throws Exception {
        var result = survey(open(1), JournalStageTest.sample(), "[\"费用政策待核实\"]");
        assertTrue(result.gaps().contains("费用政策待核实"));
        var desk = new VenueAutomation(book, id, 1, HOME, profile);
        assertTrue(desk.registered().isEmpty());
        assertFalse(desk.hasRecord());
        assertTrue(book.store().readEvidence(id, JournalStage.FILE).isEmpty());
        assertTrue(book.store().readEvidence(id, JournalSearchReport.FILE).isEmpty());
        assertTrue(result.history().getLast().report().receipts().isEmpty());
    }

    @Test void theModelsCostVetoLeavesTheExistingSurveyAndSlotUntouched() throws Exception {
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

        var data = JournalStageTest.sample();
        data.putObject("selfCheck").put("policy", true).put("cost", false).put("fit", true);
        var result = survey(retry, data, "[]");
        assertTrue(result.gaps().stream().anyMatch(gap -> gap.contains("费用")));
        assertEquals(StepReport.Meaning.INCOMPLETE, result.history().getLast().report().meaning());
        book = new Notebook(HOME, profile, profile.resolve("collection"));
        assertEquals(result, book.run(id).orElseThrow());
        assertArrayEquals(archive, book.store().readEvidence(id, JournalStage.FILE).orElseThrow());
        assertArrayEquals(report, book.store().readEvidence(id, JournalSearchReport.FILE).orElseThrow());
        var after = new VenueAutomation(book, id, 1, HOME, profile);
        assertEquals(before.registered().orElseThrow(), after.registered().orElseThrow());
        assertEquals(before.generation(), after.generation());
        assertTrue(result.history().getLast().report().receipts().isEmpty());
    }

    @Test void correctingAMissingCostCheckAllowsFutureAuthorDutiesInTheSummary() throws Exception {
        var ready = open(1);
        String summary = "选刊完成。作者投稿时仍需披露 AI 使用。";
        var channel = new ResearchPilot.Channel() {
            int surveys;
            @Override public boolean valid() { return true; }
            @Override public String send(UUID request, Message message, boolean search, boolean independent, int step)
                    throws IOException {
                assertFalse(independent);
                if (step == 3) return """
                        {"status":"BLOCKED","summary":"暂停优化。","quote":"暂停优化。","gaps":["暂停优化"],"data":{}}
                        """;
                assertEquals(2, step);
                var data = JournalStageTest.sample();
                var checks = data.putObject("selfCheck").put("policy", true).put("fit", true);
                if (++surveys == 1) {
                    assertTrue(search);
                } else {
                    assertEquals(2, surveys);
                    assertFalse(search);
                    assertTrue(message.instructions().contains("selfCheck"));
                    assertTrue(new VenueAutomation(book, id, 1, HOME, profile).registered().isEmpty());
                    assertTrue(book.store().readEvidence(id, JournalStage.FILE).isEmpty());
                    assertTrue(book.store().readEvidence(id, JournalSearchReport.FILE).isEmpty());
                    checks.put("cost", true);
                }
                return """
                        {"status":"COMPLETE","summary":"%s","quote":"选刊完成。","gaps":[],"data":%s}
                        """.formatted(summary, data);
            }
        };
        Stage stop = new Stage() {
            @Override public String format(boolean independent) { return "暂停优化。"; }
            @Override public Evidence apply(Context c, Answer main, Answer blind) {
                return Evidence.awaiting(c, "暂停优化。");
            }
        };
        try (var pilot = new ResearchPilot(book, HOME, profile, 1, Map.of(2, new JournalStage(), 3, stop), ignored -> {})) {
            var result = pilot.start(ready, 70, revision, channel).toCompletableFuture().get(60, TimeUnit.SECONDS);
            assertEquals(2, channel.surveys);
            assertEquals(3, result.step());
            var decisions = result.history().stream().filter(e -> e.step() == 2 && e.report() != null).toList();
            assertEquals(1, decisions.size());
            var event = decisions.getFirst();
            assertEquals(ResearchRun.Action.PASS, event.action());
            assertEquals(summary, event.report().reply());
            assertEquals(StepReport.Meaning.COMPLETE, event.report().meaning());
            assertTrue(event.report().gaps(2).isEmpty());
            book = new Notebook(HOME, profile, profile.resolve("collection"));
            assertEquals(result, book.run(id).orElseThrow());
            assertTrue(new VenueAutomation(book, id, 1, HOME, profile).registered().isPresent());
            assertTrue(book.store().readEvidence(id, JournalStage.FILE).isPresent());
            assertTrue(book.store().readEvidence(id, JournalSearchReport.FILE).isPresent());
        }
    }
}
