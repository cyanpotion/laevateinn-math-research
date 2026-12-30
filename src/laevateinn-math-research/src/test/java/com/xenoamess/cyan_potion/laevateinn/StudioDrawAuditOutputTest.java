package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity.Receipt;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicDraw;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Batch;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Card;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

/** Synthetic ten-card requests. No account, provider, or network connection. */
final class StudioDrawAuditOutputTest {
    private static final String BODY = "模型公开候选文字";
    private static final String SEPARATOR = "\n\n模型公开输出\n";
    private static final List<String> ISSUES = IntStream.rangeClosed(1, 17)
            .mapToObj(i -> "T" + i + " 与前作的重合情况待核").toList();

    @Test void aSummaryBetweenTwoHalvesOfASymbolDoesNotLoseTheSymbolOnReplay() {
        var output = new StudioDraw.Output();
        var panel = new StudioDrawWait(1, 0);
        output.accept("题\uD83D");
        output.drawSummary("查文献");
        assertEquals("题", output.drainTo(panel));
        output.accept("\uDD0E末");
        assertEquals("🔎末", output.drainTo(panel));
        String transcript = output.finishTranscript(reviewed(UUID.randomUUID(), 1, List.of()));
        assertTrue(transcript.endsWith("题\n模型摘要  ·  查文献\n🔎末"));
    }

    private static TopicDraw.Result reviewed(UUID id, int count, List<String> issues) {
        var cards = IntStream.range(0, count).mapToObj(i -> new Card(UUID.randomUUID().toString(),
                "已收录题目 " + i, "问题", "图论", "来源", "B", false, false, "", "证据", "依据", "条件",
                id.toString())).toList();
        var batch = new Batch(id.toString(), 10, "图论", "2026-01-01", count + issues.size(), cards,
                issues, "private-folder/topic-review.md", Map.of(), Map.of());
        return new TopicDraw.Result(batch, "实际收录 " + count + " 张。");
    }

    private static String audit(String transcript) {
        int end = transcript.indexOf(SEPARATOR);
        assertTrue(end > 0 && end <= 16_384, () -> "Audit length " + end);
        return transcript.substring(0, end);
    }

    @Test void aLongPublicStreamKeepsAllReasonsAndOnlyTheLocalId(@TempDir Path home) throws Exception {
        var pool = new TopicPool(home, Path.of("math_research_public"));
        var owner = UUID.randomUUID();
        var plan = new TopicDraw(pool, owner, home.resolve("books"), 10, "图论", Map.of(),
                List::of, () -> true, request -> fail("Preview must not send a request"));
        var id = plan.requestId();
        var output = new StudioDraw.Output();
        output.bind(id);
        var trace = new StudioDrawRequest(home, output, false, 10);
        trace.bind(id);
        trace.receipt(new Receipt(id, "req_private", "resp_private", 29));
        String full = "最早的文字" + "字".repeat(65_536) + BODY;
        trace.accept(full);
        trace.finish();
        assertFalse(trace.saveFailed());
        assertEquals("请求编号 " + id, plan.preview().lines().findFirst().orElseThrow());
        assertEquals("请求编号 " + id, output.requestNote().strip());
        String transcript = output.finishTranscript(reviewed(id, 12, ISSUES));
        assertEquals("本机审核  ·  本批登记 29 题，实际收录 12 张。\n请求编号 " + id
                + "  ·  目标 10 张\n" + String.join("\n", ISSUES), audit(transcript));
        assertTrue(transcript.endsWith(SEPARATOR + full));
        for (String text : List.of(plan.preview(), transcript)) {
            for (String hidden : List.of(owner.toString(), "req_private", "resp_private", "private-folder")) {
                assertFalse(text.contains(hidden));
            }
        }
    }

    private static String rejected(UUID id, List<String> issues) {
        var output = new StudioDraw.Output();
        output.accept(BODY);
        String transcript = output.finishTranscript(reviewed(id, 0, issues));
        assertTrue(transcript.endsWith(SEPARATOR + BODY));
        return audit(transcript);
    }

    @Test void interleavedDetailsKeepTheirPlaceAcrossFramesAndInTheUnpaintedTail() {
        var output = new StudioDraw.Output();
        var panel = new StudioDrawWait(1, 0);
        String first = "字".repeat(8191) + "𝒜\n  χ(G)   ";
        String last = "\n正文继续\n第二行。";
        output.accept(first);
        output.searchQuery("paths and cycles");
        output.drawCommentary("先查  χ(G)\n再核对公式。");
        output.accept(last);
        assertEquals("字".repeat(8191), output.drainTo(panel));
        assertEquals(0, panel.detailRevision());
        assertEquals("𝒜\n  χ(G)   " + last, output.drainTo(panel));
        assertEquals(2, panel.detailRevision());
        output.openedPage("https://example.org/graph");
        output.accept("最后一段。");
        String report = output.finishTranscript(reviewed(UUID.randomUUID(), 1, List.of()));
        assertTrue(report.endsWith(SEPARATOR + first + "\n检索词  ·  paths and cycles\n模型说明  ·  先查  χ(G)\n再核对公式。"
                + last + "\n已打开  ·  https://example.org/graph\n最后一段。"));
    }

    @Test void aPublicNoteCanBeReadBackEvenWhenNoFinalAnswerArrives() {
        var output = new StudioDraw.Output();
        output.drawCommentary("正在核对命题。");
        assertTrue(output.finishTranscript(new TopicDraw.Result(null, "连接中断"))
                .endsWith(SEPARATOR + "模型说明  ·  正在核对命题。"));
        assertEquals("", output.finishTranscript());
    }

    @Test void theAuditBudgetIncludesNewlinesAndTheOmissionNotice() {
        var id = UUID.randomUUID();
        String prefix = rejected(id, List.of("T1 原因"));
        prefix = prefix.substring(0, prefix.indexOf("\nT1"));
        String exact = "T1 " + "理".repeat(16_384 - (prefix + "\nT1 ").length());
        assertEquals(prefix + "\n" + exact, rejected(id, List.of(exact)));
        assertEquals(prefix + "\n另有 1 项未收录，完整记录见本批 selection.txt。",
                rejected(id, List.of(exact + "由")));
        String fitsWithoutNotice = "T2 " + "理".repeat(16_384 - (prefix + "\nT1 保留\nT2 ").length());
        String partial = rejected(id, List.of("T1 保留", fitsWithoutNotice, "T3 其余原因"));
        assertTrue(partial.endsWith("\nT1 保留\n另有 2 项未收录，完整记录见本批 selection.txt。"));
    }

    private static void finish(ResearchSession room) throws InterruptedException {
        long deadline = System.nanoTime() + 10_000_000_000L;
        while (room.drawing() && System.nanoTime() < deadline) {
            Thread.sleep(5);
            room.tick();
        }
        assertFalse(room.drawing());
    }

    @ParameterizedTest @ValueSource(ints = {0, 12})
    void localReplayShowsAllSeventeenRejectionsWithoutExposingThemToAutomation(int count, @TempDir Path home)
            throws Exception {
        try (var room = new ResearchSession(home, home.resolve("profile"), false)) {
            room.execute("press", JSON.createObjectNode().put("id", "pool"));
            room.execute("press", JSON.createObjectNode().put("id", "deck_draw"));
            var id = UUID.randomUUID();
            var output = new StudioDraw.Output();
            output.bind(id);
            String full = "首段公开文字" + "中间候选\n".repeat(20_000) + BODY;
            room.startDraw(10, output, progress -> {
                progress.accept("正在检索 10 张 · 请求 " + id);
                output.accept(full);
                return reviewed(id, count, ISSUES);
            });
            byte[] mask = room.screenshot();
            finish(room);
            if (count == 0) {
                assertNull(room.reveal);
                assertEquals("实际收录 0 张。登记 17 题，点「回看实录」查看未收录原因。", room.message);
            } else {
                assertNotNull(room.reveal);
                assertEquals("实际收录 12 张。", room.message);
                room.execute("press", JSON.createObjectNode().put("id", "reveal_skip"));
            }
            assertThrows(IllegalArgumentException.class,
                    () -> room.execute("press", JSON.createObjectNode().put("id", "draw_transcript")));
            var button = room.state().path("controls").findParents("id").stream()
                    .filter(c -> c.path("id").asText().equals("draw_transcript")).findFirst().orElseThrow();
            assertTrue(button.path("nativeOnly").asBoolean());
            var point = JSON.createObjectNode().put("x", button.path("x").asInt()).put("y", button.path("y").asInt());
            assertTrue(room.input("ui_click", point).path("ok").asBoolean());
            assertEquals("灵感实录", room.reportTitle);
            assertTrue(audit(room.report).endsWith("\n" + String.join("\n", ISSUES)));
            assertTrue(room.report.endsWith(full));
            assertArrayEquals(mask, room.screenshot());
            for (String hidden : List.of(id.toString(), "首段公开文字", BODY, ISSUES.getLast())) {
                assertFalse(room.state().toString().contains(hidden));
            }
        }
    }

    @Test void aReservedRequestWithoutACompletedReviewIsNotAZeroCardResult(@TempDir Path home) throws Exception {
        var profile = home.resolve("profile");
        var output = new StudioDraw.Output();
        var pool = new TopicPool(profile, Path.of("math_research_public"));
        var draw = new TopicDraw(pool, UUID.randomUUID(), home.resolve("books"), 10, "图论", Map.of(),
                List::of, () -> true, request -> {
                    output.accept(BODY);
                    throw new IOException("resp_private");
                });
        output.bind(draw.requestId());
        try (var room = new ResearchSession(home, profile, false)) {
            room.execute("press", JSON.createObjectNode().put("id", "pool"));
            room.startDraw(10, output, progress -> draw.run(draw.preview(), progress));
            finish(room);
            assertNull(room.reveal);
            assertTrue(room.message.startsWith("本次没有完整审核记录。"), room.message);
            assertTrue(room.message.endsWith("请求编号 " + draw.requestId()));
            assertFalse(room.message.contains("实际收录"));
            assertFalse(room.message.contains("resp_private"));
            assertEquals("本机审核  ·  本次没有完整审核记录。 请求编号 " + draw.requestId(),
                    audit(room.lastDrawTranscript));
            assertTrue(pool.batches().isEmpty());
        }
    }

    @Test void noCandidatesAndADisconnectedRequestHaveDifferentOutcomes(@TempDir Path home) throws Exception {
        try (var room = new ResearchSession(home, home.resolve("profile"), false)) {
            room.execute("press", JSON.createObjectNode().put("id", "pool"));
            var empty = new StudioDraw.Output();
            empty.accept("{\"candidates\":[]}");
            room.startDraw(10, empty, ignored -> reviewed(UUID.randomUUID(), 0, List.of()));
            finish(room);
            assertNull(room.reveal);
            assertEquals("实际收录 0 张。本次没有返回候选题。", room.message);
            assertTrue(audit(room.lastDrawTranscript).contains("本批登记 0 题，实际收录 0 张。"));

            for (boolean partial : List.of(true, false)) {
                var id = UUID.randomUUID();
                var output = new StudioDraw.Output();
                output.bind(id);
                room.startDraw(10, output, ignored -> {
                    if (partial) output.accept(BODY);
                    throw new IOException("req_private");
                });
                finish(room);
                assertNull(room.reveal);
                assertTrue(room.message.endsWith("请求编号 " + id));
                assertFalse(room.message.contains("实际收录"));
                assertFalse(room.message.contains("req_private"));
                assertEquals(partial, room.canReadDrawTranscript());
                if (partial) assertEquals("本机审核  ·  本次没有完整审核记录。 请求编号 " + id,
                        audit(room.lastDrawTranscript));
                else assertEquals("", room.lastDrawTranscript);
            }
        }
    }
}
