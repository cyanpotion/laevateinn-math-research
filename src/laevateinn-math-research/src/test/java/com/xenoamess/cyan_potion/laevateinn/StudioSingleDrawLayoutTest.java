package com.xenoamess.cyan_potion.laevateinn;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

class StudioSingleDrawLayoutTest {
    @Test void singleDrawHasItsOwnNativeHitAreaOnlyInTheIdlePool(@TempDir Path home) throws Exception {
        try (var room = new ResearchSession(home, home.resolve("profile"), false)) {
            room.execute("press", JSON.createObjectNode().put("id", "pool"));
            room.execute("press", JSON.createObjectNode().put("id", "deck_draw"));
            var canvas = new StudioCanvas();
            canvas.paint(room);
            var single = canvas.find("draw_1");
            assertNotNull(single);
            assertTrue(single.nativeOnly());
            canvas.g = canvas.frame.createGraphics();
            try {
                assertTrue(single.x() >= 88 + canvas.width("联网抽取论文题目", 26) + 12);
                assertTrue(single.w() >= canvas.width("单抽", single.h() / 2) + 18);
            } finally {
                canvas.g.dispose();
            }
            int centerY = single.y() + single.h() / 2;
            assertEquals("draw_1", canvas.hit(single.x() + single.w() / 2, centerY));
            for (int gap = 0; gap < 12; gap++) {
                assertEquals("", canvas.hit(single.x() + single.w() + gap, centerY));
            }

            room.execute("press", JSON.createObjectNode().put("id", "draw_pool_back"));
            room.execute("press", JSON.createObjectNode().put("id", "deck_tab_trash"));
            canvas.paint(room);
            assertNull(canvas.find("draw_1"));
            room.execute("press", JSON.createObjectNode().put("id", "deck_draw"));
            room.progress = "正在准备";
            canvas.paint(room);
            assertNull(canvas.find("draw_1"));
            room.progress = "";
            room.drawWait = new StudioDrawWait(1, System.nanoTime());
            room.drawBackground = true;
            canvas.paint(room);
            assertNull(canvas.find("draw_1"));
        }
    }
}
