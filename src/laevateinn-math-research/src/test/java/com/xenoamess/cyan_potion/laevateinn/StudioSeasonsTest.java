package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.StudioRoomOptions.Season;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.awt.Color;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.io.IOException;
import java.nio.file.Path;
import java.time.LocalTime;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

final class StudioSeasonsTest {
    private static final List<Season> SEASONS = List.of(Season.SPRING, Season.SUMMER, Season.AUTUMN, Season.WINTER);

    private static int[] paint(Season season, LocalTime time, long tick) {
        var image = new BufferedImage(1440, 527, BufferedImage.TYPE_INT_ARGB);
        var g = image.createGraphics();
        try {
            StudioSeasons.paint(g, season, time, tick);
        } finally {
            g.dispose();
        }
        return ((DataBufferInt) image.getRaster().getDataBuffer()).getData();
    }

    @Test void fixedScenesSurviveSeasonChangesAndOffIsTransparent() {
        assertTrue(Arrays.stream(paint(Season.OFF, LocalTime.MIDNIGHT, 35)).allMatch(pixel -> pixel == 0));
        var distinct = new HashSet<Integer>();
        for (var season : SEASONS) {
            var still = paint(season, LocalTime.NOON, -1);
            assertTrue(distinct.add(Arrays.hashCode(still)));
            assertFalse(Arrays.equals(still, paint(season, LocalTime.NOON, 56)));
            paint(season == Season.WINTER ? Season.SPRING : Season.WINTER, LocalTime.NOON, -1);
            assertArrayEquals(still, paint(season, LocalTime.NOON.plusSeconds(59), -1));
        }
    }

    @Test void breezeMovesAtEightStepsPerSecondAndLoopsWithoutMovingTheRoom() {
        assertEquals(959, StudioSeasons.tick(-1));
        assertEquals(0, StudioSeasons.tick(124_999_999));
        assertEquals(1, StudioSeasons.tick(125_000_000));
        assertEquals(0, StudioSeasons.tick(120_000_000_000L));
        for (var season : SEASONS) {
            var frame = paint(season, LocalTime.NOON, 56);
            assertArrayEquals(frame, paint(season, LocalTime.NOON, 56 + 960));
            assertChangesWithin(frame, paint(season, LocalTime.NOON, 64), new Rectangle(1152, 0, 288, 522));
            assertNotEquals(0, frame[1188 + 47 * 1440], "upper arch");
            assertNotEquals(0, frame[1410 + 218 * 1440], "clock");
            assertNotEquals(0, frame[1335 + 386 * 1440], "archway");
            assertNotEquals(0, frame[1400 + 482 * 1440], "river");
            assertEquals(0, frame[1376 + 218 * 1440], "vertical mullion");
            assertEquals(0, frame[1310 + 161 * 1440], "sloping mullion");
            assertEquals(0, frame[1235 + 280 * 1440], "hair");
            assertEquals(0, frame[1340 + 470 * 1440], "shoulder");
        }
    }

    @Test void clockAndDuskLampUseLocalTimeEvenWithMotionOff() {
        var morning = paint(Season.WINTER, LocalTime.of(6, 0), -1);
        assertChangesWithin(morning, paint(Season.WINTER, LocalTime.of(6, 15), -1),
                new Rectangle(1396, 204, 28, 28));
        assertChangesWithin(morning, paint(Season.WINTER, LocalTime.of(18, 0), -1),
                new Rectangle(1401, 369, 42, 42));
    }

    private static void assertChangesWithin(int[] a, int[] b, Rectangle region) {
        int changes = 0;
        for (int i = 0; i < a.length; i++) {
            if (a[i] == b[i]) continue;
            assertTrue(region.contains(i % 1440, i / 1440));
            changes++;
        }
        assertTrue(changes > 0);
    }

    @Test void roomSettingsAffectOnlyTheGlassAndLeaveAllControlsInPlace(@TempDir Path home) throws IOException {
        try (var session = new ResearchSession(home, home.resolve("profile"), false)) {
            var canvas = new StudioCanvas();
            session.options = options(Season.OFF);
            canvas.paint(session);
            var controls = List.copyOf(canvas.controls);
            assertTrue(controls.stream().noneMatch(button -> button.id().equals("tower")));
            var original = canvas.frame.getRGB(0, 0, 1440, 900, null, 0, 1440);
            session.options = options(Season.WINTER);
            canvas.paint(session);
            assertEquals(1, canvas.controls.stream().filter(button -> button.id().equals("tower")).count());
            assertEquals(controls, canvas.controls.stream().filter(button -> !button.id().equals("tower")).toList());
            var winter = canvas.frame.getRGB(0, 0, 1440, 900, null, 0, 1440);
            assertChangesWithin(original, winter, new Rectangle(1152, 0, 288, 522));
            for (var button : controls) {
                int x = button.x() + 8, y = button.y() + 8;
                for (int row = y; row < y + button.h() - 16; row++) {
                    int start = row * 1440 + x, end = start + button.w() - 16;
                    assertTrue(Arrays.equals(original, start, end, winter, start, end), button.id());
                }
            }
        }
    }

    private static StudioRoomOptions options(Season season) {
        return new StudioRoomOptions(true, false, false, null, null, 0, true, season, false);
    }

    @Test void mutedWindowMotionRequiresFocusAndResumesAfterTheTray(@TempDir Path home) throws IOException {
        var profile = home.resolve("profile");
        StudioRoomOptions.save(profile, options(Season.OFF).template());
        try (var room = new ResearchSession(home, profile, true)) {
            for (var season : SEASONS) {
                room.audioVisible(false, false);
                var desired = new StudioRoomOptions(true, false, false, null, null, 0, true, season, true);
                assertEquals(desired, StudioRoomOptions.save(profile, desired.template()));
                room.audioVisible(true, true);
                assertEquals(desired, room.options);
                room.tick();
                assertTrue(room.windowFrame >= 0);
                room.audioVisible(true, false);
                room.tick();
                assertEquals(-1, room.windowFrame);
                room.audioVisible(false, true);
                room.tick();
                assertEquals(-1, room.windowFrame);
                room.audioVisible(true, true);
                room.tick();
                assertTrue(room.windowFrame >= 0);
            }
            room.audioVisible(false, false);
            StudioRoomOptions.save(profile, options(Season.SPRING).template());
            room.audioVisible(true, true);
            room.tick();
            assertEquals(-1, room.windowFrame);
            room.audioVisible(false, false);
            var off = new StudioRoomOptions(true, false, false, null, null, 0, true, Season.OFF, true);
            StudioRoomOptions.save(profile, off.template());
            room.audioVisible(true, true);
            room.tick();
            assertEquals(-1, room.windowFrame);
        }
    }

    @Test void respectsCallerClipAndGraphicsState() {
        var image = new BufferedImage(1440, 527, BufferedImage.TYPE_INT_ARGB);
        var g = image.createGraphics();
        try {
            g.setColor(Color.GREEN);
            g.translate(2, 3);
            g.setClip(1400, 208, 18, 20);
            var transform = g.getTransform();
            var clip = g.getClipBounds();
            var hints = g.getRenderingHints();
            StudioSeasons.paint(g, Season.SPRING, LocalTime.NOON, 20);
            assertEquals(transform, g.getTransform());
            assertEquals(clip, g.getClipBounds());
            assertEquals(hints, g.getRenderingHints());
            assertEquals(Color.GREEN, g.getColor());
            assertNotEquals(0, image.getRGB(1410, 218));
            assertEquals(0, image.getRGB(1398, 218));
        } finally {
            g.dispose();
        }
    }
}
