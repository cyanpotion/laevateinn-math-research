package com.xenoamess.cyan_potion.laevateinn.researchagent;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot;
import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage;
import com.xenoamess.cyan_potion.laevateinn.autopilot.StageReply;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexRoundProbeTest;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleHistory;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Action;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Status;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** A complete-looking proposal at EOF is still an interrupted request until the service confirms it. */
@EnabledIfSystemProperty(named = "laevateinn.codex.executable", matches = ".+")
class ResearchStreamFailureProbeTest {
    private static final String PROPOSAL = """
            {"status":"COMPLETE","summary":"单节点边界核查已全部通过。","quote":"单节点边界核查已全部通过。","gaps":[],"data":{}}
            """.strip();

    private static String streamWithoutCompletion() throws IOException {
        // A valid stage reply and a completed message, but no response.completed or usage receipt.
        assertEquals(StepReport.Meaning.COMPLETE, StageReply.parse(PROPOSAL).meaning());
        return """
                data: {"type":"response.created","response":{"id":"resp_test","status":"in_progress"}}

                data: {"type":"response.output_item.added","output_index":0,"item":{"type":"message","id":"msg_test","role":"assistant","phase":"final_answer","content":[]}}

                data: {"type":"response.output_text.delta","item_id":"msg_test","output_index":0,"content_index":0,"delta":%1$s}

                data: {"type":"response.output_item.done","output_index":0,"item":{"type":"message","id":"msg_test","role":"assistant","phase":"final_answer","content":[{"type":"output_text","text":%1$s}]}}

                """.formatted(new ObjectMapper().writeValueAsString(PROPOSAL));
    }

    @Test void quotaErrorStillStopsTheRequestWhenTheReportedWindowHasCapacity(@TempDir Path home)
            throws Exception {
        var notices = new ArrayList<String>();
        CodexRoundProbeTest.runLocal(home.resolve("native"), exchange -> {
            try (exchange) {
                exchange.getRequestBody().readAllBytes();
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.getResponseHeaders().set("x-codex-primary-used-percent", "37");
                exchange.getResponseHeaders().set("x-codex-primary-window-minutes", "300");
                byte[] body = """
                        {"error":{"type":"usage_limit_reached","message":"synthetic","resets_at":4102444800}}
                        """.getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(429, body.length);
                exchange.getResponseBody().write(body);
            }
        }, server -> {
            try (var agent = new ResearchAgent(home.resolve("runs"), UUID.randomUUID(), new RuleLoader(home),
                    "gpt-5.4", "high", ignored -> new ResearchSession.Native(server,
                    () -> notices.add("stop"), () -> true), ignored -> {})) {
                agent.observeWindows(meter -> notices.add(meter.summary(meter.observedAt()).orElseThrow()));
                var failure = assertThrows(ResearchAgent.RoundFailure.class, () -> agent.executeRound(
                        new Message("Synthetic test.", "One request."), Duration.ofSeconds(20), ignored -> fail()));
                assertTrue(failure.usageLimited());
                assertEquals(ResearchAgent.Delivery.REJECTED, failure.delivery());
                assertEquals(List.of("Codex 5小时余约63%", "stop"), notices);
            }
        });
    }

    @Test void droppedStreamAfterFinalItemStopsThePaperWithoutSavingAPassOrReplaying(@TempDir Path home)
            throws Exception {
        Path rules = Files.createDirectory(home.resolve("math_research_public"));
        Files.writeString(rules.resolve("rules.json"), """
                {"format":1,"name":"math_research_public","common":["common.md"],"steps":{"4":["proof.md"]}}
                """);
        Files.writeString(rules.resolve("common.md"), "Read only the provided synthetic material.");
        Files.writeString(rules.resolve("proof.md"), "Verify the boundary case.");
        Path profile = home.resolve("profile");
        var notebook = new Notebook(home, profile);
        String id = notebook.start(notebook.topics().add("Trees", "Count the edges of a tree.").id(), "").id();
        notebook.saveDraft(id, 0, "Trees", "A singleton tree has no edges.");
        var draft = notebook.draft(id);
        String revision = Stage.revisionOf(notebook, id);
        var ready = notebook.saveRun(id, ResearchRun.start(id, 4).instruct("initial", "Check the base case."));
        var stage = new Stage() {
            @Override public String format(boolean independent) { return "Supply the proof data."; }
            @Override public Evidence apply(Context context, Answer answer, Answer blind) {
                return fail("A failed stream must never reach the evidence writer.");
            }
        };
        String truncated = streamWithoutCompletion();
        var dispatches = new AtomicInteger();
        var posts = new AtomicInteger();
        var preview = new StringBuilder();
        CodexRoundProbeTest.runLocal(home.resolve("native"), exchange -> {
            try (exchange) {
                posts.incrementAndGet();
                exchange.getRequestBody().readAllBytes();
                CodexRoundProbeTest.stream(exchange, truncated);
            }
        }, server -> {
            var channel = new ResearchPilot.Channel() {
                @Override public boolean valid() { return true; }
                @Override public String send(UUID request, Message message, boolean search, boolean blind, int step)
                        throws IOException, InterruptedException {
                    assertEquals(1, dispatches.incrementAndGet());
                    assertEquals(Status.PENDING, notebook.run(id).orElseThrow().status());
                    assertEquals(4, step);
                    assertFalse(search || blind);
                    try (var agent = new ResearchAgent(profile.resolve("runs"), request, new RuleLoader(rules),
                            "gpt-5.4", "high", ignored -> new ResearchSession.Native(server,
                            () -> fail("A dropped stream cannot establish a usage limit."), () -> true), ignored -> {})) {
                        return agent.executeMeteredRound(message, Duration.ofSeconds(20), preview::append).text();
                    } catch (ResearchAgent.RoundFailure failure) {
                        assertEquals(ResearchAgent.Delivery.ACCEPTED, failure.delivery());
                        assertFalse(failure.usageLimited());
                        throw new ResearchPilot.Unavailable(ResearchPilot.Delivery.valueOf(failure.delivery().name()));
                    }
                }
            };
            ResearchRun stopped;
            try (var pilot = new ResearchPilot(notebook, home, profile, 1, Map.of(4, stage), ignored -> {})) {
                stopped = pilot.start(ready, 70, revision, channel).toCompletableFuture().get(30, TimeUnit.SECONDS);
            }
            assertEquals(PROPOSAL, preview.toString());
            assertEquals(Status.BLOCKED, stopped.status());
            assertEquals(1, stopped.used());
            assertNull(stopped.pending());
            assertEquals(List.of(Action.INSTRUCT, Action.DISPATCH, Action.INTERRUPT),
                    stopped.history().stream().map(ResearchRun.Event::action).toList());
            var reservation = stopped.history().get(1).attempt();
            assertEquals(reservation, stopped.history().getLast().attempt());
            assertTrue(RuleHistory.sources(profile, 4, reservation.rulesVersion()).isEmpty());
            assertTrue(stopped.history().stream().allMatch(event -> event.report() == null));
            assertFalse(stopped.toString().contains("单节点边界核查已全部通过"));
            var restored = new Notebook(home, profile);
            assertEquals(stopped, restored.run(id).orElseThrow());
            assertEquals(draft, restored.draft(id));
            assertEquals(revision, Stage.revisionOf(restored, id));
            try (var pilot = new ResearchPilot(restored, home, profile, 1, Map.of(4, stage), ignored -> {})) {
                assertThrows(IOException.class, () -> pilot.start(stopped, 70, revision, channel));
                var retry = pilot.change(id, ResearchRun::recover);
                assertEquals(Status.READY, retry.status());
                assertEquals(4, retry.step());
                assertEquals(1, retry.used());
                assertEquals(retry, restored.run(id).orElseThrow());
            }
            assertEquals(1, dispatches.get());
            assertEquals(1, posts.get());
        });
    }
}
