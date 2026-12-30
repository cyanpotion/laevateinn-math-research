package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.autopilot.JournalDraft;
import com.xenoamess.cyan_potion.laevateinn.autopilot.JournalDraftTest;
import com.xenoamess.cyan_potion.laevateinn.autopilot.JournalStage;
import com.xenoamess.cyan_potion.laevateinn.autopilot.OpeningStage;
import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.venues.VenueAutomation;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(60)
final class StudioJournalDraftTest {
    private static final String JOURNAL = "Private Tree Review";
    @TempDir Path home;
    private Path profile;
    private ResearchSession room;
    private Notebook book;
    private String id;

    @BeforeEach void prepare() throws Exception {
        profile = home.resolve("player");
        new StudioExecution(profile).save(StudioExecution.Feature.RESEARCH, StudioExecution.Mode.DIRECT);
        var rules = Files.createDirectory(home.resolve("math_research_public"));
        Files.writeString(rules.resolve("rules.json"), """
                {"format":1,"name":"math_research_public","common":[],"steps":{"1":["tree.md"],"2":["survey.md"]}}
                """);
        Files.writeString(rules.resolve("tree.md"), "Compare prior results.");
        Files.writeString(rules.resolve("survey.md"), "项目内同刊在投与已明确的投稿计划合计最多两篇，优先空刊。");
        room = new ResearchSession(home, profile, false, SyntheticAdvisor.open(home, profile, (owner, browser) -> {}));
        room.accounts.refresh.close();
        book = room.notebook;
        var card = book.topics().add("Trees", "Are paths unique?");
        id = book.startReviewed(card, "stable", 10, Notebook.Harness.DIRECT).id();
    }

    @AfterEach void close() {
        if (room != null) room.close();
    }

    private void finishOpening() throws Exception {
        book.saveDraft(id, "Trees", "A tree has a unique path between any two vertices.");
        String revision = Stage.revisionOf(book, id);
        var opening = book.run(id).orElseThrow().dispatch(revision,
                book.rules().snapshot(1, RuleLoader.Role.COORDINATOR).digest());
        var receipts = StepReport.required(1).stream()
                .map(check -> new StepReport.Receipt(check, revision, "fixture", "synthetic")).toList();
        var report = new StepReport(revision, "初稿完成", StepReport.Meaning.COMPLETE, "初稿完成", List.of(), receipts);
        assertEquals(2, book.saveRun(id, opening.finish(opening.pending().id(), report)).step());
    }

    private void incomplete(Stage stage, ObjectNode data) throws Exception {
        var ready = book.run(id).orElseThrow();
        String revision = Stage.revisionOf(book, id);
        var rules = book.rules().snapshot(ready.step(), RuleLoader.Role.COORDINATOR);
        var run = book.saveRun(id, ready.dispatch(revision, rules.digest()));
        var context = new Stage.Context(book, home, profile, run, book.store().open(id).versions().size(), 70, revision);
        var now = Instant.now();
        var answer = new Stage.Answer(data, UUID.randomUUID().toString(), true, now, now, false,
                StepReport.Meaning.INCOMPLETE, List.of("https://synthetic.invalid/evidence"));
        var result = stage.apply(context, answer, null);
        var report = new StepReport(result.revision(), "仍需核查", answer.meaning(), "仍需核查",
                result.gaps(), result.receipts(), result.gaps().size());
        var saved = book.saveRun(id, run.finish(run.pending().id(), report));
        assertEquals(ResearchRun.Action.RETRY, saved.history().getLast().action());
    }

    private void survey(String name) throws Exception {
        var data = JournalDraftTest.sample();
        ((ObjectNode) data.at("/routes/0")).put("期刊", name);
        incomplete(new JournalStage(), data);
    }

    private void press(String name) {
        assertTrue(room.execute("press", JSON.createObjectNode().put("id", name)).path("ok").asBoolean(), name);
    }

    private JsonNode button(String name) {
        return room.state().path("controls").valueStream().filter(c -> name.equals(c.path("id").asText()))
                .findFirst().orElse(null);
    }

    private void records() {
        press("library");
        press("book_0");
        press("research_record");
        assertEquals(id, room.paper.id());
    }

    private void view() throws InterruptedException {
        var control = button("journal_draft");
        assertNotNull(control);
        assertTrue(control.path("nativeOnly").asBoolean());
        var point = JSON.createObjectNode().put("x", control.path("x").asInt()).put("y", control.path("y").asInt());
        assertThrows(IllegalArgumentException.class, () -> press("journal_draft"));
        assertThrows(IllegalArgumentException.class, () -> room.execute("ui_click", point));
        assertEquals(ResearchSession.Screen.RESEARCH, room.screen);
        assertTrue(room.progress.isEmpty());
        assertTrue(room.input("ui_click", point).path("ok").asBoolean(), () -> room.message);
        while (!room.progress.isEmpty()) {
            room.tick();
            Thread.sleep(5);
        }
        assertEquals(ResearchSession.Screen.REPORT, room.screen, room.message);
        assertEquals(StudioJournalDraft.TITLE, room.reportTitle);
    }

    @Test void latestSurveyIsPrivateOnEveryPageAndViewingCannotRegisterIt() throws Exception {
        finishOpening();
        survey("Previous Tree Review");
        survey(JOURNAL);
        records();
        var run = room.run;
        var paper = book.store().open(id);
        var draft = JournalDraft.read(book, run, JournalDraft.latestIndex(run)).orElseThrow();
        assertNull(button("opening_draft"));
        view();
        assertEquals(draft.report(), room.report);
        assertTrue(room.report.contains("未采纳"));
        assertTrue(room.report.contains(JOURNAL));
        assertFalse(room.report.contains("Previous Tree Review"));
        assertFalse(room.state().toString().contains(JOURNAL));
        room.nativeCapture(() -> fail("Private survey must not be captured"));
        var mask = room.screenshot();
        assertTrue(mask.length > 0);
        press("report_next");
        assertEquals(1, room.reportPage);
        assertFalse(room.state().toString().contains(JOURNAL));
        assertArrayEquals(mask, room.screenshot());
        press("report_close");
        assertEquals(ResearchSession.Screen.RESEARCH, room.screen);
        assertTrue(room.report.isEmpty());
        assertEquals(0, room.reportPage);
        assertNotEquals(StudioJournalDraft.TITLE, room.reportTitle);
        assertEquals(run, book.run(id).orElseThrow());
        assertEquals(paper, book.store().open(id));
        assertTrue(new VenueAutomation(book, id, 1, home, profile).registered().isEmpty());
    }

    @Test void aStoredOpeningDraftHasItsOwnButtonAndCannotReplaceTheSurvey() throws Exception {
        incomplete(new OpeningStage(), JSON.createObjectNode().put("title", "Early theorem")
                .put("body", "Consider a single edge in a tree on two vertices."));
        finishOpening();
        survey(JOURNAL);
        records();
        assertTrue(button("opening_draft").path("nativeOnly").asBoolean());
        view();
        assertTrue(room.report.contains(JOURNAL));
        assertFalse(room.report.contains("Early theorem"));
        assertTrue(room.input("ui_key", JSON.createObjectNode().put("key", "ESCAPE")).path("ok").asBoolean());
        assertEquals(ResearchSession.Screen.RESEARCH, room.screen);
        assertTrue(room.report.isEmpty());
        assertNotNull(button("opening_draft"));
    }

    @Test void stepTwoAloneDoesNotOfferADraft() throws Exception {
        finishOpening();
        records();
        assertNull(button("journal_draft"));
    }

    @Test void aChangedRecordCannotExposeAnEarlierSurvey() throws Exception {
        finishOpening();
        survey(JOURNAL);
        records();
        book.saveRun(id, room.run.pause());
        view();
        assertTrue(room.report.contains("重新打开"));
        assertFalse(room.report.contains(JOURNAL));
    }
}
