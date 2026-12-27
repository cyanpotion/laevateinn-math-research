package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.budget.BudgetLog;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Outcome;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Status;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/** The real queue, paper checkpoint and per-paper confirmation on two synthetic loopback registrations. */
@Timeout(180)
class StudioPaperAccountJourneyTest {
    private static final String FIRST = "How many leaves can a binary tree of height seven have?";
    private static final String SECOND = "Which polygons tile the plane by translations?";
    private record Prompt(String title, String text, Consumer<String> submit) {
        void approve() { submit.accept(text); }
    }
    private record Call(String authorization, JsonNode body) {}
    private final ArrayDeque<Prompt> prompts = new ArrayDeque<>();
    private final List<Call> calls = new CopyOnWriteArrayList<>();

    private void serve(HttpExchange exchange) throws IOException {
        try (exchange) {
            int status = 200;
            String body;
            if (exchange.getRequestURI().getPath().equals("/v1/models")) {
                body = """
                        {"models":[{"slug":"gpt-6-astra","display_name":"Test","visibility":"list",
                        "supported_reasoning_levels":["xhigh"]}]}
                        """;
            } else {
                calls.add(new Call(exchange.getRequestHeaders().getFirst("Authorization"),
                        JSON.readTree(exchange.getRequestBody())));
                if (calls.size() == 1) {
                    status = 429;
                    body = """
                            {"error":{"code":"subscription_sharing_usage_limit_exceeded","message":"A_ONLY"}}
                            """;
                } else {
                    var event = JSON.createObjectNode().put("type", "response.completed");
                    var output = event.putObject("response").put("status", "completed").putArray("output");
                    output.addObject().put("type", "web_search_call").put("status", "completed")
                            .putObject("action").put("type", "search").putArray("sources")
                            .addObject().put("type", "url").put("url", "https://math.example.test/reference");
                    output.addObject().put("type", "message").put("role", "assistant").put("status", "completed")
                            .putArray("content").addObject().put("type", "output_text").put("text", """
                                    {"status":"INCOMPLETE","summary":"尚未核对原始定理。","quote":"尚未核对原始定理。",
                                    "gaps":["需要核对原文"],"data":{}}
                                    """);
                    body = "data: " + event + "\n\n";
                }
            }
            byte[] bytes = body.getBytes(UTF_8);
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }

    private static void click(ResearchSession room, String id) {
        var control = room.state().path("controls").valueStream().filter(c -> id.equals(c.path("id").textValue()))
                .findFirst().orElseThrow(() -> new AssertionError(id + " on " + room.screen + " " + room.message));
        var point = JSON.createObjectNode().put("x", control.path("x").intValue()).put("y", control.path("y").intValue());
        assertTrue(room.input("ui_click", point).path("ok").asBoolean(), id);
    }

    private static void settle(ResearchSession room) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
        do {
            room.tick();
            if (!room.researchInProgress() && room.progress.isEmpty()) {
                room.tick();
                return;
            }
            Thread.sleep(15);
        } while (System.nanoTime() < deadline);
        fail(room.message);
    }

    @Test void aRejectedOpeningStaysPutUntilThePlayerConfirmsTheNewOwner(@TempDir Path home) throws Exception {
        var profile = home.resolve("profile");
        StudioSchedule.INITIAL.save(profile, new StudioSchedule(1, 1).template());
        var root = Files.createDirectory(home.resolve("math_research_public"));
        Files.writeString(root.resolve("rules.json"), """
                {"format":1,"name":"math_research_public","common":[],"steps":{"1":["opening.md"]}}
                """);
        Files.writeString(root.resolve("opening.md"), "Check the opening conditions.");
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/models", this::serve);
        server.createContext("/v1/responses", this::serve);
        server.start();
        try (var advisor = SyntheticAdvisor.open(home, profile, server.getAddress().getPort());
             var room = new ResearchSession(home, profile, true, advisor)) {
            room.editor = (title, text, submit) -> prompts.add(new Prompt(title, text, submit));
            var a = advisor.addAccount("甲");
            var b = advisor.addAccount("乙");
            advisor.login(a);
            advisor.login(b);
            advisor.selectAccount(a);
            click(room, "pool");
            room.execute("add_topic", JSON.createObjectNode().put("title", "Tree leaves").put("question", FIRST));
            click(room, "queue_add");
            room.execute("add_topic", JSON.createObjectNode().put("title", "Polygon tilings").put("question", SECOND));
            click(room, "queue_open");
            click(room, "queue_add_all");
            click(room, "queue_start");
            prompts.remove().approve();
            settle(room);
            assertEquals(1, calls.size());
            assertEquals("Bearer synthetic-" + a, calls.getFirst().authorization());
            assertTrue(advisor.usageLimited());
            assertEquals(a, advisor.selectedAccount().orElseThrow());
            var papers = room.notebook.store().list();
            assertEquals(1, papers.size(), "The waiting paper cannot move to the next registration");
            String paper = papers.getFirst().id();
            var blocked = room.notebook.run(paper).orElseThrow();
            assertEquals(Status.BLOCKED, blocked.status());
            assertEquals(0, blocked.used());
            var associations = profile.resolve("send-accounts.json");
            byte[] original = Files.readAllBytes(associations);

            click(room, "settings");
            click(room, "accounts");
            click(room, "account_select_1");
            settle(room);
            assertEquals(b, advisor.selectedAccount().orElseThrow());
            assertTrue(advisor.profiles().getFirst().usageLimited());
            click(room, "pool");
            click(room, "queue_open");
            click(room, "queue_start");
            assertTrue(room.message.contains("逐篇复核") && room.message.contains("写论文"), room.message);
            assertTrue(prompts.isEmpty());
            click(room, "queue_paper_0");
            click(room, "research_record");
            click(room, "manual_review");
            var decision = prompts.remove();
            decision.submit().accept(decision.text().replaceFirst("选择=", "选择=已解除"));
            assertEquals(Status.READY, room.run.status());
            assertEquals(1, calls.size());
            click(room, "auto_start");
            var preview = prompts.remove();
            assertTrue(preview.title().contains("乙"));
            assertTrue(preview.text().contains(FIRST));
            assertFalse(preview.text().contains(SECOND));
            preview.approve();
            var cancelled = prompts.remove();
            assertTrue(cancelled.title().contains("新账号"));
            cancelled.submit().accept(cancelled.text() + "取消");
            settle(room);
            assertArrayEquals(original, Files.readAllBytes(associations));
            assertEquals(1, calls.size());

            click(room, "auto_start");
            prompts.remove().approve();
            var confirmation = prompts.remove();
            assertTrue(confirmation.text().contains("乙"));
            assertEquals(1, calls.size());
            confirmation.approve();
            settle(room);
            assertEquals(2, calls.size());
            assertEquals("Bearer synthetic-" + b, calls.getLast().authorization());
            var sent = calls.getLast().body();
            assertTrue(sent.at("/input/0/content").asText().contains(FIRST));
            assertFalse(sent.has("previous_response_id") || sent.has("thread_id") || sent.has("conversation"));
            for (String withheld : List.of(a.toString(), "A_ONLY", SECOND)) assertFalse(sent.toString().contains(withheld));
            assertTrue(advisor.profiles().getFirst().usageLimited());
            assertEquals(Status.LIMIT, room.notebook.run(paper).orElseThrow().status());
            var updated = JSON.readTree(associations.toFile());
            assertEquals(b.toString(), updated.path(paper).textValue());
            assertEquals(1, updated.valueStream().filter(id -> a.toString().equals(id.textValue())).count());
            var receipts = BudgetLog.load(profile).receipts();
            assertEquals(2, receipts.size());
            assertEquals(a, receipts.getFirst().request().owner().registration());
            assertEquals(Outcome.REJECTED, receipts.getFirst().usage().outcome());
            assertEquals(b, receipts.getLast().request().owner().registration());
            assertEquals(Outcome.COMPLETED, receipts.getLast().usage().outcome());
            assertNotEquals(receipts.getFirst().request().requestId(), receipts.getLast().request().requestId());
        } finally {
            server.stop(0);
        }
    }
}
