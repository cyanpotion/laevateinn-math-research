package com.xenoamess.cyan_potion.laevateinn.codex;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/** Pinned native app-server and a local Responses fixture. No account, credentials or external endpoint. */
@EnabledIfSystemProperty(named = "laevateinn.codex.executable", matches = ".+")
@Timeout(60)
class CodexAgentsNativeTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String MODEL = "gpt-5.4";
    private final List<JsonNode> requests = new CopyOnWriteArrayList<>();
    @TempDir Path root;

    private CodexAppServer open(Path home, int port, CodexCapabilities capabilities) throws IOException {
        var command = CodexProcess.prepare(Path.of(System.getProperty("laevateinn.codex.executable")), home,
                "synthetic-" + UUID.randomUUID(), CodexNetwork.DIRECT, false, capabilities);
        String key = "model_providers." + CodexProcess.PROVIDER + ".base_url=";
        int index = command.command().indexOf(key + "'https://api.openai.com/v1'");
        assertTrue(index >= 0);
        String local = "http://127.0.0.1:" + port + "/v1";
        command.command().set(index, key + "'" + local + "'");
        assertTrue(command.command().stream().noneMatch(arg -> arg.contains("api.openai.com")));
        CodexProcess.checkVersion(command);
        var rpc = new CodexStdio(command.start());
        try {
            var init = rpc.request("initialize", Map.of("clientInfo", Map.of(
                    "name", "Mathematical Days with Dr. Lævateinn", "version", "1"),
                    "capabilities", Map.of("experimentalApi", true)));
            CodexAppServer.verifyUserAgent(init.path("userAgent").asText());
            rpc.send(Map.of("method", "initialized"));
            var config = rpc.request("config/read", Map.of("includeLayers", false)).path("config");
            assertEquals(local, config.path("model_providers").path(CodexProcess.PROVIDER).path("base_url").asText());
            assertEquals(capabilities.multiAgent(), config.at("/features/multi_agent").booleanValue());
            assertEquals(capabilities.multiAgent(), config.at("/features/multi_agent_v2").booleanValue());
            assertFalse(config.at("/features/multi_agent_v2_dynamic_tools").booleanValue());
            assertFalse(config.at("/features/shell_tool").booleanValue());
            assertFalse(config.at("/features/plugins").booleanValue());
            return new CodexAppServer(rpc, command, false, capabilities);
        } catch (Throwable failure) {
            rpc.close();
            throw failure;
        }
    }

    private void respond(HttpExchange exchange, String name, String tool) throws IOException {
        var item = JSON.createObjectNode().put("id", "item_" + name).put("status", "completed");
        if (tool != null) {
            item.put("type", "function_call").put("call_id", "call_" + tool).put("namespace", "collaboration")
                    .put("name", tool).put("arguments", switch (tool) {
                        case "spawn_agent" -> "{\"message\":\"Count the edges.\",\"task_name\":\"worker\"}";
                        case "wait_agent" -> "{\"timeout_ms\":10000}";
                        default -> "{}";
                    });
        } else {
            item.put("type", "message").put("role", "assistant").put("phase", "final_answer")
                    .putArray("content").addObject().put("type", "output_text").put("text", name);
        }
        CodexRoundProbeTest.stream(exchange, """
                data: {"type":"response.created","response":{"id":"resp_%1$s","status":"in_progress"}}

                data: {"type":"response.output_item.done","output_index":0,"item":%2$s}

                data: {"type":"response.completed","response":{"id":"resp_%1$s","status":"completed","output":[],"usage":{"input_tokens":9,"input_tokens_details":{"cached_tokens":1},"output_tokens":4,"output_tokens_details":{"reasoning_tokens":2},"total_tokens":13}}}

                """.formatted(name, item));
    }

    @Test void explicitDelegationRestoresOnlyItsOwnThreadWithoutReplayingTheFirstTask() throws Exception {
        var http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        http.createContext("/v1/responses", exchange -> {
            try (exchange) {
                requests.add(JSON.readTree(exchange.getRequestBody()));
                respond(exchange, "answer" + requests.size(), null);
            }
        });
        http.start();
        var current = new AtomicReference<CodexAppServer>();
        try (var agents = new CodexAgents(UUID.randomUUID(), UUID.randomUUID(), root, MODEL, "high", () -> true,
                directory -> {
                    var server = open(directory, http.getAddress().getPort(), CodexCapabilities.NONE);
                    current.set(server);
                    return new CodexAgents.Connection(server, () -> true);
                }, null)) {
            var child = agents.spawn("Count the edges of a tree.");
            assertEquals("answer1", agents.await(child).answer());
            assertFalse(requests.getFirst().path("tools").toString().contains("spawn_agent"));
            current.get().close();
            assertEquals(CodexAgents.State.DISCONNECTED, agents.list().getFirst().state());
            agents.resume(child);
            assertEquals(1, requests.size());
            agents.send(child, "Give an example.");
            assertEquals("answer2", agents.await(child).answer());
            assertEquals(2, requests.size());
            assertTrue(requests.getLast().path("input").toString().contains("answer1"));
            assertTrue(requests.getLast().path("input").toString().contains("Give an example."));
        } finally {
            http.stop(0);
        }
    }

    @Test void explicitlyAuthorizedMainThreadReallySpawnsANativeWorker() throws Exception {
        var http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var worker = new CountDownLatch(1);
        var waiting = new CountDownLatch(1);
        var pool = Executors.newVirtualThreadPerTaskExecutor();
        http.setExecutor(pool);
        http.createContext("/v1/responses", exchange -> {
            try (exchange) {
                var request = JSON.readTree(exchange.getRequestBody());
                requests.add(request);
                var input = request.path("input");
                boolean child = input.valueStream().anyMatch(item -> "/root/worker".equals(item.path("recipient").textValue()));
                if (child) {
                    try {
                        waiting.await(10, TimeUnit.SECONDS);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                    }
                    respond(exchange, "privateChildResult", null);
                    worker.countDown();
                } else if (!input.toString().contains("call_spawn_agent")) {
                    respond(exchange, "parent", "spawn_agent");
                } else if (!input.toString().contains("call_wait_agent")) {
                    respond(exchange, "wait", "wait_agent");
                    waiting.countDown();
                } else if (!input.toString().contains("call_list_agents")) {
                    respond(exchange, "list", "list_agents");
                } else {
                    respond(exchange, "parentAnswer", null);
                }
            }
        });
        http.start();
        var statuses = new ArrayList<String>();
        var enabled = new CodexCapabilities(CodexAddons.Selection.NONE, true, null, () -> true);
        try (var server = open(root, http.getAddress().getPort(), enabled)) {
            server.startChatThread(MODEL, "Work on a tree problem with the authorized agent.", 0, 0);
            server.startTurn("Delegate the count to a worker.", "high");
            var result = server.awaitCompletion(Duration.ofSeconds(35), new ResponseActivity() {
                @Override public void activity(Phase phase) { }
                @Override public void accept(String delta) { assertFalse(delta.contains("privateChildResult")); }
                @Override public void chatActivity(String action, String detail) { statuses.add(detail); }
            });
            for (String tool : List.of("spawn_agent", "wait_agent", "list_agents", "send_message",
                    "followup_task", "interrupt_agent"))
                assertTrue(requests.getFirst().path("tools").toString().contains(tool), tool);
            assertEquals(0, worker.getCount());
            assertEquals("parentAnswer", result.text(), result::toString);
            assertTrue(statuses.contains("子代理已启动"), statuses::toString);
            assertTrue(statuses.contains("正在等待子代理"), statuses::toString);
            assertTrue(requests.getLast().path("input").valueStream().anyMatch(item ->
                    "call_list_agents".equals(item.path("call_id").textValue())
                    && "function_call_output".equals(item.path("type").textValue())
                    && item.path("output").toString().contains("/root/worker")));
            assertTrue(requests.getFirst().path("tools").toString().contains("max 3600000."));
            assertFalse(statuses.toString().contains("privateChildResult"));
        } finally {
            http.stop(0);
            pool.close();
        }
    }
}
