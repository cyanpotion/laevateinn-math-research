package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.budget.BudgetLog;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Outcome;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Usage;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Status;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static com.xenoamess.cyan_potion.laevateinn.SinglePaperSteeringJourneyTest.click;
import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.glfw.GLFW.GLFW_KEY_END;

final class StudioPauseToolContinuationTest {
    private record Post(UUID id, JsonNode input) { }

    private final List<Post> posts = new CopyOnWriteArrayList<>();
    private final CountDownLatch received = new CountDownLatch(1);
    private final CountDownLatch paused = new CountDownLatch(1);

    private void respond(HttpExchange exchange) throws IOException {
        try (exchange) {
            var id = UUID.fromString(exchange.getRequestHeaders().getFirst("X-Client-Request-Id"));
            var input = JSON.readTree(exchange.getRequestBody()).required("input");
            posts.add(new Post(id, input));
            received.countDown();
            try {
                if (!paused.await(20, TimeUnit.SECONDS)) throw new IOException("No desk pause");
            } catch (InterruptedException cancelled) {
                Thread.currentThread().interrupt();
                throw new IOException(cancelled);
            }
            int n = posts.size();
            var event = JSON.createObjectNode().put("type", "response.completed").put("sequence_number", 0);
            var response = event.putObject("response").put("id", "resp_" + n).put("status", "completed");
            response.putObject("usage").put("input_tokens", 11).put("output_tokens", 5);
            var output = response.putArray("output");
            if (input.valueStream().noneMatch(i -> "function_call_output".equals(i.path("type").asText()))) {
                output.addObject().put("type", "function_call").put("namespace", "research_tools")
                        .put("name", "list_files").put("status", "completed").put("id", "fc_" + n)
                        .put("call_id", "call_" + n).put("arguments", "{\"offset\":null}");
            } else {
                output.addObject().put("type", "web_search_call").put("status", "completed")
                        .putObject("action").put("type", "search").putArray("sources")
                        .addObject().put("type", "url").put("url", "https://math.example.test/tree");
                output.addObject().put("type", "message").put("role", "assistant").put("status", "completed")
                        .putArray("content").addObject().put("type", "output_text").put("text", """
                                {"status":"BLOCKED","summary":"缺少原文。","quote":"缺少原文。","gaps":["核对原文"],"data":{}}
                                """);
            }
            byte[] body = ("data: " + event + "\n\n").getBytes(UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
        }
    }

    private static void settle(ResearchSession room) throws Exception {
        // The scheduler can finish before the desktop has applied the last checkpoint.
        while (true) {
            room.tick();
            if (!room.automating() && room.run.pending() == null) break;
            Thread.sleep(5);
        }
        assertEquals(room.run, room.notebook.run(room.paper.id()).orElseThrow());
    }

    @Test @Timeout(60)
    void pauseBeforeTheToolReplySettlesOnlyTheSentPostAndRequiresFreshConsent(@TempDir Path home) throws Exception {
        var profile = home.resolve("profile");
        new StudioExecution(profile).save(StudioExecution.Feature.RESEARCH, StudioExecution.Mode.DIRECT);
        var rules = Files.createDirectory(home.resolve("math_research_public"));
        Files.writeString(rules.resolve("opening.md"), "Check the tree draft.");
        Files.writeString(rules.resolve("rules.json"), """
                {"format":1,"name":"math_research_public","common":[],"steps":{"1":["opening.md"]}}
                """);
        var book = new Notebook(home, profile);
        var card = book.topics().add("Trees", "Count the edges.");
        var id = book.startReviewed(card, "stable", ResearchRun.UNLIMITED, Notebook.Harness.DIRECT).id();
        book.saveDraft(id, "Trees", "A singleton tree has no edges.");

        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/responses", this::respond);
        server.start();
        try (var advisor = SyntheticAdvisor.open(home, profile, server.getAddress().getPort());
             var room = new ResearchSession(home, profile, false, advisor)) {
            room.accounts.refresh.close();
            room.nativeEditor();
            advisor.login(advisor.addAccount("合成账号"));
            assertTrue(advisor.followPriority());
            advisor.seedModels(advisor.profiles().getFirst(), List.of(new Model("gpt-6-astra", "Test", List.of("xhigh"))));
            click(room, "library");
            click(room, "book_0");
            click(room, "auto_start");
            click(room, "approval_confirm");
            try {
                assertTrue(received.await(15, TimeUnit.SECONDS), () -> room.message);
                room.tick();
                assertEquals(Status.PENDING, room.run.status());
                click(room, "pause");
                assertEquals(Status.PAUSED, book.run(id).orElseThrow().status());
            } finally {
                paused.countDown();
            }
            settle(room);
            assertEquals(1, posts.size(), () -> "Unexpected POST after pause: "
                    + posts.getLast().input().valueStream().map(i -> i.path("type").asText()).toList());
            var original = posts.getFirst().id();
            var rows = BudgetLog.load(profile).receipts();
            assertEquals(1, rows.size());
            assertEquals(original.toString(), rows.getFirst().request().requestId());
            assertEquals("coordinator", rows.getFirst().request().role());
            assertEquals(new Usage(Outcome.COMPLETED, 11, 5), rows.getFirst().usage());
            assertEquals("resp_1", BudgetLog.response(profile, original).orElseThrow().responseId());
            assertEquals(Status.PAUSED, room.run.status());
            assertEquals(1, room.run.used());
            assertEquals(ResearchRun.Action.INTERRUPT, room.run.history().getLast().action());

            click(room, "resume");
            assertEquals(Status.BLOCKED, room.run.status());
            click(room, "manual_review");
            assertTrue(room.formOpen());
            room.render();
            room.chatKey(GLFW_KEY_END, 0);
            room.chatText("已解除");
            click(room, "form_confirm");
            assertEquals(Status.READY, room.run.status());
            assertFalse(room.automating());
            click(room, "auto_start");
            assertEquals(1, posts.size());
            click(room, "approval_confirm");
            settle(room);
            assertEquals(3, posts.size());
            assertNotEquals(original, posts.get(1).id());
            assertEquals(posts.stream().map(post -> post.id().toString()).toList(),
                    BudgetLog.load(profile).receipts().stream().map(row -> row.request().requestId()).toList());
            var output = posts.getLast().input().valueStream()
                    .filter(i -> "function_call_output".equals(i.path("type").asText())).findFirst().orElseThrow();
            assertEquals("call_2", output.path("call_id").asText());
            assertTrue(output.path("output").asText().contains("request.txt"));
            assertEquals(Status.BLOCKED, room.run.status());
            assertEquals(2, room.run.used());
        } finally {
            server.stop(0);
        }
    }
}
