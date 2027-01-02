package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.venues.VenueAutomation;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/** Manual step-two advice through the desktop's direct Responses route and a synthetic local service. */
@Timeout(60)
final class StudioJournalAdviceDirectTest {
    private static final Path PUBLIC = Path.of("math_research_public");
    private static final String POOL = "docs/research/JOURNAL_POOL.md";
    private static final String APPROVED = "Compare journals for a note on finite trees.";
    private static final String ANSWER = "请核对图论短文的投稿要求。https://example.org/trees";
    private enum Evidence { SOURCED, NO_SEARCH, NO_SOURCE }

    @TempDir Path home;

    private static byte[] reply(Evidence evidence) throws IOException {
        var event = JSON.createObjectNode().put("type", "response.completed");
        var output = event.putObject("response").put("id", "resp_test").put("status", "completed").putArray("output");
        if (evidence != Evidence.NO_SEARCH) {
            var action = output.addObject().put("type", "web_search_call").put("status", "completed")
                    .putObject("action").put("type", "search").put("query", "graph theory journals");
            if (evidence == Evidence.SOURCED) {
                action.putArray("sources").addObject().put("type", "url").put("url", "https://example.org/journal-tools");
            }
        }
        // The same model-authored URL appears even when the service supplies no search evidence.
        output.addObject().put("type", "message").put("role", "assistant").put("status", "completed")
                .putArray("content").addObject().put("type", "output_text").put("text", ANSWER);
        return ("data: " + JSON.writeValueAsString(event) + "\n\n").getBytes(UTF_8);
    }

    private static void verifyRequest(JsonNode body) throws IOException {
        assertEquals("chosen", body.path("model").textValue());
        assertEquals("required", body.path("tool_choice").textValue());
        assertEquals(4, body.path("tools").size());
        assertEquals("request_user_input_async", body.at("/tools/2/name").textValue());
        assertEquals("send_message_to_user_async", body.at("/tools/3/name").textValue());
        assertEquals("message_user", body.at("/tools/1/name").textValue());
        assertEquals("web_search", body.at("/tools/0/type").textValue());
        assertEquals("reasoning.encrypted_content", body.at("/include/0").textValue());
        assertEquals("web_search_call.action.sources", body.at("/include/1").textValue());
        assertEquals(APPROVED, body.at("/input/0/content").textValue());
        String instructions = body.path("instructions").asText();
        assertFalse(instructions.contains("本轮不能联网"));
        assertTrue(instructions.contains("必须使用 web_search"));
        assertTrue(instructions.contains("只搜索公开刊名、刊号及政策术语"));
        String pool = Files.readString(PUBLIC.resolve(POOL)).replaceFirst("^\uFEFF", "").replace("\r\n", "\n");
        String header = "\n--- " + POOL + " ---\n";
        assertTrue(instructions.contains(header + pool + "\n"), "Missing journal table or policy evidence");
        assertEquals(instructions.indexOf(header), instructions.lastIndexOf(header));
    }

    @ParameterizedTest @EnumSource(Evidence.class)
    void journalAdviceRequiresACompletedSearchWithServiceSources(Evidence evidence) throws Exception {
        for (String path : new RuleLoader(PUBLIC).snapshot(2, RuleLoader.Role.COORDINATOR).paths()) {
            Path target = home.resolve(PUBLIC).resolve(path);
            Files.createDirectories(target.getParent());
            Files.copy(PUBLIC.resolve(path), target);
        }
        Path profile = home.resolve("profile");
        new StudioExecution(profile).save(StudioExecution.Feature.RESEARCH, StudioExecution.Mode.DIRECT);
        var book = new Notebook(home, profile);
        var card = book.topics().add("Trees", "How many edges does a tree have?");
        String id = book.startReviewed(card, "", 1, Notebook.Harness.DIRECT).id();
        book.saveDraft(id, "Trees", "A singleton tree has no edges.");
        var before = book.saveRun(id, ResearchRun.start(id, 2, 1).instruct("survey", "核对投稿条件"));

        var requests = new ConcurrentLinkedQueue<JsonNode>();
        byte[] response = reply(evidence);
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/responses", exchange -> {
            try (exchange) {
                if (!"POST".equals(exchange.getRequestMethod())
                        || !"/v1/responses".equals(exchange.getRequestURI().getPath())) {
                    exchange.sendResponseHeaders(400, -1);
                    return;
                }
                requests.add(JSON.readTree(exchange.getRequestBody()));
                exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
                exchange.sendResponseHeaders(200, response.length);
                exchange.getResponseBody().write(response);
            }
        });
        server.start();
        try (var room = new ResearchSession(home, profile, false,
                SyntheticAdvisor.open(home, profile, server.getAddress().getPort()))) {
            room.accounts.refresh.close();
            var advisor = room.advisor;
            var owner = advisor.addAccount("合成账号");
            advisor.login(owner);
            assertTrue(advisor.followPriority());
            advisor.seedModels(advisor.profiles().getFirst(), List.of(new Model("chosen", "Test", List.of("high"))));
            advisor.select("chosen", "high");
            for (String button : List.of("library", "book_0")) {
                assertTrue(room.execute("press", JSON.createObjectNode().put("id", button)).path("ok").asBoolean());
            }
            assertEquals(StudioExecution.Mode.DIRECT, room.activePaperMode);
            assertEquals(before, room.run);
            room.discuss(APPROVED, false);
            while (room.researchInProgress()) {
                room.tick();
                Thread.sleep(5);
            }
            assertEquals(1, requests.size(), () -> room.message);
            verifyRequest(requests.remove());
            assertEquals(ResearchSession.Screen.REPLY, room.screen);
            assertEquals(before, book.run(id).orElseThrow());
            assertTrue(new VenueAutomation(book, id, 1, home, profile).registered().isEmpty());
            if (evidence == Evidence.SOURCED) {
                assertTrue(room.reply.contains(ANSWER), () -> room.message);
                assertTrue(room.reply.contains("本轮检索来源 · 内容仍需复核\nhttps://example.org/journal-tools"));
                assertTrue(room.canAdopt());
            } else {
                String reason = evidence == Evidence.NO_SEARCH ? "未确认联网检索完成" : "联网检索未返回可用的来源证据";
                assertTrue(room.message.contains(reason), () -> room.message);
                assertFalse(room.reply.contains(ANSWER));
                assertFalse(room.canAdopt());
            }
        } finally {
            server.stop(0);
        }
    }
}
