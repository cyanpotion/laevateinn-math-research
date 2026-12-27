package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/** Drive the headless room through its local draw dialogs and open one reviewed card for FullJourneyTest. */
public final class FullJourneyDraw {
    private FullJourneyDraw() { }

    private record Prompt(String text, Consumer<String> accept) { }

    private static String search(String title, String question, String source, int count) {
        var answer = JSON.createObjectNode().put("cutoff", "2026-01-01");
        var rows = answer.putArray("candidates");
        for (int n = 1; n <= count; n++) {
            boolean selected = count == 1 || n == 5;
            var row = rows.addObject().put("title", selected ? title : "Paths of length " + n)
                    .put("question", selected ? question : "How many vertices lie on a path of length " + n + "?")
                    .put("field", "图论").put("source", source).put("overlap", "clear")
                    .put("evidence", "第 1 页只给出树的定义，未比较计数。").put("confidence", "中")
                    .put("decision", "未入选").put("reason", "需复核").put("condition", "核查更强结果");
            for (int i = 0; i < 8; i++) row.withArray("points").add(4);
        }
        var event = JSON.createObjectNode().put("type", "response.completed");
        var output = event.putObject("response").put("status", "completed").putArray("output");
        output.addObject().put("type", "web_search_call").put("status", "completed")
                .putObject("action").put("type", "search").putArray("sources")
                .addObject().put("type", "url").put("url", source);
        output.addObject().put("type", "message").put("role", "assistant").put("status", "completed")
                .putArray("content").addObject().put("type", "output_text").put("text", answer.toString());
        return "data: " + event + "\n\n";
    }

    private static void reply(HttpExchange exchange, String payload) throws IOException {
        try (exchange) {
            byte[] bytes = payload.getBytes(UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }

    private static void press(ResearchSession room, String id) {
        assertTrue(room.execute("press", JSON.createObjectNode().put("id", id)).path("ok").asBoolean(), id);
    }

    public static String start(Path home, Path profile, String title, String question, String source, int count)
            throws Exception {
        var calls = new CopyOnWriteArrayList<JsonNode>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/models", exchange -> reply(exchange, """
                {"models":[{"slug":"gpt-6-astra","display_name":"Test","visibility":"list",
                "supported_reasoning_levels":["xhigh"]}]}
                """));
        server.createContext("/v1/responses", exchange -> {
            calls.add(JSON.readTree(exchange.getRequestBody()));
            reply(exchange, search(title, question, source, count));
        });
        // The loopback server above speaks Responses. Leave the paper default independent of this fixture.
        new StudioExecution(profile).save(StudioExecution.Feature.DRAW, StudioExecution.Mode.DIRECT);
        server.start();
        try (var room = new ResearchSession(home, profile, false,
                SyntheticAdvisor.open(home, profile, server.getAddress().getPort()))) {
            room.accounts.refresh.close();
            var owner = room.advisor.addAccount("合成选题账号");
            room.advisor.login(owner);
            assertTrue(room.advisor.followPriority());
            room.advisor.refreshModels();
            var prompts = new ArrayDeque<Prompt>();
            room.editor = (label, text, accept) -> prompts.add(new Prompt(text, accept));
            press(room, "pool");
            var draw = room.state().path("controls").valueStream()
                    .filter(c -> ("draw_" + count).equals(c.path("id").textValue())).findFirst().orElseThrow();
            assertTrue(draw.path("nativeOnly").asBoolean());
            var point = JSON.createObjectNode().put("x", draw.get("x").intValue()).put("y", draw.get("y").intValue());
            assertTrue(room.input("ui_click", point).path("ok").asBoolean(), () -> room.message);
            prompts.remove().accept().accept("图论中的计数");
            assertEquals(1, prompts.size(), () -> room.message);
            var preview = prompts.remove();
            assertTrue(preview.text().contains("图论中的计数"));
            assertTrue(preview.text().contains("目标 " + count + " 张，已收录 0 张，缺额 " + count + " 张"));
            assertTrue(calls.isEmpty());
            preview.accept().accept(preview.text());
            long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
            while (room.researchInProgress() && System.nanoTime() < end) {
                Thread.sleep(15);
                room.tick();
            }
            assertEquals(1, calls.size(), () -> room.message);
            var request = calls.getFirst();
            assertEquals("web_search", request.at("/tools/0/type").textValue());
            assertEquals("required", request.path("tool_choice").textValue());
            assertEquals(preview.text(), request.at("/input/0/content").textValue());
            var rules = new RuleLoader(home.resolve("math_research_public")).snapshot(0, RuleLoader.Role.COORDINATOR);
            assertTrue(request.path("instructions").asText().contains(rules.text()));
            assertTrue(room.state().path("revealing").asBoolean(), () -> room.message);
            press(room, "reveal_skip");
            assertEquals(count, room.state().path("cards").intValue());
            assertTrue(room.notebook.store().list().isEmpty());
            room.execute("filter_topics", JSON.createObjectNode().put("conditions", "来源=抽取\n关键词=" + title));
            assertEquals(1, room.state().path("cards").intValue());
            press(room, "card_detail");
            press(room, "card_close");
            press(room, "start");
            assertEquals("DESK", room.state().path("screen").textValue());
            assertEquals(question, room.question);
            return room.paper.id();
        } finally {
            server.stop(0);
        }
    }
}
