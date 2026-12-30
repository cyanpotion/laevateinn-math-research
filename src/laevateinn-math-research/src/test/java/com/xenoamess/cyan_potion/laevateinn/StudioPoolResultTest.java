package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.topics.TopicDraw;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Batch;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Card;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.awt.Color;
import java.awt.RenderingHints;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

final class StudioPoolResultTest {
    @ParameterizedTest
    @CsvSource({"1,0,1,0", "10,0,0,0", "10,0,0,8", "10,0,4,7", "10,5,2,1", "10,10,1,2",
            "10,8,0,0", "10,12,0,0", "100,100,0,0"})
    void completedDrawPaintsEveryCountAndAction(int target, int admitted, int pending, int rejected,
                                                @TempDir Path home) throws Exception {
        int returned = admitted + pending + rejected;
        var cards = IntStream.range(0, returned).mapToObj(i -> new Card("id" + i, "题目 " + i,
                "问题", "图论", "", i < admitted ? "B" : i < admitted + pending ? "待核" : "F",
                false, false, "", "", "", "", "batch")).toList();
        var batch = new Batch("batch", target, "", "2026-12-30", returned, cards.subList(0, admitted),
                List.of(), "", Map.of(), Map.of(), cards.subList(admitted, returned));
        try (var room = new ResearchSession(home, home.resolve("profile"), false)) {
            room.execute("press", JSON.createObjectNode().put("id", "pool"));
            var output = new StudioDraw.Output();
            room.startDraw(target, output, ignored -> {
                output.accept("合成正文");
                return new TopicDraw.Result(batch, "实际收录 " + admitted + " 张。");
            });
            long deadline = System.nanoTime() + 10_000_000_000L;
            while (room.drawing() && System.nanoTime() < deadline) {
                Thread.sleep(5);
                room.tick();
            }
            assertFalse(room.drawing());
            if (returned > 0) room.execute("press", JSON.createObjectNode().put("id", "reveal_skip"));
            String message = room.message;
            assertTrue(message.contains("实际收录 " + admitted + " 张。"), message);
            if (returned == 0) assertTrue(message.contains("没有返回候选题"), message);
            else if (returned == admitted) assertTrue(message.contains("全部入池"), message);
            else assertTrue(message.contains(returned + " 题"), message);
            assertEquals(pending > 0, message.contains("待核 " + pending + " 张"), message);
            assertEquals(pending > 0, message.contains("继续核查"), message);
            assertEquals(rejected > 0, message.contains("F 废牌 " + rejected + " 张"), message);
            assertEquals(rejected > 0, message.contains("捞回"), message);
            if (admitted == 0 && returned > 0) assertTrue(message.endsWith("点「回看实录」查看未收录原因。"));
            assertRendered(room);
        }
    }

    @Test void longMixedResultKeepsTheLastActionAndReceiptWarning(@TempDir Path home) throws Exception {
        try (var room = new ResearchSession(home, home.resolve("profile"), false)) {
            room.execute("press", JSON.createObjectNode().put("id", "pool"));
            room.message = "实际收录 0 张。服务回执或终止记录未能保存。待核 125 张，点「待核」可继续核查。"
                    + "F 废牌 103 张，可查看和捞回。登记 228 题，点「回看实录」查看未收录原因。";
            assertRendered(room);
        }
    }

    // Draw the reference without wrapping or ellipses so a correct stored message alone can't pass.
    private static void assertRendered(ResearchSession room) throws Exception {
        var canvas = new StudioCanvas();
        canvas.paint(room);
        int[] actual = canvas.frame.getRGB(228, 770, 930, 100, null, 0, 930);
        String message = room.message;
        room.message = "";
        canvas.paint(room);
        canvas.g = canvas.frame.createGraphics();
        try {
            canvas.g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            var rows = StudioPool.notice(message, canvas.metrics(21), 854).lines().toList();
            assertEquals(message, String.join("", rows));
            assertTrue(rows.size() <= 3);
            int y = 827 - (rows.size() - 1) * 14;
            for (var line : rows) {
                assertTrue(canvas.width(line, 21) <= 854, line);
                canvas.text(line, 241, y, 21, new Color(0xFFF7E2));
                y += 28;
            }
            assertArrayEquals(canvas.frame.getRGB(228, 770, 930, 100, null, 0, 930), actual, message);
        } finally {
            canvas.g.dispose();
        }
    }
}
