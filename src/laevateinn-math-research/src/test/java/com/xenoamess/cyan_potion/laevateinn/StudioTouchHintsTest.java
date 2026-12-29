package com.xenoamess.cyan_potion.laevateinn;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

final class StudioTouchHintsTest {
    private static final LocalDateTime DAY = LocalDateTime.of(2026, 12, 16, 12, 25);
    private static final LocalDateTime NIGHT = DAY.withHour(22);
    private record Spot(String id, int x, int y, int labelX, int labelY) { }
    private static final List<Spot> SPOTS = List.of(
            new Spot("face", 1110, 261, 1158, 246),
            new Spot("clip", 1120, 146, 1158, 143),
            new Spot("greenbook", 333, 636, 371, 614),
            new Spot("bookmark", 1250, 745, 1178, 660));

    private static int[] crop(BufferedImage image, int x, int y, int w, int h) {
        return image.getRGB(x, y, w, h, null, 0, w);
    }

    private static int[] caption(StudioCanvas canvas, Spot spot) {
        return crop(canvas.frame, spot.labelX + 9, spot.labelY + 6, 126, 32);
    }

    private static void key(ResearchSession room, String key) {
        assertTrue(room.execute("ui_key", JSON.createObjectNode().put("key", key)).path("ok").asBoolean());
    }

    @Test void arrowsFocusTheSameFourSpotsWithoutTouchingThemUntilEnter(@TempDir Path home) throws IOException {
        try (var room = new ResearchSession(home, home.resolve("profile"), false)) {
            var canvas = new StudioCanvas();
            var controls = room.state().path("controls");
            var captions = new java.util.HashMap<String, int[]>();
            for (var spot : SPOTS) {
                room.hover(spot.x, spot.y);
                canvas.paint(room, DAY);
                captions.put(spot.id, caption(canvas, spot));
            }
            room.hover(0, 0);
            for (var spot : SPOTS) {
                String previous = room.message;
                key(room, "RIGHT");
                assertEquals(spot.id, room.touches.focus());
                assertEquals(previous, room.message);
                assertEquals(controls, room.state().path("controls"));
                canvas.paint(room, DAY);
                assertArrayEquals(captions.get(spot.id), caption(canvas, spot), spot.id);
                assertTrue(room.input("ui_key", JSON.createObjectNode().put("key", "ENTER")).path("ok").asBoolean());
                assertEquals(StudioTouch.line(spot.id, 0, 0), room.message);
                assertEquals(StudioTouch.reaction(spot.id, 0, 0), room.expression());
                assertEquals(ResearchSession.Screen.ROOM, room.screen);
            }
            assertEquals(0, room.career.affection());
            key(room, "RIGHT");
            assertEquals("face", room.touches.focus());
            key(room, "LEFT");
            assertEquals("bookmark", room.touches.focus());
            key(room, "ESCAPE");
            assertEquals("", room.touches.focus());
            key(room, "ENTER");
            assertEquals(ResearchSession.Screen.POOL, room.screen);
        }
    }

    @Test void aCoolingSpotDoesNotRedirectEnterAndIsSkippedUntilRecovery(@TempDir Path home) throws IOException {
        try (var room = new ResearchSession(home, home.resolve("profile"), false)) {
            key(room, "RIGHT");
            for (int i = 0; i < 4; i++) key(room, "ENTER");
            String request = room.message;
            assertTrue(request.contains("星星"));
            key(room, "ENTER");
            assertEquals(request, room.message);
            assertEquals(ResearchSession.Screen.ROOM, room.screen);
            key(room, "RIGHT");
            assertEquals("clip", room.touches.focus());
            key(room, "LEFT");
            assertEquals("bookmark", room.touches.focus());
            room.settleExpression(System.nanoTime() + 8_000_000_000L);
            key(room, "RIGHT");
            assertEquals("face", room.touches.focus());
            key(room, "ENTER");
            assertEquals(StudioTouch.line("face", 0, 3), room.message);
        }
    }

    @Test void restAndTouchPreferenceHideFocusAndExistingNavigationStillWorks(@TempDir Path home) throws IOException {
        try (var room = new ResearchSession(home, home.resolve("profile"), false)) {
            key(room, "LEFT");
            assertEquals("bookmark", room.touches.focus());
            press(room, "daily", "rest", "room");
            key(room, "RIGHT");
            assertEquals("", room.touches.focus());
            key(room, "ENTER");
            assertEquals(ResearchSession.Screen.POOL, room.screen);
            press(room, "room", "daily", "rest", "room");
            key(room, "RIGHT");
            key(room, "TAB");
            assertEquals(ResearchSession.Screen.POOL, room.screen);
            key(room, "F1");
            assertEquals("", room.touches.focus());
            key(room, "LEFT");
            room.input("ui_click", JSON.createObjectNode().put("x", 1110).put("y", 261));
            assertEquals("", room.touches.focus());
            assertEquals(StudioTouch.line("face", 0, 0), room.message);
        }
        try (var room = new ResearchSession(home, home.resolve("profile"), false)) {
            room.options = new StudioRoomOptions(false, true, true);
            key(room, "LEFT");
            assertEquals("", room.touches.focus());
            key(room, "SPACE");
            assertEquals(ResearchSession.Screen.POOL, room.screen);
        }
    }

    @Test void disablingTouchWhileAwayReturnsEnterToRoomNavigation(@TempDir Path home) throws IOException {
        Path profile = home.resolve("profile");
        try (var room = new ResearchSession(home, profile, true)) {
            room.audioVisible(true, true);
            key(room, "RIGHT");
            key(room, "ENTER");
            assertEquals("face", room.touches.focus());
            assertEquals(StudioTouch.Expression.PUZZLED, room.expression());

            room.audioVisible(true, false);
            StudioRoomOptions.save(profile, room.options.template().replace("触碰=开", "触碰=关"));
            room.audioVisible(true, true);
            assertEquals(StudioTouch.Expression.LISTENING, room.expression());
            assertFalse(room.options.touch());
            key(room, "ENTER");
            assertEquals(ResearchSession.Screen.POOL, room.screen);
        }
    }

    @Test void restAndStoryRoundTripsCannotResetALocalBreak(@TempDir Path home) throws IOException {
        try (var session = new ResearchSession(home, home.resolve("profile"), false)) {
            var cheek = SPOTS.getFirst();
            var point = JSON.createObjectNode().put("x", cheek.x).put("y", cheek.y);
            for (int i = 0; i < 3; i++) session.input("ui_click", point);
            // Bound the fourth click's timestamp, then advance only the frame clock.
            long earliestEnd = System.nanoTime() + 8_000_000_000L;
            session.input("ui_click", point);
            long latestEnd = System.nanoTime() + 8_000_000_000L;
            assertTrue(session.message.contains("星星"));

            press(session, "daily", "rest", "room");
            assertRoomSpots(session, List.of());
            press(session, "daily", "rest", "room");
            assertRoomSpots(session, SPOTS.subList(1, 4));
            press(session, "story");
            assertEquals("INDEX", session.state().path("story").path("view").asText());
            session.input("ui_key", JSON.createObjectNode().put("key", "ESCAPE"));
            session.settleExpression(earliestEnd - 1);
            assertRoomSpots(session, SPOTS.subList(1, 4));
            for (var paper : SPOTS.subList(2, 4)) {
                session.input("ui_click", JSON.createObjectNode().put("x", paper.x).put("y", paper.y));
                assertEquals(StudioTouch.line(paper.id, 0, 0), session.message);
            }
            String lastLine = session.message;
            session.input("ui_click", point);
            assertEquals(lastLine, session.message);
            assertThrows(IllegalArgumentException.class, () -> press(session, cheek.id));

            session.settleExpression(latestEnd);
            assertRoomSpots(session, SPOTS);
            session.input("ui_click", point);
            assertEquals(StudioTouch.line(cheek.id, 0, 3), session.message);
            assertEquals(0, session.career.affection());
        }
    }

    private static void press(ResearchSession session, String... ids) {
        for (String id : ids) {
            assertTrue(session.execute("press", JSON.createObjectNode().put("id", id)).path("ok").asBoolean(), id);
        }
    }

    private static void assertRoomSpots(ResearchSession session, List<Spot> enabled) {
        var state = session.state();
        assertEquals("ROOM", state.path("screen").asText());
        for (var spot : SPOTS) {
            boolean visible = enabled.contains(spot);
            assertEquals(visible, state.path("controls").valueStream()
                    .anyMatch(c -> spot.id.equals(c.path("id").textValue())), spot.id);
            assertEquals(visible, session.render().getRGB(spot.x, spot.y) == 0xffffdd95, spot.id);
        }
    }

    @Test void lightAndDarkRoomsUseTheSameOpaqueCaptionWithoutCoveringOtherTargets(@TempDir Path home)
            throws IOException {
        try (var session = new ResearchSession(home, home.resolve("profile"), false)) {
            var canvas = new StudioCanvas();
            session.options = new StudioRoomOptions(true, true, false, null, null, 0, true,
                    StudioRoomOptions.Season.WINTER, false);
            canvas.paint(session, DAY);
            var original = crop(canvas.frame, 0, 0, 1440, 900);
            var controls = List.copyOf(canvas.controls);
            int sky = canvas.frame.getRGB(1414, 161);
            for (var spot : SPOTS) {
                assertEquals(spot.id, canvas.hit(spot.x, spot.y));
                assertEquals(0xffffdd95, original[spot.x + 1440 * spot.y], spot.id);
                session.hover(spot.x, spot.y);
                canvas.paint(session, DAY);
                assertEquals(controls, canvas.controls);
                assertEquals("", canvas.hit(spot.labelX + 65, spot.labelY + 22));
                var label = caption(canvas, spot);
                // Both the light lettering and deep green backing occupy visible areas.
                assertTrue(Arrays.stream(label).filter(p -> (p & 0xff0000) >= 0xe00000).count() > 80);
                assertTrue(Arrays.stream(label).filter(p -> (p & 0xff0000) < 0x300000).count() > 1800);
                assertUnchanged(original, canvas.frame, 901, 233, 194, 146, "expression");
                for (var target : controls) {
                    if (!target.id().equals(spot.id)) {
                        assertUnchanged(original, canvas.frame, target.x(), target.y(), target.w(), target.h(), target.id());
                    }
                }
                canvas.paint(session, NIGHT);
                assertNotEquals(sky, canvas.frame.getRGB(1414, 161));
                assertArrayEquals(label, caption(canvas, spot), spot.id);
                session.hover(0, 0);
                canvas.paint(session, DAY);
                assertArrayEquals(original, crop(canvas.frame, 0, 0, 1440, 900));
            }
        }
    }

    private static void assertUnchanged(int[] original, BufferedImage image, int x, int y, int w, int h, String id) {
        var now = crop(image, x, y, w, h);
        for (int i = 0; i < h; i++) {
            int offset = (y + i) * 1440 + x;
            assertTrue(Arrays.equals(original, offset, offset + w, now, i * w, (i + 1) * w), id);
        }
    }

    @Test void glassesAndCheekKeepOneInteractionAndTheOriginalReply(@TempDir Path home) throws IOException {
        try (var session = new ResearchSession(home, home.resolve("profile"), false)) {
            var canvas = new StudioCanvas();
            canvas.paint(session, DAY);
            assertEquals("face", canvas.hit(954, 360));
            for (var spot : SPOTS) {
                session.hover(spot.x, spot.y);
                assertTrue(session.execute("ui_click", JSON.createObjectNode().put("x", spot.x).put("y", spot.y))
                        .path("ok").asBoolean());
                assertEquals(StudioTouch.line(spot.id, 0, 0), session.message);
                assertEquals(StudioTouch.reaction(spot.id, 0, 0), session.expression());
                assertEquals(ResearchSession.Screen.ROOM, session.screen);
            }
            assertEquals(0, session.career.affection());
        }
    }

    @Test void aBreakRemovesOnlyItsOwnHitBoxAndStaleHintUntilTheFrameClockRestoresThem(@TempDir Path home)
            throws IOException {
        try (var session = new ResearchSession(home, home.resolve("profile"), false)) {
            var canvas = new StudioCanvas();
            for (var spot : SPOTS.subList(0, 2)) {
                var point = JSON.createObjectNode().put("x", spot.x).put("y", spot.y);
                var press = JSON.createObjectNode().put("id", spot.id);
                session.hover(spot.x, spot.y);
                session.input("ui_click", point);
                session.execute("press", press);
                session.execute("ui_click", point);
                session.input("ui_click", point);
                String request = session.message;
                assertTrue(request.contains("星星"));
                assertTrue(session.state().path("controls").valueStream()
                        .noneMatch(control -> spot.id.equals(control.path("id").textValue())));
                canvas.paint(session, DAY);
                assertEquals("", canvas.hit(spot.x, spot.y));
                assertNotEquals(0xffffdd95, canvas.frame.getRGB(spot.x, spot.y));
                for (var other : SPOTS) {
                    if (other != spot) assertEquals(other.id, canvas.hit(other.x, other.y));
                }
                assertEquals("notebook", canvas.hit(952, 742));
                var paused = caption(canvas, spot);
                session.hover(0, 0);
                canvas.paint(session, DAY);
                assertArrayEquals(paused, caption(canvas, spot));
                session.input("ui_click", point);
                assertEquals(request, session.message);
                assertThrows(IllegalArgumentException.class, () -> session.execute("press", press));
                session.execute("press", JSON.createObjectNode().put("id", "greenbook"));
                String otherLine = session.message;
                session.settleExpression(System.nanoTime() + 9_000_000_000L);
                assertEquals(otherLine, session.message);
                assertTrue(session.state().path("controls").valueStream()
                        .anyMatch(control -> spot.id.equals(control.path("id").textValue())));
                canvas.paint(session, DAY);
                assertEquals(spot.id, canvas.hit(spot.x, spot.y));
                assertEquals(0xffffdd95, canvas.frame.getRGB(spot.x, spot.y));
                session.input("ui_click", point);
                assertEquals(StudioTouch.line(spot.id, 0, 3), session.message);
            }
            assertEquals(0, session.career.affection());
            assertEquals(0, session.career.completed());
            assertEquals(ResearchSession.Screen.ROOM, session.screen);
        }
    }

    @Test void staleHoverCannotRevealDisabledOrRestingTouchTargets(@TempDir Path home) throws IOException {
        try (var session = new ResearchSession(home, home.resolve("profile"), false)) {
            var canvas = new StudioCanvas();
            session.hover(950, 330);
            session.options = new StudioRoomOptions(false, true, false);
            canvas.paint(session, NIGHT);
            var disabled = crop(canvas.frame, 0, 0, 1440, 900);
            for (var spot : SPOTS) assertNull(canvas.find(spot.id));
            session.options = new StudioRoomOptions(true, true, false);
            session.rest.toggle();
            canvas.paint(session, NIGHT);
            for (var spot : SPOTS) assertNull(canvas.find(spot.id));
            assertArrayEquals(disabled, crop(canvas.frame, 0, 0, 1440, 900));
            assertEquals("books", canvas.hit(200, 726));
            assertEquals("notebook", canvas.hit(952, 742));
            assertEquals("story", canvas.hit(204, 577));
            session.rest.toggle();
            canvas.paint(session, NIGHT);
            for (var spot : SPOTS) assertEquals(spot.id, canvas.hit(spot.x, spot.y));
        }
    }
}
