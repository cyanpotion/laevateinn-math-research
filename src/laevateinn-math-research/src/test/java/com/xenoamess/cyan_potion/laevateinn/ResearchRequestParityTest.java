package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexRoundProbeTest;
import com.xenoamess.cyan_potion.laevateinn.network.NetworkProxy;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchProvider;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchProvider.Request;
import com.xenoamess.cyan_potion.laevateinn.researchagent.SyntheticDiscussion;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/** Compare outbound requests only. Both providers receive the same synthetic, local SSE reply. */
@EnabledIfSystemProperty(named = "laevateinn.codex.executable", matches = ".+")
final class ResearchRequestParityTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String MESSAGE = """
            {"id":"msg_fixture","type":"message","role":"assistant","status":"completed","phase":"final_answer","content":[{"type":"output_text","text":"fixture"}]}""";
    private static final String STREAM = """
            data: {"type":"response.created","response":{"id":"resp_fixture","status":"in_progress"}}

            data: {"type":"response.output_item.added","output_index":0,"item":{"type":"message","id":"msg_fixture","role":"assistant","phase":"final_answer","content":[]}}

            data: {"type":"response.output_text.delta","item_id":"msg_fixture","output_index":0,"content_index":0,"delta":"fixture"}

            data: {"type":"response.output_item.done","output_index":0,"item":%1$s}

            data: {"type":"response.completed","response":{"id":"resp_fixture","status":"completed","output":[%1$s],"usage":{"input_tokens":11,"output_tokens":7,"total_tokens":18}}}

            """.formatted(MESSAGE);

    private static final class Capture implements HttpHandler {
        private final ConcurrentLinkedQueue<JsonNode> posts = new ConcurrentLinkedQueue<>();

        @Override public void handle(HttpExchange exchange) throws IOException {
            try (exchange) {
                if (!"POST".equals(exchange.getRequestMethod())
                        || !"/v1/responses".equals(exchange.getRequestURI().getPath())) {
                    exchange.sendResponseHeaders(405, -1);
                    return;
                }
                posts.add(JSON.readTree(exchange.getRequestBody()));
                CodexRoundProbeTest.stream(exchange, STREAM);
            }
        }

        JsonNode onlyRequest() {
            assertEquals(1, posts.size());
            return posts.remove();
        }
    }

    private static void execute(ResearchProvider provider, Request request) throws Exception {
        try (var session = provider.open(request)) {
            var result = session.execute(new ResearchProvider.Control(() -> true, () -> Duration.ofSeconds(30)));
            assertEquals("fixture", result.text());
            assertTrue(result.searchSources().isEmpty());
        }
    }

    private static JsonNode direct(Path home, Request request) throws Exception {
        var fixture = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var capture = new Capture();
        fixture.createContext("/v1/models", exchange -> {
            try (exchange) {
                byte[] catalog = """
                        {"models":[{"slug":"gpt-5.4","display_name":"Fixture","visibility":"list","supported_reasoning_levels":["high"]}]}
                        """.getBytes(UTF_8);
                exchange.sendResponseHeaders(200, catalog.length);
                exchange.getResponseBody().write(catalog);
            }
        });
        fixture.createContext("/v1/responses", capture);
        fixture.start();
        try (var advisor = SyntheticAdvisor.open(home, home.resolve("direct"), fixture.getAddress().getPort())) {
            var owner = advisor.addAccount("Synthetic");
            advisor.login(owner);
            advisor.selectAccount(owner);
            execute(new ResponsesResearchProvider(advisor, owner), request);
        } finally {
            fixture.stop(0);
        }
        return capture.onlyRequest();
    }

    private static JsonNode codex(Path home, RuleLoader rules, Request request) throws Exception {
        var profile = home.resolve("native-profile");
        var accounts = SyntheticAccounts.open(profile);
        var capture = new Capture();
        try {
            var owner = accounts.add("Synthetic");
            accounts.login(owner);
            accounts.select(owner);
            CodexRoundProbeTest.runLocal(home.resolve("isolated"), capture, server -> {
                var provider = new CodexResearchProvider(round -> SyntheticDiscussion.bind(accounts, owner,
                        home.resolve("state"), round.id(), rules, server), new NetworkProxy(profile));
                execute(provider, request);
            });
        } finally {
            accounts.disconnect();
        }
        return capture.onlyRequest();
    }

    @Test @Timeout(150)
    void oneNonSearchCoordinatorMessageHasTheSameTextButDifferentWireRoles(@TempDir Path home) throws Exception {
        Path library = Files.createDirectory(home.resolve("math_research_public"));
        Files.writeString(library.resolve("rules.json"), """
                {"format":1,"name":"math_research_public","common":[],"steps":{"4":["check.md"]}}
                """);
        Files.writeString(library.resolve("check.md"), "Check only the stated edge count.");
        var rules = new RuleLoader(library);
        var paper = new ResearchInstructions.Paper("tree", "v1", "Trees", "How many edges?",
                "Check the boundary case.", "A singleton tree has no edges.");
        var run = ResearchRun.start(paper.id(), 4).instruct("one", "先核对单顶点情形。");
        var message = new ResearchInstructions(rules).prepare(run, paper).coordinator();
        var request = new Request(UUID.randomUUID(), message, "gpt-5.4", "high", false, false);
        var responses = direct(home, request);
        var nativeBody = codex(home, rules, request);

        for (var body : List.of(responses, nativeBody)) {
            assertEquals(request.model(), body.path("model").textValue());
            assertEquals(request.effort(), body.at("/reasoning/effort").textValue());
            assertTrue(body.path("stream").booleanValue());
            assertFalse(body.path("store").asBoolean(true));
            assertFalse(body.has("previous_response_id"));
            assertFalse(body.has("conversation"));
        }

        // The direct client sends top-level instructions and one plain user string.
        assertEquals(message.instructions(), responses.path("instructions").textValue());
        assertEquals(JSON.valueToTree(List.of(Map.of("role", "user", "content", message.input()))), responses.path("input"));
        assertFalse(responses.path("reasoning").has("summary"));
        for (String extra : List.of("tools", "tool_choice", "parallel_tool_calls", "include",
                "prompt_cache_key", "client_metadata")) assertFalse(responses.has(extra), extra);

        // The native process wraps exactly those strings in developer and user messages.
        assertFalse(nativeBody.has("instructions"));
        CodexRoundProbeTest.checkRequest(home, nativeBody, responses.path("instructions").textValue(),
                responses.at("/input/0/content").textValue());
        for (var item : nativeBody.path("input")) assertEquals("input_text", item.at("/content/0/type").textValue());
        assertEquals("auto", nativeBody.at("/reasoning/summary").textValue());
        assertEquals(JSON.valueToTree(List.of("reasoning.encrypted_content")), nativeBody.path("include"));
        assertTrue(nativeBody.path("prompt_cache_key").isTextual());
        assertTrue(nativeBody.path("client_metadata").isObject());
        // checkRequest permits only message_user.request_user_input. It is advertised, never invoked.
        assertEquals(1, nativeBody.path("tools").size());
        assertEquals("auto", nativeBody.path("tool_choice").textValue());
        assertTrue(nativeBody.path("parallel_tool_calls").booleanValue());
    }
}
