package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.topics.TopicDraw;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;

import static com.xenoamess.cyan_potion.laevateinn.StudioDrawPool.MIXED;
import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

final class StudioDrawBannerTest {
    @Test void allNinePoolsHaveTheirOwnThemeAndUseTheCanonicalCast() {
        assertEquals(List.of("综合数学", "代数战棋", "数论星图", "分析协奏曲", "几何茶会",
                        "组合灯会", "概率之夜", "逻辑书塔", "应用数学号"),
                Arrays.stream(StudioDrawPool.values()).map(StudioDrawBanner::theme).toList());
        for (var pool : StudioDrawPool.values()) {
            assertTrue(StudioDrawBanner.theme(pool).startsWith(pool.label.split("与")[0]), pool.label);
        }
        for (var subject : StudioDrawSubject.values()) {
            assertEquals(StudioDrawCast.name(subject), StudioDrawBanner.name(subject));
        }
    }

    @Test void themedScenesKeepTheWholeFaceBandClearAndDoNotRequestIndividualPortraits() {
        var scene = new BufferedImage(1600, 900, BufferedImage.TYPE_INT_RGB);
        var source = scene.createGraphics();
        try {
            source.setColor(Color.GREEN);
            source.fillRect(560, 108, 1040, 342);
        } finally {
            source.dispose();
        }
        var frame = new BufferedImage(1440, 900, BufferedImage.TYPE_INT_RGB);
        var g = frame.createGraphics();
        try {
            StudioDrawBanner.scene(g, StudioDrawPool.GEOMETRY, scene, subject -> fail(subject.name()));
            for (int x : new int[]{517, 760, 1160, 1398}) {
                for (int y : new int[]{196, 348, 485}) {
                    assertEquals(Color.GREEN.getRGB(), frame.getRGB(x, y), x + ", " + y);
                }
            }
        } finally {
            g.dispose();
        }
    }

    @Test void theLeftmostMusicianStaysOutsideTheCaptionShade() {
        var scene = new BufferedImage(1672, 941, BufferedImage.TYPE_INT_RGB);
        var source = scene.createGraphics();
        try {
            source.setColor(Color.GREEN);
            source.fillRect(405, 435, 75, 55);
        } finally {
            source.dispose();
        }
        var frame = new BufferedImage(1440, 900, BufferedImage.TYPE_INT_RGB);
        var g = frame.createGraphics();
        try {
            StudioDrawBanner.scene(g, StudioDrawPool.ANALYSIS, scene, subject -> fail(subject.name()));
            assertEquals(Color.GREEN.getRGB(), frame.getRGB(530, 420));
            assertEquals(Color.GREEN.getRGB(), frame.getRGB(563, 420));
        } finally {
            g.dispose();
        }
    }

    @Test void observatoryShowsEveryCentralSquareOnceInFourRowsWithCircularMasks() {
        var seen = EnumSet.noneOf(StudioDrawSubject.class);
        var frame = new BufferedImage(1440, 900, BufferedImage.TYPE_INT_RGB);
        var g = frame.createGraphics();
        try {
            StudioDrawBanner.scene(g, MIXED, null, subject -> {
                assertTrue(seen.add(subject));
                var source = new BufferedImage(160, 80, BufferedImage.TYPE_INT_RGB);
                var art = source.createGraphics();
                try {
                    art.setColor(Color.MAGENTA);
                    art.fillRect(0, 0, 160, 80);
                    art.setColor(new Color(0x33cc00 + subject.ordinal()));
                    art.fillRect(40, 0, 80, 80);
                } finally {
                    art.dispose();
                }
                return source;
            });
        } finally {
            g.dispose();
        }
        assertEquals(EnumSet.allOf(StudioDrawSubject.class), seen);
        assertEquals(32, seen.size());
        int[] firstRow = {207, 195, 187, 183, 183, 187, 195, 207};
        for (int i = 0; i < seen.size(); i++) {
            int x = 558 + 102 * (i % 8), y = firstRow[i % 8] + 102 * (i / 8);
            int color = new Color(0x33cc00 + i).getRGB();
            assertEquals(color, frame.getRGB(x - 34, y));
            assertEquals(color, frame.getRGB(x + 34, y));
            assertNotEquals(color, frame.getRGB(x + 34, y + 34));
        }
    }

    @Test void portraitsLeaveDragSpaceAndLocalDrawActionsStaySeparate(@TempDir Path home) throws Exception {
        try (var room = new ResearchSession(home, home.resolve("profile"), false)) {
            room.execute("press", JSON.createObjectNode().put("id", "pool"));
            room.execute("press", JSON.createObjectNode().put("id", "deck_draw"));
            room.lastDrawTranscript = "合成的本地记录";
            var c = new StudioCanvas();
            c.paint(room);
            for (String id : List.of("draw_pool_prev", "draw_pool_next", "draw_pool_back")) {
                assertFalse(c.find(id).nativeOnly());
            }
            assertTrue(c.find("draw_transcript").nativeOnly());
            int right = 0;
            for (String id : List.of("draw_1", "draw_10", "draw_30", "draw_100", "draw_custom")) {
                var button = c.find(id);
                assertTrue(button.nativeOnly());
                assertTrue(button.x() >= right + 12);
                assertEquals(id, c.hit(button.x() + button.w() / 2, button.y() + button.h() / 2));
                right = button.x() + button.w();
            }
            assertTrue(right <= 1377);
            assertNull(c.find("weights"));
            assertNull(c.find("draw_pool_character"));
            assertEquals("", c.hit(1310, 513));
            room.input("ui_click", JSON.createObjectNode().put("x", 1310).put("y", 513));
            assertEquals(MIXED, room.drawPool);
            room.nativeRelease(1100, 513);
            assertEquals(StudioDrawPool.ALGEBRA, room.drawPool);
            c.paint(room);
            assertNull(c.find("weights"));
            assertNull(c.find("draw_pool_character"));
            assertEquals("", c.hit(1360, 350));

            room.progress = "本机任务进行中";
            c.paint(room);
            assertNull(c.find("draw_transcript"));
            assertNull(c.find("draw_10"));
            assertNull(c.find("draw_custom"));
            room.progress = "";
            room.drawBackground = true;
            room.drawWait = new StudioDrawWait(1, System.nanoTime());
            c.paint(room);
            assertTrue(c.find("draw_view").nativeOnly());
            assertNull(c.find("draw_1"));
            assertNull(c.find("draw_custom"));
            room.drawWait = null;
            room.drawResult = new TopicDraw.Result(null, "本次未收录题卡。");
            c.paint(room);
            assertTrue(c.find("draw_view").nativeOnly());
            assertNull(c.find("draw_1"));
            assertNull(c.find("draw_custom"));
        }
    }
}
