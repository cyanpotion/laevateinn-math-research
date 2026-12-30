package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexRoundProbeTest;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.researchagent.SyntheticDiscussion;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicDraw;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

/** Inspect each step-zero POST at the local Responses endpoint, after transport serialization. */
@Timeout(60)
final class StudioJournalDrawPayloadTest {
    private static final Path PUBLIC = Path.of("math_research_public");
    private static final String JOURNALS = "docs/research/JOURNAL_POOL.md";
    private static final String ANSWER = """
            {"cutoff":"2026-01-01","candidates":[{"title":"Independent sets in the cube",
            "question":"How many independent sets does the cube graph have?","field":"图论",
            "source":"https://example.org/cube","overlap":"clear","evidence":"第 2 页给出立方图定义。",
            "confidence":"中","decision":"未入选","reason":"需复核","condition":"核对推广",
            "points":[4,4,4,4,4,4,4,4]}]}
            """.strip();

    @TempDir Path home;
    private final ConcurrentLinkedQueue<JsonNode> requests = new ConcurrentLinkedQueue<>();
    private ResearchSession room;
    private UUID owner;

    private void open(StudioExecution.Mode mode, int port) throws Exception {
        var rules = home.resolve(PUBLIC);
        for (String path : new RuleLoader(PUBLIC).snapshot(0, RuleLoader.Role.COORDINATOR).paths()) {
            Files.createDirectories(rules.resolve(path).getParent());
            Files.copy(PUBLIC.resolve(path), rules.resolve(path));
        }
        Path profile = home.resolve("profile");
        new StudioExecution(profile).save(StudioExecution.Feature.DRAW, mode);
        var advisor = SyntheticAdvisor.open(home, profile, port);
        room = new ResearchSession(home, profile, false, advisor);
        room.accounts.refresh.close();
        owner = advisor.addAccount("合成单抽");
        advisor.login(owner);
        assertTrue(advisor.followPriority());
        advisor.seedModels(advisor.profiles().getFirst(), List.of(new Model("gpt-5.4", "Test", List.of("high"))));
        advisor.select("gpt-5.4", "high");
        room.nativeEditor();
        assertTrue(room.execute("press", JSON.createObjectNode().put("id", "pool")).path("ok").asBoolean());
    }

    @AfterEach void close() {
        if (room != null) room.close();
    }

    @Test void directDrawIncludesEveryJournalAndItsPolicyEvidence() throws Exception {
        var fixture = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        fixture.createContext("/v1/responses", this::respond);
        fixture.start();
        try {
            open(StudioExecution.Mode.DIRECT, fixture.getAddress().getPort());
            click("deck_draw");
            click("draw_1");
            room.chatText("图论");
            click("form_confirm");
            assertTrue(room.approval.showing(), () -> room.message);
            assertTrue(requests.isEmpty());
            click("approval_confirm");
            var body = finishDraw();
            assertEquals("required", body.path("tool_choice").textValue());
            verify(body.path("instructions").textValue(), body.at("/input/0/content").textValue());
        } finally {
            fixture.stop(0);
        }
    }

    private void click(String id) {
        var button = room.state().path("controls").valueStream().filter(c -> id.equals(c.path("id").asText()))
                .findFirst().orElseThrow(() -> new AssertionError(id + " " + room.message));
        var point = JSON.createObjectNode().put("x", button.path("x").asInt()).put("y", button.path("y").asInt());
        assertTrue(room.input("ui_click", point).path("ok").asBoolean(), id);
    }

    @Test @EnabledIfSystemProperty(named = "laevateinn.codex.executable", matches = ".+")
    void nativeDrawIncludesEveryJournalAndItsPolicyEvidence() throws Exception {
        open(StudioExecution.Mode.CODEX, 0);
        var accounts = SyntheticAccounts.restore(room.profile, ignored -> SyntheticAccounts.Refresh.OK);
        accounts.select(owner);
        CodexRoundProbeTest.runLocal(home.resolve("native"), accounts.accessToken(owner), true, this::respond, server -> {
            var output = new StudioDraw.Output();
            var models = room.models.snapshot(room, "", 0);
            var search = new StudioCodexDraw(room.advisor, room.network, () -> models.valid(room), output,
                    () -> SyntheticDiscussion.bind(accounts, owner, home.resolve("state"), UUID.randomUUID(),
                            room.notebook.rules(), server, true));
            var draw = new TopicDraw(room.notebook.topics(), owner, room.collection, 1, "图论", Map.of(),
                    room.notebook.topicShelf(), () -> models.valid(room), search, 1);
            assertTrue(requests.isEmpty());
            room.startDraw(1, output, progress -> draw.run(draw.preview(), progress));
            var body = finishDraw();
            assertEquals("developer", body.at("/input/0/role").textValue());
            assertEquals(draw.preview(), body.at("/input/1/content/0/text").textValue());
            verify(body.at("/input/0/content/0/text").textValue(), draw.preview());
        });
    }

    private JsonNode finishDraw() throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (room.drawing() && System.nanoTime() < deadline) {
            room.tick();
            Thread.sleep(10);
        }
        assertFalse(room.drawing(), () -> room.message);
        assertEquals(1, requests.size(), () -> room.message);
        var body = requests.element();
        assertTrue(body.path("tools").valueStream().anyMatch(t -> "web_search".equals(t.path("type").textValue())));
        return body;
    }

    private void verify(String instructions, String input) throws IOException {
        var pool = Files.readString(PUBLIC.resolve(JOURNALS)).replaceFirst("^\uFEFF", "").replace("\r\n", "\n");
        String header = "\n--- " + JOURNALS + " ---\n";
        assertNotNull(instructions);
        assertTrue(instructions.contains(header + pool + "\n"), "Missing or truncated journal table and evidence");
        assertEquals(instructions.indexOf(header), instructions.lastIndexOf(header));
        var titles = Pattern.compile("(?m)\\| (\\d{4}-\\d{3}[0-9X]) \\|$").matcher(pool)
                .results().map(m -> m.group(1)).toList();
        var evidence = Pattern.compile("(?m)^\\| (\\d{4}-\\d{3}[0-9X]) \\|.*$").matcher(pool).results().toList();
        assertTrue(titles.size() >= 135);
        assertEquals(titles.size(), titles.stream().distinct().count());
        assertEquals(titles, evidence.stream().map(row -> row.group(1)).toList());
        for (var row : evidence) {
            for (String link : List.of("[指南](https://", "[费用](https://", "[AI](https://")) {
                assertTrue(row.group().contains(link), () -> row.group(1) + " " + link);
            }
        }
        var context = JSON.readTree(input.lines().toList().getLast());
        assertEquals(1, context.path("count").intValue());
        var batches = room.notebook.topics().batches();
        assertEquals(1, batches.size(), () -> room.message);
        assertEquals(context.path("requestId").textValue(), batches.getFirst().id());
        assertEquals(1, batches.getFirst().cards().size(), () -> room.message);
    }

    private void respond(HttpExchange exchange) throws IOException {
        try (exchange) {
            if (!"POST".equals(exchange.getRequestMethod()) || !"/v1/responses".equals(exchange.getRequestURI().getPath())) {
                exchange.sendResponseHeaders(400, -1);
                return;
            }
            requests.add(JSON.readTree(exchange.getRequestBody()));
            String answer = JSON.writeValueAsString(ANSWER);
            String search = """
                    {"type":"web_search_call","id":"ws_1","status":"completed","action":{"type":"search","query":"cube","sources":[{"type":"url","url":"https://example.org/cube"}]}}""";
            String page = """
                    {"type":"web_search_call","id":"ws_2","status":"completed","action":{"type":"open_page","url":"https://example.org/cube"}}""";
            String message = """
                    {"type":"message","id":"m","role":"assistant","phase":"final_answer","status":"completed","content":[{"type":"output_text","text":%s}]}""".formatted(answer);
            CodexRoundProbeTest.stream(exchange, """
                    data: {"type":"response.created","response":{"id":"resp_test","status":"in_progress"}}

                    data: {"type":"response.output_item.done","output_index":0,"item":%1$s}

                    data: {"type":"response.output_item.done","output_index":1,"item":%2$s}

                    data: {"type":"response.output_item.done","output_index":2,"item":%3$s}

                    data: {"type":"response.completed","response":{"id":"resp_test","status":"completed","output":[%1$s,%2$s,%3$s]}}

                    """.formatted(search, page, message));
        }
    }
}
