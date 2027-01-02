package com.xenoamess.cyan_potion.laevateinn.codex;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** Upstream-only contract probe. The game never implicitly requests another inference. */
@EnabledIfSystemProperty(named = "laevateinn.codex.executable", matches = ".+")
class CodexSampleProbeTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String STREAM = """
            data: {"type":"response.created","response":{"id":"resp_FIXTURE","status":"in_progress"}}

            data: {"type":"response.output_item.added","output_index":0,"item":{"type":"message","id":"msg_FIXTURE","role":"assistant","content":[]}}

            data: {"type":"response.output_text.delta","output_index":0,"item_id":"msg_FIXTURE","content_index":0,"delta":"FIXTURE"}

            data: {"type":"response.output_item.done","output_index":0,"item":{"type":"message","id":"msg_FIXTURE","role":"assistant","content":[{"type":"output_text","text":"FIXTURE"}]}}

            data: {"type":"response.completed","response":{"id":"resp_FIXTURE","status":"completed","output":[],"usage":{"input_tokens":11,"input_tokens_details":{"cached_tokens":2},"output_tokens":7,"total_tokens":18}}}

            """;

    @Test void sampleIsASeparateRequestWithProvisionalTextAndItsOwnUsage(@TempDir Path root) throws Exception {
        var fixture = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var requests = new ConcurrentLinkedQueue<JsonNode>();
        fixture.createContext("/v1/responses", exchange -> {
            try (exchange) {
                requests.add(JSON.readTree(exchange.getRequestBody()).path("input"));
                String text = requests.size() == 1 ? "original" : "sample";
                CodexRoundProbeTest.stream(exchange, STREAM.replace("FIXTURE", text));
            }
        });
        fixture.start();
        try {
            var binary = Path.of(System.getProperty("laevateinn.codex.executable"));
            var builder = CodexProcess.prepare(binary, root, "unused-loopback-probe", CodexNetwork.DIRECT, false);
            String key = "model_providers." + CodexProcess.PROVIDER + ".base_url=";
            int index = builder.command().indexOf(key + "'https://api.openai.com/v1'");
            assertTrue(index >= 0);
            builder.command().set(index, key + "'http://127.0.0.1:" + fixture.getAddress().getPort() + "/v1'");
            CodexProcess.checkVersion(builder);
            var child = builder.start();
            try {
                var probe = new FutureTask<Void>(() -> {
                    exercise(child);
                    return null;
                });
                Thread.startVirtualThread(probe);
                probe.get(40, TimeUnit.SECONDS);
                assertEquals(2, requests.size());
                String source = requests.remove().toString();
                String sample = requests.remove().toString();
                assertTrue(source.contains("Synthetic source"));
                assertFalse(source.contains("Synthetic sample"));
                assertTrue(sample.contains("Synthetic source") && sample.contains("Synthetic sample"));
            } finally {
                CodexProcess.stop(child, () -> {
                    try {
                        child.outputWriter(StandardCharsets.UTF_8).close();
                    } catch (IOException ignored) {
                        // Already disconnected.
                    }
                });
            }
        } finally {
            fixture.stop(0);
        }
    }

    private static void exercise(Process child) throws IOException {
        var client = Map.of("name", "Mathematical Days with Dr. Lævateinn", "version", "1");
        var init = request(child, 1, "initialize", Map.of("clientInfo", client,
                "capabilities", Map.of("experimentalApi", true, "requestAttestation", false)));
        CodexAppServer.verifyUserAgent(init.path("userAgent").asText());
        send(child, Map.of("method", "initialized"));
        String thread = request(child, 2, "thread/start", Map.of("model", "gpt-5.4", "ephemeral", false))
                .at("/thread/id").textValue();
        String turn = request(child, 3, "turn/start", Map.of("threadId", thread,
                "input", List.of(Map.of("type", "text", "text", "Synthetic source")))).at("/turn/id").textValue();
        JsonNode frame;
        do {
            frame = read(child);
        } while (!"turn/completed".equals(frame.path("method").textValue()));
        assertEquals(turn, frame.at("/params/turn/id").textValue());
        assertEquals("completed", frame.at("/params/turn/status").textValue());
        var result = request(child, 4, "thread/sample", Map.of("threadId", thread, "expectedTurnId", turn,
                "stream", true, "prompt", "Synthetic sample"));
        assertEquals(turn, result.path("sourceTurnId").textValue());
        assertEquals("sample", result.path("text").textValue());
        assertEquals(7, result.path("outputTokens").intValue());
    }

    private static JsonNode request(Process child, int id, String method, Map<String, ?> params) throws IOException {
        send(child, Map.of("id", id, "method", method, "params", params));
        var deltas = new StringBuilder();
        while (true) {
            var frame = read(child);
            if ("thread/sample/textDelta".equals(frame.path("method").textValue())) {
                assertEquals("thread/sample", method);
                assertEquals(id, frame.at("/params/requestId").intValue());
                deltas.append(frame.at("/params/delta").textValue());
            } else if (frame.has("id")) {
                assertEquals(id, frame.path("id").intValue());
                assertTrue(frame.has("result"), method);
                if ("thread/sample".equals(method)) assertEquals("sample", deltas.toString());
                return frame.get("result");
            }
        }
    }

    private static void send(Process child, Map<String, ?> frame) throws IOException {
        var out = child.outputWriter(StandardCharsets.UTF_8);
        out.write(JSON.writeValueAsString(frame));
        out.newLine();
        out.flush();
    }

    private static JsonNode read(Process child) throws IOException {
        return JSON.readTree(child.inputReader(StandardCharsets.UTF_8).readLine());
    }
}
