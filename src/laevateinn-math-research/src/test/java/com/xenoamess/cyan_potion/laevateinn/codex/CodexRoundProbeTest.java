package com.xenoamess.cyan_potion.laevateinn.codex;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;

import static org.junit.jupiter.api.Assertions.*;

/** Actual native round against one local synthetic stream, without an account, live model or user files. */
@EnabledIfSystemProperty(named = "laevateinn.codex.executable", matches = ".+")
class CodexRoundProbeTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String NAME = "Mathematical Days with Dr. Lævateinn";
    private static final String STREAM = """
            data: {"type":"response.created","response":{"id":"resp_fixture","status":"in_progress"}}

            data: {"type":"response.output_item.added","output_index":0,"item":{"type":"message","id":"msg_fixture","role":"assistant","phase":"final_answer","content":[]}}

            data: {"type":"response.output_text.delta","item_id":"msg_fixture","output_index":0,"content_index":0,"delta":"{\\"done\\":true}"}

            data: {"type":"response.output_item.done","output_index":0,"item":{"type":"message","id":"msg_fixture","role":"assistant","phase":"final_answer","content":[{"type":"output_text","text":"{\\"done\\":true}"}]}}

            data: {"type":"response.completed","response":{"id":"resp_fixture","status":"completed","output":[],"usage":{"input_tokens":11,"input_tokens_details":{"cached_tokens":2},"output_tokens":7,"output_tokens_details":{"reasoning_tokens":3},"total_tokens":18}}}

            """;

    @Test void nativeServerEmitsOnlyTheApprovedMessagesAndCompletesAnEphemeralRound(@TempDir Path root)
            throws Exception {
        String instructions = "  Independent review.\n只交报告。\n";
        String input = "  Frozen synthetic statement.\n";
        var requests = new ConcurrentLinkedQueue<JsonNode>();
        var fixture = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        fixture.createContext("/v1/responses", exchange -> {
            try (exchange) {
                requests.add(JSON.readTree(exchange.getRequestBody()));
                byte[] data = STREAM.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
                exchange.sendResponseHeaders(200, data.length);
                exchange.getResponseBody().write(data);
            }
        });
        fixture.start();
        try {
            String loopback = "http://127.0.0.1:" + fixture.getAddress().getPort() + "/v1";
            var executable = Path.of(System.getProperty("laevateinn.codex.executable"));
            var process = CodexProcess.prepare(executable, root, "unused-loopback-probe");
            String key = "model_providers." + CodexProcess.PROVIDER + ".base_url=";
            int index = process.command().indexOf(key + "'https://api.openai.com/v1'");
            assertTrue(index >= 0);
            process.command().set(index, key + "'" + loopback + "'");
            assertTrue(process.command().stream().noneMatch(arg -> arg.contains("api.openai.com")));
            CodexProcess.checkVersion(process);
            var rpc = new CodexStdio(process.start());
            try (var server = new CodexAppServer(rpc, process.directory().toPath())) {
                var init = rpc.request("initialize", Map.of("clientInfo", Map.of("name", NAME, "version", "1")));
                CodexAppServer.verifyUserAgent(init.path("userAgent").asText());
                rpc.send(Map.of("method", "initialized"));
                var config = rpc.request("config/read", Map.of("includeLayers", false)).path("config");
                assertEquals(loopback, config.path("model_providers").path(CodexProcess.PROVIDER)
                        .path("base_url").textValue());
                server.startRoundThread("gpt-5.4", instructions);
                server.startTurn(input, "high");
                var delta = new StringBuilder();
                var result = server.awaitCompletion(Duration.ofSeconds(15), delta::append);
                assertTrue(result.successful());
                assertEquals(11, result.inputTokens());
                assertEquals(7, result.outputTokens());
                assertEquals("{\"done\":true}", result.text());
                assertEquals(result.text(), delta.toString());
            }
            assertEquals(1, requests.size());
            var request = requests.remove();
            assertEquals("gpt-5.4", request.path("model").textValue());
            assertEquals("high", request.at("/reasoning/effort").textValue());
            assertTrue(request.path("stream").booleanValue());
            assertFalse(request.path("store").asBoolean(true));
            var messages = request.path("input");
            assertEquals(2, messages.size());
            assertEquals("developer", messages.at("/0/role").textValue());
            assertEquals(instructions, messages.at("/0/content/0/text").textValue());
            assertEquals("user", messages.at("/1/role").textValue());
            assertEquals(input, messages.at("/1/content/0/text").textValue());
            assertEquals(1, messages.at("/0/content").size());
            assertEquals(1, messages.at("/1/content").size());
            assertFalse(request.toString().contains("codex-home"));
            assertFalse(request.toString().contains(root.getFileName().toString()));
            assertFalse(request.toString().contains("unused-loopback-probe"));
            // This release can advertise an interactive question, which CodexStdio declines.
            for (var tool : request.path("tools")) {
                assertEquals("message_user", tool.path("name").textValue());
                assertEquals(1, tool.path("tools").size());
                assertEquals("request_user_input", tool.at("/tools/0/name").textValue());
            }
        } finally {
            fixture.stop(0);
        }
    }
}
