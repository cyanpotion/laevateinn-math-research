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

final class StudioBackgroundPoolTest {
    @Test void emptyPoolOffersOnePrivateEntryUntilTheResultIsViewed(@TempDir Path home) throws Exception {
        try (var s = new ResearchSession(home, home.resolve("profile"), false)) {
            var canvas = new StudioCanvas();
            s.screen = ResearchSession.Screen.POOL;
            s.drawWait = new StudioDrawWait(10, System.nanoTime());
            s.drawBackground = true;
            canvas.paint(s);
            var entry = checkEntry(canvas);
            assertNull(canvas.find("weights"));
            assertNull(canvas.find("reveal_replay"));
            assertTrue(canvas.hit(499, 130).isEmpty());
            assertNotNull(canvas.find("add"));
            assertNull(canvas.find("start"));

            s.drawWait = null;
            s.drawBackground = false;
            s.drawResult = new TopicDraw.Result(null, "本次未收录题卡。");
            canvas.paint(s);
            assertEquals(entry, checkEntry(canvas));
            assertTrue(canvas.find("weights").nativeOnly());
            s.progress = "正在处理其他任务";
            canvas.paint(s);
            assertEquals(entry, checkEntry(canvas));

            s.drawResult = null;
            canvas.paint(s);
            assertNull(canvas.find("draw_view"));
            assertNoNewDraw(canvas);
            s.progress = "";
            canvas.paint(s);
            assertNull(canvas.find("draw_view"));
            assertNotNull(canvas.find("deck_draw"));
            s.execute("press", JSON.createObjectNode().put("id", "deck_draw"));
            canvas.paint(s);
            for (var id : List.of("draw_10", "draw_30", "draw_100")) assertTrue(canvas.find(id).nativeOnly(), id);
        }
    }

    @Test void backgroundDrawKeepsExistingCardsAndWritingControlsAccessible(@TempDir Path home) throws Exception {
        try (var s = new ResearchSession(home, home.resolve("profile"), false)) {
            var canvas = new StudioCanvas();
            s.screen = ResearchSession.Screen.POOL;
            s.cards = List.of(new Card("a", "Trees", "Count leaves.", "", "", "A", true, false, "",
                    "", "", "", ""));
            s.poolTotal = 1;
            canvas.paint(s);
            var start = canvas.find("start");
            assertNotNull(start);
            s.drawWait = new StudioDrawWait(30, System.nanoTime());
            s.drawBackground = true;
            s.progress = "正在处理其他任务";
            canvas.paint(s);
            checkEntry(canvas);
            assertNull(canvas.find("weights"));
            assertEquals(start, canvas.find("start"));
            assertEquals("start", canvas.hit(start.x() + start.w() / 2, start.y() + start.h() / 2));
            for (var id : List.of("card_detail", "queue_open", "topic_filter", "card_skins", "add", "trash")) {
                assertNotNull(canvas.find(id), id);
            }
        }
    }

    private static StudioCanvas.Control checkEntry(StudioCanvas canvas) {
        assertNoNewDraw(canvas);
        var entry = canvas.find("draw_view");
        assertNotNull(entry);
        assertTrue(entry.nativeOnly());
        var bounds = new Rectangle(entry.x(), entry.y(), entry.w(), entry.h());
        assertTrue(new Rectangle(87, 201, 748, 69).contains(bounds));
        assertEquals("draw_view", canvas.hit((int) bounds.getCenterX(), (int) bounds.getCenterY()));
        for (var other : canvas.controls) {
            if (other != entry) assertFalse(bounds.intersects(other.x(), other.y(), other.w(), other.h()), other.id());
        }
        return entry;
    }

    private static void assertNoNewDraw(StudioCanvas canvas) {
        for (var id : List.of("draw_10", "draw_30", "draw_100")) assertNull(canvas.find(id), id);
    }
}
