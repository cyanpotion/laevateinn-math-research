package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot;
import com.xenoamess.cyan_potion.laevateinn.budget.BudgetLog;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Outcome;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Receipt;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Usage;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/** Correlate each step-two search with its durable reservation before the response is released. */
@Timeout(45)
final class StudioDirectTraceTest {
    private static final JsonMapper JSON = new JsonMapper();
    private static final String PAGE = "https://example.invalid/journal";
    private static final String INSTRUCTIONS = "SYNTHETIC_PRIVATE_INSTRUCTIONS";
    private static final String MANUSCRIPT = "SYNTHETIC_PRIVATE_MANUSCRIPT";
    private static final String ANSWER = "SYNTHETIC_PRIVATE_REPLY " + PAGE;
    private record Post(List<String> ids, String body, List<Receipt> reserved) {}

    private static byte[] completion(int turn) {
        var event = JSON.createObjectNode().put("type", "response.completed");
        var response = event.putObject("response").put("status", "completed");
        response.putObject("usage").put("input_tokens", 10 + turn).put("output_tokens", turn);
        var output = response.putArray("output");
        var sources = output.addObject().put("type", "web_search_call").put("status", "completed")
                .putObject("action").put("type", "search").putArray("sources");
        if (turn == 1) sources.addObject().put("type", "url").put("url", PAGE);
        output.addObject().put("type", "message").put("role", "assistant").put("status", "completed")
                .putArray("content").addObject().put("type", "output_text").put("text", ANSWER);
        return ("data: " + event + "\n\n").getBytes(UTF_8);
    }

    @Test void aSourcedAndAWithheldSurveyKeepTheirOwnBudgetIdsAndUsage(@TempDir Path home) throws Exception {
        var profile = home.resolve("profile");
        new StudioExecution(profile).save(StudioExecution.Feature.RESEARCH, StudioExecution.Mode.DIRECT);
        var posts = new CopyOnWriteArrayList<Post>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/responses", exchange -> {
            try (exchange) {
                var ids = exchange.getRequestHeaders().getOrDefault("X-Client-Request-Id", List.of());
                var body = new String(exchange.getRequestBody().readAllBytes(), UTF_8);
                posts.add(new Post(List.copyOf(ids), body, BudgetLog.load(profile).receipts()));
                var bytes = completion(posts.size());
                exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        server.start();
        try (var room = new ResearchSession(home, profile, false,
                SyntheticAdvisor.open(home, profile, server.getAddress().getPort()))) {
            room.accounts.refresh.close();
            var owner = room.advisor.addAccount("合成账号");
            room.advisor.login(owner);
            assertTrue(room.advisor.followPriority());
            var model = new Model("chosen", "Test", List.of("high"));
            room.advisor.seedModels(room.advisor.profiles().getFirst(), List.of(model));
            room.advisor.select("chosen", "high");
            var card = room.notebook.topics().add("Trees", "How many leaves can a finite tree have?");
            var paper = room.notebook.startReviewed(card, "", 2, Notebook.Harness.DIRECT).id();
            var requests = List.of(UUID.randomUUID(), UUID.randomUUID());
            var message = new Message(INSTRUCTIONS, MANUSCRIPT);
            try (var channel = new StudioChannel(room, paper, profile, 70, 2)) {
                assertEquals(StudioExecution.Mode.DIRECT, channel.mode());
                var answer = channel.sendObserved(requests.getFirst(), message, true, false, 2);
                assertEquals(ANSWER, answer.text());
                assertEquals(List.of(PAGE), answer.searchSources());
                var withheld = assertThrows(ResearchPilot.Unavailable.class,
                        () -> channel.sendObserved(requests.getLast(), message, true, false, 2));
                assertEquals(ResearchPilot.Delivery.ACCEPTED, withheld.delivery());
                assertEquals(ResearchPilot.Unavailable.Issue.NO_SOURCE, withheld.issue());
                assertFalse(withheld.getMessage().contains(ANSWER));
            }
            assertEquals(2, posts.size());
            var settled = BudgetLog.load(profile).receipts();
            assertEquals(2, settled.size());
            assertEquals(posts.getLast().reserved().getFirst(), settled.getFirst());
            for (int i = 0; i < requests.size(); i++) {
                var post = posts.get(i);
                assertEquals(i + 1, post.reserved().size());
                var ticket = post.reserved().getLast();
                assertEquals(Outcome.UNKNOWN, ticket.usage().outcome());
                assertEquals(BudgetLog.request(owner, paper, 2, false, "chosen", requests.get(i)), ticket.request());
                assertEquals(List.of(ticket.request().requestId()), post.ids());
                assertEquals("required", JSON.readTree(post.body()).path("tool_choice").textValue());
                assertTrue(post.body().contains(INSTRUCTIONS));
                assertTrue(post.body().contains(MANUSCRIPT));
                assertFalse(post.body().contains(owner.toString()));
                for (var request : requests) assertFalse(post.body().contains(request.toString()));
                assertEquals(ticket.request(), settled.get(i).request());
                // Even a withheld proposal retains the service's verified usage.
                assertEquals(new Usage(Outcome.COMPLETED, 11 + i, 1 + i), settled.get(i).usage());
            }
            var bytes = ProfileFiles.read(profile, "research-budget", "requests.bin", 65536).orElseThrow();
            var ledger = new String(bytes, UTF_8);
            for (var secret : List.of(INSTRUCTIONS, MANUSCRIPT, "SYNTHETIC_PRIVATE_REPLY", PAGE)) {
                assertFalse(ledger.contains(secret));
            }
        } finally {
            server.stop(0);
        }
    }
}
