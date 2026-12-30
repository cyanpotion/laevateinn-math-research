package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.topics.TopicDraw;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Card;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.awt.Rectangle;
import java.nio.file.Path;
import java.util.List;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

final class StudioSingleTranscriptLayoutTest {
    @Test void transcriptFitsBesideSingleDrawWithoutMovingTheFilteredPoolToolbar(@TempDir Path home) throws Exception {
        try (var room = new ResearchSession(home, home.resolve("profile"), false)) {
            room.screen = ResearchSession.Screen.POOL;
            room.topicFilter = StudioTopicFilter.parse("关键词=Trees");
            room.poolTotal = 9999;
            room.cards = List.of(new Card("a", "Trees", "Count leaves.", "", "", "B", false, false, "",
                    "", "", "", "single"));
            var canvas = new StudioCanvas();
            canvas.paint(room);
            assertNull(canvas.find("draw_transcript"));
            var drawPage = canvas.find("deck_draw");
            assertNotNull(drawPage);
            var toolbar = canvas.frame.getRGB(87, 109, 748, 91, null, 0, 748);

            room.lastDrawTranscript = "单抽实录";
            canvas.paint(room);
            assertArrayEquals(toolbar, canvas.frame.getRGB(87, 109, 748, 91, null, 0, 748));
            assertEquals(drawPage, canvas.find("deck_draw"));
            var replay = canvas.find("draw_transcript");
            assertNotNull(replay);
            assertTrue(replay.nativeOnly());
            var bounds = new Rectangle(replay.x(), replay.y(), replay.w(), replay.h());
            assertTrue(new Rectangle(87, 201, 748, 69).contains(bounds));
            canvas.g = canvas.frame.createGraphics();
            try {
                assertTrue(replay.x() >= 108 + canvas.width("选题卡池", 22) + 12);
                assertTrue(replay.w() >= canvas.width("回看实录", replay.h() / 2) + 18);
            } finally {
                canvas.g.dispose();
            }
            int y = replay.y() + replay.h() / 2;
            assertEquals("draw_transcript", canvas.hit(replay.x() + replay.w() / 2, y));
            assertTrue(drawPage.x() - replay.x() - replay.w() >= 12);
            for (int x = replay.x() + replay.w(); x < drawPage.x(); x++) assertEquals("", canvas.hit(x, y));
            for (var other : canvas.controls) {
                if (other != replay) assertFalse(bounds.intersects(other.x(), other.y(), other.w(), other.h()), other.id());
            }

            room.execute("press", JSON.createObjectNode().put("id", "deck_draw"));
            canvas.paint(room);
            var single = canvas.find("draw_1");
            var history = canvas.find("draw_transcript");
            assertNotNull(single);
            assertTrue(history.nativeOnly());
            assertEquals("draw_transcript", canvas.hit(history.x() + history.w() / 2, history.y() + history.h() / 2));
            room.lastDrawTranscript = "";
            canvas.paint(room);
            assertNull(canvas.find("draw_transcript"));
            assertEquals(single, canvas.find("draw_1"));
        }
    }

    @Test void emptyPoolAllowsReviewOnlyWhenIdle(@TempDir Path home) throws Exception {
        try (var room = new ResearchSession(home, home.resolve("profile"), false)) {
            room.screen = ResearchSession.Screen.POOL;
            room.lastDrawTranscript = "本次单抽未收录题卡。";
            var canvas = new StudioCanvas();
            canvas.paint(room);
            assertNotNull(canvas.find("draw_transcript"));
            room.trash = true;
            canvas.paint(room);
            assertNull(canvas.find("draw_transcript"));
            room.trash = false;
            room.progress = "正在准备";
            canvas.paint(room);
            assertNull(canvas.find("draw_transcript"));
            room.progress = "";
            room.drawWait = new StudioDrawWait(1, System.nanoTime());
            room.drawBackground = true;
            canvas.paint(room);
            assertNull(canvas.find("draw_transcript"));
            assertNotNull(canvas.find("draw_view"));
            room.drawWait = null;
            room.drawBackground = false;
            room.drawResult = new TopicDraw.Result(null, "本次单抽未收录题卡。");
            canvas.paint(room);
            assertNull(canvas.find("draw_transcript"));
            assertNotNull(canvas.find("draw_view"));
        }
    }
}
