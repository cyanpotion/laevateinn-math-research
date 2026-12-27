package com.xenoamess.cyan_potion.laevateinn.researchagent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot;
import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage;
import com.xenoamess.cyan_potion.laevateinn.autopilot.StageReply;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexRoundProbeTest;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity;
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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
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

    private static RuleLoader discussionRules(Path home) throws IOException {
        Path rules = Files.createDirectory(home.resolve("math_research_public"));
        Files.writeString(rules.resolve("rules.json"), """
                {"format":1,"name":"math_research_public","common":["common.md"],"steps":{"1":["paper.md"]}}
                """);
        Files.writeString(rules.resolve("common.md"), "Read only the provided synthetic material.");
        Files.writeString(rules.resolve("paper.md"), "Draft a proposal.");
        return new RuleLoader(rules);
    }

    private static void reject(HttpExchange exchange, boolean sharing) throws IOException {
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        if (!sharing) {
            exchange.getResponseHeaders().set("x-codex-primary-used-percent", "37");
            exchange.getResponseHeaders().set("x-codex-primary-window-minutes", "300");
        }
        // Version 0.180.0 strips the sharing error code and emits only responseTooManyFailedAttempts (429).
        String error = sharing ? """
                {"error":{"code":"subscription_sharing_usage_limit_exceeded","type":"invalid_request_error","message":"synthetic"}}
                """ : """
                {"error":{"type":"usage_limit_reached","message":"synthetic","resets_at":4102444800}}
                """;
        byte[] body = error.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(429, body.length);
        exchange.getResponseBody().write(body);
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void quotaErrorStillStopsTheRequestWhenTheReportedWindowHasCapacity(boolean discussion, @TempDir Path home)
            throws Exception {
        initialRejection(discussion, home, false);
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void sharingErrorReducedToHttp429DoesNotPauseTheAccount(boolean discussion, @TempDir Path home)
            throws Exception {
        initialRejection(discussion, home, true);
    }

    private static void initialRejection(boolean discussion, Path home, boolean sharing) throws Exception {
        var notices = new ArrayList<String>();
        var requests = new ConcurrentLinkedQueue<JsonNode>();
        CodexRoundProbeTest.runLocal(home.resolve("native"), exchange -> {
            try (exchange) {
                requests.add(new ObjectMapper().readTree(exchange.getRequestBody()));
                reject(exchange, sharing);
            }
        }, server -> {
            try (var agent = new ResearchAgent(home.resolve("runs"), UUID.randomUUID(), discussionRules(home),
                    "gpt-5.4", "high", ignored -> new ResearchSession.Native(server,
                    () -> notices.add("stop"), () -> true), ignored -> {})) {
                agent.observeWindows(meter -> notices.add(meter.summary(meter.observedAt()).orElseThrow()));
                var timeout = Duration.ofSeconds(20);
                var failure = assertThrows(ResearchAgent.RoundFailure.class, () -> {
                    if (discussion) agent.run(1, "One request.", timeout, ignored -> fail());
                    else agent.executeMeteredRound(new Message("Synthetic test.", "One request."), timeout,
                            ignored -> fail());
                });
                assertEquals(!sharing, failure.usageLimited());
                assertEquals(sharing, failure.rateLimited());
                assertFalse(failure.getMessage().contains("synthetic"));
                assertEquals(ResearchAgent.Delivery.REJECTED, failure.delivery());
                assertEquals(sharing ? List.of() : List.of("Codex 5小时余约63%", "stop"), notices);
            }
        });
        assertEquals(1, requests.size());
        var request = requests.remove();
        assertFalse(request.hasNonNull("previous_response_id"));
        assertFalse(request.hasNonNull("conversation"));
        assertFalse(request.toString().contains(home.getFileName().toString()));
        assertTrue(request.path("input").toString().contains("One request."));
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void quotaAfterSteerCannotEraseAnAcceptedDiscussion(boolean sharing, @TempDir Path home) throws Exception {
        var requests = new LinkedBlockingQueue<HttpExchange>();
        var previews = new LinkedBlockingQueue<String>();
        var stops = new AtomicInteger();
        CodexRoundProbeTest.runLocal(home.resolve("native"), requests::add, server -> {
            try (var agent = new ResearchAgent(home.resolve("runs"), UUID.randomUUID(), discussionRules(home),
                    "gpt-5.4", "high", ignored -> new ResearchSession.Native(server,
                    stops::incrementAndGet, () -> true), ignored -> {})) {
                var reply = new FutureTask<>(() -> assertThrows(ResearchAgent.RoundFailure.class,
                        () -> agent.run(1, "Discuss a singleton.", Duration.ofSeconds(30), previews::add)));
                Thread.startVirtualThread(reply);
                try (var first = requests.poll(10, TimeUnit.SECONDS)) {
                    assertNotNull(first);
                    first.getRequestBody().readAllBytes();
                    CodexRoundProbeTest.stream(first, streamWithoutCompletion());
                    assertNotNull(previews.poll(10, TimeUnit.SECONDS));
                    agent.steer("Check the boundary case.");
                    try (var next = requests.poll(10, TimeUnit.SECONDS)) {
                        assertNotNull(next);
                        next.getRequestBody().readAllBytes();
                        reject(next, sharing);
                    }
                    var failure = reply.get(10, TimeUnit.SECONDS);
                    assertEquals(!sharing, failure.usageLimited());
                    assertEquals(sharing, failure.rateLimited());
                    assertEquals(ResearchAgent.Delivery.ACCEPTED, failure.delivery());
                    assertEquals(sharing ? 0 : 1, stops.get());
                    assertTrue(requests.isEmpty());
                }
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
        var inputs = new ConcurrentLinkedQueue<JsonNode>();
        var json = new ObjectMapper();
        var discarded = new ArrayList<String>();
        var preview = new StringBuilder();
        // The desktop clears provisional text when the native server retries within one turn.
        var display = new ResponseActivity() {
            @Override public void activity(Phase phase) {
                if (phase == Phase.RETRYING) {
                    discarded.add(preview.toString());
                    preview.setLength(0);
                }
            }

            @Override public void accept(String text) { preview.append(text); }
        };
        CodexRoundProbeTest.runLocal(home.resolve("native"), exchange -> {
            try (exchange) {
                inputs.add(json.readTree(exchange.getRequestBody()).path("input"));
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
                        return agent.executeMeteredRound(message, Duration.ofSeconds(45), display).text();
                    } catch (ResearchAgent.RoundFailure failure) {
                        assertEquals(ResearchAgent.Delivery.ACCEPTED, failure.delivery());
                        assertFalse(failure.usageLimited());
                        assertEquals(-1, failure.inputTokens());
                        assertEquals(-1, failure.outputTokens());
                        throw new ResearchPilot.Unavailable(ResearchPilot.Delivery.valueOf(failure.delivery().name()));
                    }
                }
            };
            ResearchRun stopped;
            try (var pilot = new ResearchPilot(notebook, home, profile, 1, Map.of(4, stage), ignored -> {})) {
                stopped = pilot.start(ready, 70, revision, channel).toCompletableFuture().get(60, TimeUnit.SECONDS);
            }
            // Codex 0.180.0 makes five stream retries. Each must discard exactly one preview.
            assertEquals(Collections.nCopies(5, PROPOSAL), discarded);
            assertEquals(PROPOSAL, preview.toString());
            int nativePosts = inputs.size();
            assertEquals(1 + discarded.size(), nativePosts);
            assertEquals(Status.BLOCKED, stopped.status());
            assertEquals(1, stopped.used());
            assertEquals(1, stopped.total());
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
                assertEquals(1, retry.total());
                assertEquals(retry, restored.run(id).orElseThrow());
            }
            assertEquals(1, dispatches.get());
            assertEquals(nativePosts, inputs.size());
            // Each native retry extends the existing input with just the completed assistant item.
            var previous = inputs.remove();
            for (var input : inputs) {
                assertEquals(previous.size() + 1, input.size());
                for (int i = 0; i < previous.size(); i++) assertEquals(previous.get(i), input.get(i));
                var appended = input.get(previous.size());
                assertEquals("assistant", appended.path("role").textValue());
                assertEquals(PROPOSAL, appended.at("/content/0/text").textValue());
                previous = input;
            }
        });
    }
}
