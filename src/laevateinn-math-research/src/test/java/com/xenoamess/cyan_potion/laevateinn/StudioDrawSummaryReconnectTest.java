package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpExchange;
import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexRoundProbeTest;
import com.xenoamess.cyan_potion.laevateinn.researchagent.SyntheticDiscussion;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicDraw;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import java.awt.RenderingHints;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/** Real Codex 0.180.0 retries one draw after a loopback EOF. Both attempts reuse every item ID. */
@EnabledIfSystemProperty(named = "laevateinn.codex.executable", matches = ".+")
@Timeout(60)
final class StudioDrawSummaryReconnectTest {
    private static final String OLD = "https://example.org/tree";
    private static final String PAGE = "https://example.org/cycle";
    private static final String PARTIAL = "{\"cutoff\":\"2026-01-01\",\"candidates\":[{\"title\":\"Unfinished tree";
    private static final String ANSWER = """
            {"cutoff":"2026-01-01","candidates":[{"title":"Cycles in a cube",
            "question":"How many cycles does the cube graph have?","field":"图论","source":"%s",
            "overlap":"clear","evidence":"第 2 页只给出立方图的定义。","confidence":"中","decision":"未入选",
            "reason":"需复核","condition":"核对推广","points":[4,4,4,4,4,4,4,4]}]}
            """.formatted(PAGE).strip();

    private static String stream(String summary, String query, String page, String draft) throws IOException {
        return """
                data: {"type":"response.created","response":{"id":"resp_test","status":"in_progress"}}

                data: {"type":"response.output_item.added","output_index":0,"item":{"id":"rs","type":"reasoning","summary":[]}}

                data: {"type":"response.reasoning_summary_text.delta","item_id":"rs","output_index":0,"summary_index":0,"delta":"%1$s"}

                data: {"type":"response.output_item.done","output_index":0,"item":{"type":"reasoning","id":"rs","summary":[{"type":"summary_text","text":"%1$s"}]}}

                data: {"type":"response.output_item.added","output_index":1,"item":{"type":"web_search_call","id":"ws_query","status":"in_progress"}}

                data: {"type":"response.output_item.done","output_index":1,"item":{"type":"web_search_call","id":"ws_query","status":"completed","action":{"type":"search","query":"%2$s"}}}

                data: {"type":"response.output_item.added","output_index":2,"item":{"type":"web_search_call","id":"ws_page","status":"in_progress"}}

                data: {"type":"response.output_item.done","output_index":2,"item":{"type":"web_search_call","id":"ws_page","status":"completed","action":{"type":"open_page","url":"%3$s"}}}

                data: {"type":"response.output_item.added","output_index":3,"item":{"type":"message","id":"msg","role":"assistant","phase":"final_answer","content":[]}}

                data: {"type":"response.output_text.delta","item_id":"msg","output_index":3,"content_index":0,"delta":%4$s}

                """.formatted(summary, query, page, JSON.writeValueAsString(draft));
    }

    private static final String FINISH = """
            data: {"type":"response.output_item.done","output_index":3,"item":{"type":"message","id":"msg","role":"assistant","phase":"final_answer","content":[{"type":"output_text","text":%s}]}}

            data: {"type":"response.completed","response":{"id":"resp_test","status":"completed","output":[],"usage":{"input_tokens":11,"output_tokens":7,"total_tokens":18}}}

            """;

    private static boolean has(ResearchSession room, String id) {
        return room.state().path("controls").valueStream().anyMatch(c -> id.equals(c.path("id").asText()));
    }

    private static void await(ResearchSession room, BooleanSupplier ready) throws InterruptedException {
        while (!ready.getAsBoolean()) {
            assertNotNull(room.drawWait, () -> room.message);
            Thread.sleep(5);
            room.tick();
        }
    }

    private static void click(ResearchSession room, String id) {
        var control = room.state().path("controls").valueStream().filter(c -> id.equals(c.path("id").asText()))
                .findFirst().orElseThrow();
        assertTrue(control.path("nativeOnly").asBoolean());
        var at = JSON.createObjectNode().put("x", control.path("x").asInt()).put("y", control.path("y").asInt());
        assertTrue(room.input("ui_click", at).path("ok").asBoolean());
    }

    // The answer-only view should match a clean panel fed only the new answer. This also catches
    // stale rows that don't make it into the saved card or the final text transcript.
    private static void assertOnlyAnswer(ResearchSession room) throws IOException {
        var expected = new StudioDrawWait(1, 0);
        expected.press("draw_live");
        expected.append(ANSWER);
        expected.press("draw_text");
        var canvas = new StudioCanvas();
        canvas.g = canvas.frame.createGraphics();
        try {
            canvas.g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            canvas.g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            expected.paint(canvas, room, 0);
            assertArrayEquals(canvas.frame.getRGB(88, 263, 727, 288, null, 0, 727),
                    room.render().getRGB(88, 263, 727, 288, null, 0, 727));
        } finally {
            canvas.g.dispose();
        }
    }

    @Test void onlyTheResumedAttemptSuppliesDraftAndPageEvidence(@TempDir Path home) throws Exception {
        var rules = Files.createDirectory(home.resolve("math_research_public"));
        Files.createDirectory(rules.resolve("analysis"));
        String scorer = "analysis/review_topics.py";
        Files.copy(Path.of("math_research_public", scorer), rules.resolve(scorer));
        Files.writeString(rules.resolve("draw.md"), "Check a synthetic cycle.");
        Files.writeString(rules.resolve("rules.json"), """
                {"format":1,"name":"math_research_public","common":[],"steps":{"0":["draw.md","analysis/review_topics.py"]}}
                """);
        var profile = home.resolve("profile");
        var advisor = SyntheticAdvisor.open(home, profile, 0);
        try (var room = new ResearchSession(home, profile, false, advisor)) {
            room.accounts.refresh.close();
            var owner = advisor.addAccount("合成单抽");
            advisor.login(owner);
            var accounts = SyntheticAccounts.restore(profile, ignored -> SyntheticAccounts.Refresh.OK);
            accounts.select(owner);
            room.execute("press", JSON.createObjectNode().put("id", "pool"));
            room.execute("press", JSON.createObjectNode().put("id", "deck_draw"));
            var posts = new LinkedBlockingQueue<HttpExchange>();
            CodexRoundProbeTest.runLocal(home.resolve("native"), accounts.accessToken(owner), true, posts::add, server -> {
                var output = new StudioDraw.Output();
                var trace = new StudioDrawRequest(profile, output, true, 1);
                var search = new StudioCodexDraw(advisor, room.network, () -> true, trace, () ->
                        SyntheticDiscussion.bind(accounts, owner, home.resolve("state"), trace.clientRequestId(),
                                room.notebook.rules(), server, true));
                var plan = new TopicDraw(room.notebook.topics(), owner, room.collection, 1, "图论", Map.of(),
                        room.notebook.topicShelf(), () -> true, search, 1, null,
                        () -> new TopicDraw.Sources(trace.searchSources(), trace.searchReferences()));
                trace.bind(plan.requestId());
                output.bind(plan.requestId(), true);
                room.startDraw(1, output, progress -> {
                    try {
                        return plan.run(plan.preview(), progress);
                    } finally {
                        trace.finish();
                    }
                });
                click(room, "draw_live");
                var masked = room.screenshot();
                var panel = room.drawWait;
                JsonNode original;
                try (var first = posts.poll(15, TimeUnit.SECONDS)) {
                    assertNotNull(first, () -> room.message);
                    original = JSON.readTree(first.getRequestBody()).path("input");
                    CodexRoundProbeTest.stream(first, stream("先核对树。", "tree counts", OLD, PARTIAL));
                    await(room, () -> has(room, "draw_text"));
                    click(room, "draw_text");
                    // End the connection with a partial answer, without response.completed.
                }
                try (var retry = posts.poll(15, TimeUnit.SECONDS)) {
                    assertNotNull(retry, () -> room.message);
                    var input = JSON.readTree(retry.getRequestBody()).path("input");
                    // Codex retains completed items in the retry context. Only a fresh page receipt
                    // and answer can establish the resumed draw’s evidence and result.
                    int start = original.size();
                    assertEquals(start + 3, input.size());
                    for (int i = 0; i < start; i++) assertEquals(original.get(i), input.get(i));
                    assertEquals("先核对树。", input.get(start).at("/summary/0/text").textValue());
                    assertEquals("tree counts", input.get(start + 1).at("/action/query").textValue());
                    assertEquals(OLD, input.get(start + 2).at("/action/url").textValue());
                    assertFalse(input.toString().contains("Unfinished tree"));
                    await(room, () -> !has(room, "draw_events"));
                    assertSame(panel, room.drawWait);
                    assertFalse(has(room, "draw_text"));
                    assertTrue(room.notebook.topics().batches().isEmpty());
                    CodexRoundProbeTest.stream(retry, stream("改查环。", "cycle counts", PAGE, ANSWER));
                    await(room, () -> has(room, "draw_text"));
                    click(room, "draw_text");
                    assertOnlyAnswer(room);
                    assertArrayEquals(masked, room.screenshot());
                    retry.getResponseBody().write(FINISH.formatted(JSON.writeValueAsString(ANSWER)).getBytes(UTF_8));
                }
                await(room, () -> room.drawWait == null);
                assertTrue(posts.isEmpty());
                assertEquals(List.of(PAGE), trace.searchSources(), () -> room.message);
                var batch = room.notebook.topics().latestReveal().orElseThrow();
                assertEquals(List.of(batch), room.notebook.topics().batches());
                assertEquals(plan.requestId().toString(), batch.id());
                assertEquals(1, batch.cards().size());
                assertEquals("Cycles in a cube", batch.cards().getFirst().title());
                assertEquals(PAGE, batch.cards().getFirst().source());
                var sources = Path.of(batch.report()).resolveSibling("search-sources.json");
                assertEquals(new TopicDraw.Sources(List.of(PAGE), List.of()),
                        JSON.readValue(sources.toFile(), TopicDraw.Sources.class));
                room.execute("press", JSON.createObjectNode().put("id", "reveal_skip"));
                click(room, "draw_transcript");

                var attempts = room.report.split("【重连，上一次尝试到此结束，未计入审核】", -1);
                assertEquals(2, attempts.length);
                assertTrue(attempts[0].contains("【已中断，以下片段仅供回看】"));
                assertTrue(attempts[0].endsWith(PARTIAL + "\n"));
                assertEquals(List.of("模型摘要  ·  先核对树。", "检索词  ·  tree counts", "已打开  ·  " + OLD),
                        attempts[0].lines().filter(line -> line.startsWith("模型摘要") || line.startsWith("检索词")
                                || line.startsWith("已打开")).toList());
                assertEquals("\n模型摘要  ·  改查环。\n检索词  ·  cycle counts\n已打开  ·  " + PAGE + "\n" + ANSWER, attempts[1]);
            });
        }
    }
}
