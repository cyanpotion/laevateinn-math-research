package com.xenoamess.cyan_potion.laevateinn;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.Arrays;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

final class StudioRoomOptionsRolloverTest {
    private static int[] window(StudioCanvas canvas, ResearchSession room, LocalDateTime now) {
        canvas.paint(room, now);
        return canvas.frame.getRGB(1250, 210, 150, 120, null, 0, 150);
    }

    private static void toggleRest(ResearchSession room) {
        for (var id : new String[]{"daily", "rest", "room"}) {
            assertTrue(room.execute("press", JSON.createObjectNode().put("id", id)).path("ok").asBoolean(), id);
        }
    }

    @Test void restoringLightingDuringRestCannotBypassOvernightSilence(@TempDir Path home) throws IOException {
        var profile = home.resolve("player");
        var midnight = LocalDateTime.of(2029, 1, 1, 0, 0);
        var dawn = midnight.plusHours(5);
        var quietEnd = midnight.plusMinutes(1);
        var canvas = new StudioCanvas();
        var off = StudioRoomOptions.save(profile, new StudioRoomOptions().template()
                .replace("安静时段=关", "安静时段=23:59-00:01").replace("季节窗景=自动", "季节窗景=关")
                .replace("静音=关", "静音=开").replace("动态光照=开", "动态光照=关"));
        try (var room = new ResearchSession(home, profile, true)) {
            room.audioVisible(true, true);
            var unlit = window(canvas, room, midnight);
            assertArrayEquals(unlit, window(canvas, room, dawn));
            assertFalse(room.hearTower(quietEnd));
            toggleRest(room);
            room.audioVisible(false, false);
            var on = StudioRoomOptions.save(profile, off.template()
                    .replace("静音=开", "静音=关").replace("动态光照=关", "动态光照=开"));
            room.audioVisible(true, true);
            assertEquals(on, room.options);
            assertTrue(room.rest.resting());
            assertFalse(room.hearTower(quietEnd));
            var night = window(canvas, room, midnight.minusNanos(1));
            assertFalse(Arrays.equals(unlit, night));
            assertArrayEquals(night, window(canvas, room, midnight));

            toggleRest(room);
            assertTrue(room.hearTower(midnight.minusMinutes(1).minusNanos(1)));
            assertFalse(room.hearTower(midnight.minusMinutes(1)));
            assertFalse(room.hearTower(midnight));
            assertFalse(room.hearTower(quietEnd.minusNanos(1)));
            assertTrue(room.hearTower(quietEnd));
            assertArrayEquals(night, window(canvas, room, dawn.minusNanos(1)));
            assertFalse(Arrays.equals(night, window(canvas, room, dawn)));

            room.audioVisible(false, false);
            StudioRoomOptions.save(profile, off.template());
            room.audioVisible(true, true);
            assertFalse(room.hearTower(quietEnd));
            assertArrayEquals(unlit, window(canvas, room, dawn));
        }
    }
}
