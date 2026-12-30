package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.topics.TopicDraw;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

final class StudioDrawHistoryNavigationTest {
    private static void click(ResearchSession room, String id) {
        var button = room.state().path("controls").valueStream().filter(c -> id.equals(c.path("id").asText()))
                .findFirst().orElseThrow();
        assertTrue(button.path("nativeOnly").asBoolean(), id);
        var at = JSON.createObjectNode().put("x", button.path("x").asInt()).put("y", button.path("y").asInt());
        assertTrue(room.input("ui_click", at).path("ok").asBoolean(), id);
    }

    private static void key(ResearchSession room, String key) {
        assertTrue(room.input("ui_key", JSON.createObjectNode().put("key", key)).path("ok").asBoolean(), key);
    }

    private static int[] rows(BufferedImage frame) {
        // Include all ten rows and their labels. The clock and scroll thumb change as text arrives.
        return frame.getRGB(88, 263, 727, 288, null, 0, 727);
    }

    // Compare every page to a fresh timeline built from the complete public entries in one pass.
    private static void checkHistory(ResearchSession room, String... entries) throws IOException {
        var reference = new StudioDrawWait(1, 0);
        reference.press("draw_live");
        // This sample alternates paragraphs of answer text with labelled public events.
        for (int i = 0; i < entries.length; i++) {
            if (i % 2 == 0) reference.append(entries[i]);
            else reference.detail(entries[i]);
        }
        var canvas = new StudioCanvas();
        canvas.g = canvas.frame.createGraphics();
        try {
            canvas.g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            canvas.g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            reference.paint(canvas, room, 0);
            assertArrayEquals(rows(canvas.frame), rows(room.render()), "End must follow subsequent output");
            key(room, "HOME");
            reference.scroll(Double.MAX_VALUE);
            for (int page = 1; ; page++) {
                reference.paint(canvas, room, 0);
                assertArrayEquals(rows(canvas.frame), rows(room.render()), "Timeline page " + page);
                if (canvas.find("draw_latest") == null) break;
                key(room, "PAGE_DOWN");
                reference.scroll(-3);
            }
        } finally {
            canvas.g.dispose();
        }
    }

    @Test @Timeout(30)
    void readingInsideAWrappedQuerySurvivesVisibleAndHiddenUpdatesUntilEnd(@TempDir Path home) throws Exception {
        String intro = "从简单图开始。🔎\n\nA walk may repeat vertices.";
        String query = IntStream.rangeClosed(1, 120).mapToObj(i -> "路径 graph G" + i + " 的界")
                .collect(Collectors.joining(" "));
        String first = "首段结果 𝔾\n令 n ≥ 2。\nPaths and cycles.";
        String summary = "核对边界条件。🧭\n\n    Compare ∑ d(v) with 2|E|.";
        String second = "第二段结果\n\n对任意 v ∈ V，记 d(v) 为其度数。";
        String later = "二分图 Kₘ,ₙ extremal examples";
        String hidden = "动画期间\n    Every tree is bipartite. 🌳";
        String note = "接下来检查 English references。";
        String background = "后台补记\n\n最后比较小图。✨";
        String tail = "\nEnd 后到达的新行 ∀ x ∈ ℝ。";
        var finish = new CountDownLatch(1);
        var output = new StudioDraw.Output();
        try (var room = new ResearchSession(home, home.resolve("player"), false)) {
            room.execute("press", JSON.createObjectNode().put("id", "pool"));
            room.execute("press", JSON.createObjectNode().put("id", "deck_draw"));
            room.startDraw(1, output, progress -> {
                finish.await();
                return new TopicDraw.Result(null, "离线样本已结束。");
            });
            output.accept(intro);
            output.searchQuery(query);
            output.accept(first);
            room.tick();
            click(room, "draw_live");
            var bottom = rows(room.render());
            room.chatWheel(3);
            var anchor = rows(room.render());
            assertFalse(Arrays.equals(bottom, anchor));

            output.drawSummary(summary);
            output.accept(second);
            room.tick();
            assertArrayEquals(anchor, rows(room.render()));
            output.searchQuery(later);
            room.tick();
            assertArrayEquals(anchor, rows(room.render()));
            click(room, "draw_animation");
            output.accept(hidden);
            room.tick();
            click(room, "draw_live");
            assertArrayEquals(anchor, rows(room.render()));
            click(room, "draw_background");
            output.drawCommentary(note);
            output.accept(background);
            room.tick();
            click(room, "draw_view");
            assertArrayEquals(anchor, rows(room.render()));

            key(room, "END");
            var caughtUp = rows(room.render());
            assertFalse(Arrays.equals(anchor, caughtUp));
            output.accept(tail);
            room.tick();
            assertFalse(Arrays.equals(caughtUp, rows(room.render())));
            String[] entries = {intro, "检索词  ·  " + query, first, "模型摘要  ·  " + summary, second,
                    "检索词  ·  " + later, hidden, "模型说明  ·  " + note, background + tail};
            checkHistory(room, entries);

            finish.countDown();
            while (room.drawWait != null) {
                Thread.sleep(5);
                room.tick();
            }
            click(room, "draw_transcript");
            var report = room.report.split("\n\n模型公开输出\n", 2);
            assertEquals(2, report.length);
            assertEquals(String.join("\n", entries), report[1]);
        }
    }
}
