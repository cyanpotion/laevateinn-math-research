package com.xenoamess.cyan_potion.laevateinn.codex;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.provider.ChatDocument;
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
import java.util.concurrent.ConcurrentLinkedQueue;

import static org.junit.jupiter.api.Assertions.*;

/** Pinned executable, synthetic pixels, synthetic Responses endpoint. No account or live image request. */
@EnabledIfSystemProperty(named = "laevateinn.codex.executable", matches = ".+")
@Timeout(90)
final class CodexMediaProbeTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String NAME = "Mathematical Days with Dr. Lævateinn";
    private static final String ACTIVATION = "model_providers." + CodexProcess.PROVIDER + ".base_url=";

    @Test void privateViewToolAndInlinePicturesDoNotEnableGenerationOrUnrestrictedReads(@TempDir Path root)
            throws Exception {
        Path selected = root.resolve(CodexMediaTest.fixture().save(root));
        var picture = CodexMedia.Picture.selected(ChatDocument.file(selected));
        Path executable = Path.of(System.getProperty("laevateinn.codex.executable"));
        var media = new CodexMedia(List.of(picture), null);
        var access = new CodexCapabilities(CodexAddons.Selection.NONE, false, media, () -> true);
        var endpoint = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var requests = new ConcurrentLinkedQueue<JsonNode>();
        String outside = selected.toString();
        endpoint.createContext("/v1/responses", exchange -> {
            try (exchange) {
                requests.add(JSON.readTree(exchange.getRequestBody()));
                CodexRoundProbeTest.stream(exchange, reply(requests.size(), outside));
            }
        });
        endpoint.start();
        try (media) {
            var process = CodexProcess.prepare(executable, root, "unused-media-probe", CodexNetwork.DIRECT, false, access);
            String url = "http://127.0.0.1:" + endpoint.getAddress().getPort() + "/v1";
            int index = process.command().indexOf(ACTIVATION + "'https://api.openai.com/v1'");
            assertTrue(index > 0);
            process.command().set(index, ACTIVATION + "'" + url + "'");
            CodexProcess.checkVersion(process);
            try (var rpc = new CodexStdio(process.start());
                 var server = new CodexAppServer(rpc, process, false, access)) {
                rpc.request("initialize", Map.of("clientInfo", Map.of("name", NAME, "version", "1"),
                        "capabilities", Map.of("experimentalApi", true)));
                rpc.send(Map.of("method", "initialized"));
                var config = rpc.request("config/read", Map.of("includeLayers", false)).path("config");
                assertEquals(url, config.path("model_providers").path(CodexProcess.PROVIDER).path("base_url").asText());
                assertTrue(media.verified(config));
                server.startChatThread("gpt-5.4", "Look at the fixture.", 0, 0);
                server.startTurn("Test.", "high");
                var result = server.awaitCompletion(Duration.ofSeconds(35), ignored -> {});
                assertTrue(result.successful(), () -> result.failureKind().name());
                assertEquals("OK", result.text());
                assertEquals(3, requests.size());
                var first = requests.remove();
                assertTrue(first.path("tools").valueStream().anyMatch(item -> "view_image".equals(item.path("name").textValue())));
                assertFalse(first.path("tools").valueStream().anyMatch(item -> "image_gen".equals(item.path("name").textValue())));
                assertTrue(first.path("input").toString().contains("data:image/"));
                assertFalse(first.path("input").toString().contains(selected.getFileName().toString()));
                var approved = lastOutput(requests.remove(), "view1");
                if (approved.isArray()) assertEquals(1, media.views());
                else {
                    // The unelevated Windows sandbox refuses split read permissions. The model still got pixels.
                    assertTrue(approved.isTextual() && approved.asText().contains("sandbox"), approved::asText);
                    assertEquals(0, media.views());
                }
                var denied = lastOutput(requests.remove(), "view2");
                assertTrue(denied.isTextual());
                assertFalse(denied.asText().contains("base64"));
            }
        } finally {
            endpoint.stop(0);
        }
        assertFalse(Files.exists(root.resolve("codex-home/.sandbox-bin/codex.exe")));
        assertFalse(Files.exists(root.resolve("work/image-1.png")));
        assertTrue(Files.isRegularFile(selected));
    }

    private static JsonNode lastOutput(JsonNode request, String call) {
        return request.path("input").valueStream().filter(item -> call.equals(item.path("call_id").textValue())
                && "function_call_output".equals(item.path("type").asText())).findFirst().orElseThrow().path("output");
    }

    private static String reply(int step, String outside) throws IOException {
        String msg = step <= 2
                ? JSON.writeValueAsString(Map.of("type", "function_call", "call_id", "view" + step,
                        "name", "view_image", "arguments", JSON.writeValueAsString(
                                Map.of("path", step == 1 ? "image-1.png" : outside))))
                : """
                  {"type":"message","id":"msg","role":"assistant","phase":"final_answer","content":[{"type":"output_text","text":"OK"}]}""";
        return """
                data: {"type":"response.created","response":{"id":"r%1$d","status":"in_progress"}}

                data: {"type":"response.output_item.added","output_index":0,"item":%2$s}

                data: {"type":"response.output_item.done","output_index":0,"item":%2$s}

                data: {"type":"response.completed","response":{"id":"r%1$d","status":"completed","output":[],"usage":{"input_tokens":2,"output_tokens":1,"total_tokens":3}}}

                """.formatted(step, msg);
    }

    @Test void generationUsesOnlyTheSeparateTemporaryDeviceProvider(@TempDir Path root) throws Exception {
        var media = new CodexMedia(List.of(), new CodexDeviceLogin(code -> fail(), account -> false));
        var access = new CodexCapabilities(CodexAddons.Selection.NONE, false, media, () -> true);
        Path executable = Path.of(System.getProperty("laevateinn.codex.executable"));
        var process = CodexProcess.prepare(executable, root, "unused-media-probe", CodexNetwork.DIRECT, false, access);
        assertFalse(process.environment().containsKey("ACCESS_TOKEN"));
        assertFalse(process.command().toString().contains("ACCESS_TOKEN"));
        assertTrue(process.command().contains(ACTIVATION + "'https://chatgpt.com/backend-api/codex'"));
        assertTrue(process.command().contains("features.image_generation=true"));
        assertTrue(process.command().contains("features.view_image=false"));
        assertTrue(process.command().contains("cli_auth_credentials_store='ephemeral'"));
        assertThrows(IOException.class, () -> CodexProcess.prepare(executable, root, "unused-media-probe",
                CodexNetwork.DIRECT, true, access));
    }
}
