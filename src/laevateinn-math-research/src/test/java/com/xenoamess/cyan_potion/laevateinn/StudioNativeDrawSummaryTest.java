package com.xenoamess.cyan_potion.laevateinn;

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

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/** The bundled app-server translates a loopback Responses stream into desktop draw events. */
@EnabledIfSystemProperty(named = "laevateinn.codex.executable", matches = ".+")
@Timeout(60)
final class StudioNativeDrawSummaryTest {
    private static final String PAGE = "https://example.org/cycle";
    private static final String ANSWER = "{\"cutoff\":\"2026-01-01\",\"candidates\":[]}";
    private static final String START = """
            data: {"type":"response.created","response":{"id":"resp_test","status":"in_progress"}}

            data: {"type":"response.output_item.added","output_index":0,"item":{"id":"rs_test","type":"reasoning","summary":[]}}

            data: {"type":"response.reasoning_summary_part.added","item_id":"rs_test","output_index":0,"summary_index":0,"part":{"type":"summary_text","text":""}}

            data: {"type":"response.reasoning_summary_text.delta","item_id":"rs_test","output_index":0,"summary_index":0,"delta":"核对"}

            data: {"type":"response.reasoning_summary_text.delta","item_id":"rs_test","output_index":0,"summary_index":0,"delta":"环的定义。"}

            data: {"type":"response.reasoning_summary_part.added","item_id":"rs_test","output_index":0,"summary_index":1,"part":{"type":"summary_text","text":""}}

            """;
    private static final String DONE = """
            data: {"type":"response.reasoning_summary_text.delta","item_id":"rs_test","output_index":0,"summary_index":1,"delta":"查找原文。"}

            data: {"type":"response.output_item.done","output_index":0,"item":{"type":"reasoning","id":"rs_test","summary":[{"type":"summary_text","text":"核对环的定义。"},{"type":"summary_text","text":"查找原文。"}],"content":[{"type":"reasoning_text","text":"private_fixture"}],"encrypted_content":"opaque_fixture"}}

            """;

    private static final String FINISH = """
            data: {"type":"response.output_item.added","output_index":1,"item":{"type":"web_search_call","id":"ws_test","status":"in_progress"}}

            data: {"type":"response.web_search_call.completed","output_index":1,"item_id":"ws_test"}

            data: {"type":"response.output_item.done","output_index":1,"item":{"type":"web_search_call","id":"ws_test","status":"completed","action":{"type":"open_page","url":"%s"}}}

            data: {"type":"response.output_item.added","output_index":2,"item":{"type":"message","id":"msg_test","role":"assistant","phase":"final_answer","content":[]}}

            data: {"type":"response.output_text.delta","item_id":"msg_test","output_index":2,"content_index":0,"delta":%s}

            data: {"type":"response.output_item.done","output_index":2,"item":{"type":"message","id":"msg_test","role":"assistant","phase":"final_answer","content":[{"type":"output_text","text":%s}]}}

            data: {"type":"response.completed","response":{"id":"resp_test","status":"completed","output":[],"usage":{"input_tokens":11,"output_tokens":7,"total_tokens":18}}}

            """;

    private static void send(HttpExchange post, String events) throws IOException {
        post.getResponseBody().write(events.getBytes(UTF_8));
        post.getResponseBody().flush();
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

    // The title, timestamps and other panels may repaint while waiting. Compare just the event rows.
    private static int[] transcript(ResearchSession room) {
        return room.render().getRGB(88, 263, 727, 288, null, 0, 727);
    }

    @Test void nativeSummaryAppearsBeforeTheAnswerAndReplaysEachSectionOnce(@TempDir Path home) throws Exception {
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
                        room.notebook.topicShelf(), () -> true, search, 1);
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
                try (var post = posts.poll(15, TimeUnit.SECONDS)) {
                    assertNotNull(post, () -> room.message);
                    var request = JSON.readTree(post.getRequestBody());
                    assertEquals("auto", request.at("/reasoning/summary").textValue());
                    await(room, () -> room.drawStatus().contains("服务已受理"));
                    var before = transcript(room);
                    // The second section starts while the same reasoning item is still open.
                    CodexRoundProbeTest.stream(post, START);
                    await(room, () -> room.drawStatus().contains("收到公开进展"));
                    var first = transcript(room);
                    assertFalse(Arrays.equals(before, first));
                    assertFalse(room.state().toString().contains("draw_text"));
                    send(post, DONE);
                    await(room, () -> !Arrays.equals(first, transcript(room)));
                    assertArrayEquals(masked, room.screenshot());
                    assertFalse(room.state().toString().contains("核对环的定义"));
                    assertFalse(room.state().toString().contains("draw_text"));
                    String text = JSON.writeValueAsString(ANSWER);
                    send(post, FINISH.formatted(PAGE, text, text));
                }
                await(room, () -> room.drawWait == null);
                assertTrue(posts.isEmpty());
                assertEquals(List.of(PAGE), trace.searchSources(), () -> room.message);
                click(room, "draw_transcript");
                var details = room.report.lines().filter(line -> line.startsWith("模型摘要")).toList();
                assertEquals(List.of("模型摘要  ·  核对环的定义。", "模型摘要  ·  查找原文。"), details);
                assertTrue(room.report.indexOf(details.getLast()) < room.report.indexOf(ANSWER));
                assertEquals(room.report.indexOf(ANSWER), room.report.lastIndexOf(ANSWER));
                assertFalse(room.report.contains("private_fixture") || room.report.contains("opaque_fixture"));
            });
        }
    }
}
