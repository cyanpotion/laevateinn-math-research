package com.xenoamess.cyan_potion.laevateinn.inference;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.PaperWorkspace;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiFunction;

import static com.xenoamess.cyan_potion.laevateinn.inference.ResponseTransport.JSON;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/** A loopback Responses service drives a real author command in a persistent workspace. */
@EnabledOnOs(OS.WINDOWS)
@Timeout(30)
class ResponsesInteractiveJourneyTest {
    @TempDir Path parent;
    private final List<UUID> posted = new CopyOnWriteArrayList<>();
    private volatile AssertionError failure;
    private JsonNode interrupted;
    private String session;
    private final StringBuilder transcript = new StringBuilder();
    private boolean sentLastLine;

    @Test void unsupportedWriteAndShellOptionsReturnActionableResultsInTheSameRound() throws Exception {
        run(0, (turn, output) -> switch (turn) {
            case 1 -> new Tool("write_file", Map.of("path", "request.txt", "content", "ignored", "append", true));
            case 2 -> {
                assertTrue(output.contains("未执行") && output.contains("path") && output.contains("content"));
                yield new Tool("run_shell", Map.of("command", "echo unexpected>request.txt", "workdir", "private"));
            }
            case 3 -> {
                assertTrue(output.contains("未执行") && output.contains("command"));
                assertFalse(output.contains("private"));
                yield new Tool("run_shell", Map.of("command", "type request.txt"));
            }
            case 4 -> {
                assertEquals("exit=0\nfixture", output);
                yield null;
            }
            default -> fail("Unexpected model request");
        });
    }

    @Test void reconnectKeepsTheFirstWriteAndNeverFeedsItToTheSecondRead() throws Exception {
        // Each set /p prompt lacks a newline. Only the following set completes its line.
        run(3, (turn, output) -> {
            if (turn == 1) return new Tool("exec_command", Map.of("yield_time_ms", 0, "cmd",
                    "set /p cp_x=left:&set cp_x&set /p cp_y=right:&set cp_y&set /p cp_end=tail:&exit /b 0"));
            boolean running = read(output);
            if (turn == 2) {
                assertTrue(running);
                assertTrue(transcript.isEmpty());
                return new Tool("write_stdin", Map.of("session_id", session, "chars", "17\r\n",
                        "yield_time_ms", 1000, "end_input", JSON.nullNode()));
            }
            if (running && !sentLastLine && !transcript.isEmpty()) {
                assertEquals("left:cp_x=17\r\n", transcript.toString());
                sentLastLine = true;
                return new Tool("write_stdin", Map.of("session_id", session, "chars", "25\r\n",
                        "yield_time_ms", 5000, "end_input", true));
            }
            if (running) return poll();
            // A replay of 17 would have satisfied the second set /p before 25 arrived.
            assertTrue(sentLastLine);
            assertEquals("left:cp_x=17\r\nright:cp_y=25\r\ntail:", transcript.toString());
            return null;
        });
    }

    @Test @Timeout(10)
    void stoppingABlockedReadReleasesTheWorkspaceForANewCommand() throws Exception {
        run(0, (turn, output) -> switch (turn) {
            case 1 -> new Tool("exec_command", Map.of("cmd", "set /p cp_wait=&echo unexpected", "yield_time_ms", 100));
            case 2 -> {
                assertTrue(read(output));
                yield new Tool("stop_command", Map.of("session_id", session));
            }
            case 3 -> {
                assertEquals("stopped", output.strip());
                session = null;
                yield new Tool("exec_command", Map.of("cmd", "echo 42", "yield_time_ms", JSON.nullNode()));
            }
            default -> {
                if (read(output)) yield poll();
                assertEquals("42\r\n", transcript.toString());
                yield null;
            }
        });
    }

    // A pipe read may wake the client before the process exits, even for a single echo.
    private boolean read(String output) {
        String[] parts = output.split("\n", 2);
        assertEquals(2, parts.length, output);
        transcript.append(parts[1]);
        if (parts[0].equals("exit=0")) return false;
        assertTrue(parts[0].startsWith("session_id="), output);
        if (session == null) session = UUID.fromString(parts[0].substring("session_id=".length())).toString();
        assertEquals("session_id=" + session, parts[0]);
        assertTrue(parts[1].isEmpty() || parts[1].endsWith("\n"), "Partial line escaped a running command");
        return true;
    }

    private Tool poll() {
        return new Tool("write_stdin", Map.of("session_id", session, "chars", "",
                "yield_time_ms", JSON.nullNode(), "end_input", false));
    }

    private record Tool(String name, Map<String, ?> arguments) { }

    private void run(int disconnectAt, BiFunction<Integer, String, Tool> next) throws Exception {
        var reserved = new ArrayList<>(List.of(UUID.randomUUID()));
        var previews = new ArrayList<String>();
        var activity = new ResponseActivity() {
            int retries;
            @Override public UUID clientRequestId() { return reserved.getFirst(); }
            @Override public void accept(String text) { previews.add(text); }
            @Override public void activity(Phase phase) { if (phase == Phase.RETRYING) retries++; }
            @Override public UUID beforeReconnect(UUID current, boolean accepted) {
                assertTrue(accepted);
                assertEquals(disconnectAt, reserved.size());
                assertEquals(reserved.getLast(), current);
                reserved.add(UUID.randomUUID());
                return reserved.getLast();
            }
        };
        var progress = new ResponsesClient.RoundProgress() {
            int metered;
            int calls;
            @Override public void accept(ResponsesClient.Progress event) { }
            @Override public void usage(long input, long output) {
                if (failure != null) throw failure;
                assertEquals(++metered, input);
                assertEquals(1, output);
            }
            @Override public void beforeTool() { assertEquals(metered, ++calls); }
            @Override public UUID beginRequest() {
                reserved.add(UUID.randomUUID());
                return reserved.getLast();
            }
        };
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/responses", exchange -> respond(exchange, disconnectAt, next));
        server.start();
        URI base = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/v1/");
        String paperId = UUID.randomUUID().toString();
        Path shelf = Files.createDirectory(parent.resolve("researches"));
        try (var paper = PaperWorkspace.author(parent, shelf, paperId, "v1", "fixture", "", () -> true, null);
             var client = new ResponsesClient(base, HttpClient.Builder.NO_PROXY)) {
            var result = client.respondWithTools("fixture", "chosen", "high", "Run the command in this paper directory.",
                    "fixture", paper.tools(true), 20, activity, progress, null);
            if (failure != null) throw failure;
            assertEquals("done", result.text());
            assertEquals(List.of("done"), previews);
            int rounds = posted.size() - activity.retries;
            assertEquals(rounds, result.requests());
            assertEquals(rounds, progress.metered);
            assertEquals(rounds - 1, progress.calls);
            assertEquals(rounds * (rounds + 1) / 2, result.inputTokens());
            assertEquals(rounds, result.outputTokens());
            assertEquals(disconnectAt == 0 ? 0 : 1, activity.retries);
        } finally {
            server.stop(0);
        }
        assertEquals(reserved, posted);
        assertEquals(posted.size(), new HashSet<>(posted).size());
        var copy = parent.resolve("research-workspaces/paper-" + paperId);
        assertEquals("fixture", Files.readString(copy.resolve("request.txt")));
    }

    private void respond(HttpExchange exchange, int disconnectAt, BiFunction<Integer, String, Tool> next)
            throws IOException {
        try (exchange) {
            String events;
            try {
                posted.add(UUID.fromString(exchange.getRequestHeaders().getFirst("X-Client-Request-Id")));
                JsonNode body = JSON.readTree(exchange.getRequestBody());
                assertFalse(body.path("parallel_tool_calls").asBoolean(true));
                assertFalse(body.path("store").asBoolean(true));
                assertFalse(body.has("previous_response_id"));
                int post = posted.size();
                if (post == disconnectAt) {
                    // The provider accepted this tool result. The SSE connection ends before completion.
                    var input = body.required("input");
                    var call = input.get(input.size() - 2);
                    assertEquals("write_stdin", call.path("name").textValue());
                    assertEquals("17\r\n", JSON.readTree(call.path("arguments").textValue()).path("chars").textValue());
                    assertEquals(call.path("call_id"), input.get(input.size() - 1).path("call_id"));
                    interrupted = body;
                    events = """
                            data: {"type":"response.created","response":{"id":"resp_lost","status":"in_progress"}}

                            """;
                } else {
                    if (interrupted != null && post == disconnectAt + 1) assertEquals(interrupted, body);
                    int turn = interrupted == null ? post : post - 1;
                    var input = body.required("input");
                    assertEquals(1 + 3 * (turn - 1), input.size());
                    var last = input.get(input.size() - 1);
                    if (turn > 1) {
                        assertEquals("function_call_output", last.path("type").textValue());
                        assertEquals("call_" + (turn - 1), last.path("call_id").textValue());
                    }
                    events = completed(turn, next.apply(turn, last.path("output").textValue()));
                }
            } catch (AssertionError | Exception error) {
                failure = new AssertionError("Unexpected POST " + posted.size(), error);
                events = completed(1, null);
            }
            byte[] bytes = events.getBytes(UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }

    private static String completed(int turn, Tool tool) throws IOException {
        var response = JSON.createObjectNode().put("id", "resp_" + turn).put("status", "completed");
        response.putObject("usage").put("input_tokens", turn).put("output_tokens", 1).put("total_tokens", turn + 1);
        var output = response.putArray("output");
        if (tool == null) {
            output.addObject().put("type", "message").put("role", "assistant").put("status", "completed")
                    .putArray("content").addObject().put("type", "output_text").put("text", "done");
        } else {
            output.addObject().put("type", "reasoning").put("id", "rs_" + turn)
                    .put("encrypted_content", "fixture_" + turn).putArray("summary");
            output.addObject().put("type", "function_call").put("namespace", "research_tools")
                    .put("id", "fc_" + turn).put("call_id", "call_" + turn).put("name", tool.name())
                    .put("arguments", JSON.writeValueAsString(tool.arguments())).put("status", "completed");
        }
        return "data: {\"type\":\"response.completed\",\"response\":" + response + "}\n\n";
    }
}
