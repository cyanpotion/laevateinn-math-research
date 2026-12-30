package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.autopilot.OpeningStage;
import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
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
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(60)
final class StudioOpeningDraftTest {
    private static final String TITLE = "Consecutive Pairs on Finite Paths";
    private static final String BODY = IntStream.rangeClosed(2, 22)
            .mapToObj(n -> "Consider the path on " + n + " vertices. Its edges join consecutive pairs.")
            .collect(Collectors.joining("\n"));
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
                {"format":1,"name":"math_research_public","common":[],"steps":{"1":["opening.md"]}}
                """);
        Files.writeString(rules.resolve("opening.md"), "Check the path endpoints.");
        var advisor = SyntheticAdvisor.open(home, profile, (owner, browser) -> {});
        room = new ResearchSession(home, profile, false, advisor);
        room.accounts.refresh.close();
        book = room.notebook;
        var card = book.topics().add("Paths", "How many edges does a path have?");
        id = book.startReviewed(card, "stable", 10, Notebook.Harness.DIRECT).id();
    }

    @AfterEach void close() {
        if (room != null) room.close();
    }

    private void keep(String title, String body) throws Exception {
        keep(title, body, StepReport.Meaning.INCOMPLETE);
    }

    private void keep(String title, String body, StepReport.Meaning meaning) throws Exception {
        var revision = Stage.revisionOf(book, id);
        var rules = book.rules().snapshot(1, RuleLoader.Role.COORDINATOR);
        var run = book.run(id).orElseThrow().dispatch(revision, rules.digest());
        book.saveRun(id, run);
        var context = new Stage.Context(book, home, profile, run, book.store().open(id).versions().size(), 70, revision);
        var data = JSON.createObjectNode().put("body", body);
        if (title != null) data.put("title", title);
        var now = Instant.now();
        var answer = new Stage.Answer(data, UUID.randomUUID().toString(), true, now, now, false,
                meaning, List.of("https://example.invalid/paths"));
        var result = new OpeningStage().apply(context, answer, null);
        var quote = meaning == StepReport.Meaning.COMPLETE ? "已写完初稿。" : "尚未完成。";
        var report = new StepReport(result.revision(), quote, answer.meaning(), quote,
                result.gaps(), result.receipts(), result.gaps().size());
        book.saveRun(id, run.finish(run.pending().id(), report));
    }

    private void press(String name) {
        assertTrue(room.execute("press", JSON.createObjectNode().put("id", name)).path("ok").asBoolean(), name);
    }

    private JsonNode button(String name) {
        return room.state().path("controls").valueStream().filter(c -> name.equals(c.path("id").asText()))
                .findFirst().orElse(null);
    }

    private void records(String paper) {
        press("library");
        int index = IntStream.range(0, room.papers.size()).filter(i -> paper.equals(room.papers.get(i).id()))
                .findFirst().orElseThrow();
        press("book_" + index);
        press("research_record");
        assertEquals(paper, room.paper.id());
    }

    private void view() throws InterruptedException {
        var control = button("opening_draft");
        assertNotNull(control);
        assertTrue(control.path("nativeOnly").asBoolean());
        assertThrows(IllegalArgumentException.class, () -> press("opening_draft"));
        var point = JSON.createObjectNode().put("x", control.path("x").asInt()).put("y", control.path("y").asInt());
        assertThrows(IllegalArgumentException.class, () -> room.execute("ui_click", point));
        assertTrue(room.input("ui_click", point).path("ok").asBoolean(), () -> room.message);
        while (!room.progress.isEmpty()) {
            room.tick();
            Thread.sleep(5);
        }
        assertEquals(ResearchSession.Screen.REPORT, room.screen, room.message);
        assertEquals(StudioOpeningDraft.TITLE, room.reportTitle);
    }

    @Test void latestTextIsPrivatePagedAndDoesNotCreateAnEdition() throws Exception {
        keep("Old conjecture", "We first compare the two terminal vertices of a finite path.");
        keep(TITLE, BODY);
        records(id);
        var prior = room.run;
        view();
        assertTrue(room.report.contains("第 2 轮"));
        assertTrue(room.report.contains("未计入正式版本"));
        assertTrue(room.report.contains(TITLE));
        assertTrue(room.report.contains(BODY));
        assertFalse(room.report.contains("Old conjecture"));
        assertNull(button("review_draft"));
        assertNull(button("excerpt"));
        assertFalse(room.state().toString().contains(TITLE));
        room.nativeCapture(() -> fail("A private draft must not reach a screenshot"));
        assertTrue(room.screenshot().length > 0);
        press("report_next");
        assertEquals(1, room.reportPage);
        press("report_prev");
        press("report_close");
        assertEquals(ResearchSession.Screen.RESEARCH, room.screen);
        assertTrue(room.report.isEmpty());
        assertFalse(StudioOpeningDraft.TITLE.equals(room.reportTitle));
        assertEquals(prior, book.run(id).orElseThrow());
        assertTrue(book.store().open(id).versions().isEmpty());
        assertTrue(book.draft(id).isEmpty());
        var other = book.start(book.topics().add("Trees", "How many leaves are there?").id(), "stable").id();
        records(other);
        assertNull(button("opening_draft"));
    }

    @Test void distinguishesARejectedProposalFromAnUnfinishedOne() throws Exception {
        keep(TITLE, BODY, StepReport.Meaning.COMPLETE); // no prior-work comparison
        records(id);
        view();
        assertTrue(room.report.contains("本机核验未通过"));
        assertFalse(room.report.contains("记录摘要"));
        assertTrue(room.report.contains(BODY));
        assertTrue(book.store().open(id).versions().isEmpty());
        assertEquals(1, book.run(id).orElseThrow().step());
    }

    @Test void untitledTextNeverReplacesTheCurrentManuscriptOrEntersTheNextApproval() throws Exception {
        var original = book.saveDraft(id, "Paths", "Every path is connected.");
        keep(null, BODY);
        records(id);
        view();
        assertTrue(room.report.contains(BODY));
        assertFalse(room.report.contains("null"));
        press("report_close");
        assertEquals(original, book.store().open(id));
        var owner = room.advisor.addAccount("合成账号");
        room.advisor.login(owner);
        assertTrue(room.advisor.followPriority());
        room.advisor.seedModels(room.advisor.profiles().getFirst(),
                List.of(new Model("gpt-6-astra", "Test", List.of("xhigh"))));
        try (var channel = new StudioChannel(room, id, profile, 70, 1)) {
            String preview = room.authorizationText(room.run, 70, channel);
            assertTrue(preview.contains("Every path is connected."));
            assertFalse(preview.contains("Its edges join consecutive pairs."));
        }
    }

    @Test void aChangedRecordWithholdsTheEarlierTextUntilThePaperIsReopened() throws Exception {
        keep(TITLE, BODY);
        records(id);
        book.saveRun(id, room.run.pause());
        view();
        assertTrue(room.report.contains("重新打开"));
        assertFalse(room.report.contains(TITLE));
        assertFalse(room.report.contains(BODY));
    }
}
