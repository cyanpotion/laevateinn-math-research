package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.xenoamess.cyan_potion.mcp.AutomationTarget;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.io.ByteArrayInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

/** Exercise the game's MCP target in process, without a listening socket, desktop or audio device. */
final class StudioDailyAutomationTest {
    @TempDir Path home;

    private static JsonNode control(AutomationTarget game, String id) {
        return game.state().path("controls").valueStream()
                .filter(item -> id.equals(item.path("id").asText())).findFirst().orElseThrow();
    }

    private static void click(AutomationTarget game, String id) {
        var button = control(game, id);
        assertFalse(button.get("nativeOnly").booleanValue());
        var point = JSON.createObjectNode().put("x", button.get("x").intValue()).put("y", button.get("y").intValue());
        assertTrue(game.execute("ui_click", point).path("ok").asBoolean(), id);
    }

    @Test void removedWindowActionsCannotBeDiscoveredOrReplayed() throws Exception {
        try (var game = new ResearchSession(home, home.resolve("profile"), false)) {
            click(game, "more");
            var controls = game.state().path("controls");
            for (String id : List.of("daily", "prologue", "accounts", "rest", "lecture",
                    "lecture_0", "lecture_1", "lecture_2", "lecture_3")) {
                assertFalse(controls.valueStream().anyMatch(item -> id.equals(item.path("id").asText())));
                assertFalse(game.commands().stream().anyMatch(command -> id.equals(command.name())));
                assertThrows(IllegalArgumentException.class,
                        () -> game.execute("press", JSON.createObjectNode().put("id", id)));
                assertEquals(ResearchSession.Screen.MORE, game.screen);
            }
            assertTrue(control(game, "room_options").path("nativeOnly").asBoolean());
            assertTrue(control(game, "calendar_edit").path("nativeOnly").asBoolean());
            click(game, "moment");
            assertEquals(ResearchSession.Screen.REPORT, game.screen);
            click(game, "report_close");
            click(game, "calendar");
            assertTrue(game.calendarOpen());
        }
    }

    @Test void discoveredTowerCyclesOnlySceneryAndCannotSetTheDateOrClaimBells() throws Exception {
        var profile = home.resolve("player");
        var settings = StudioRoomOptions.save(profile,
                new StudioRoomOptions().template().replace("季节窗景=自动", "季节窗景=春"));
        try (var game = new ResearchSession(home, profile, false)) {
            assertEquals("headless", game.state().path("runtime").asText());
            for (String command : List.of("ui_click", "press")) {
                var entry = game.commands().stream().filter(c -> c.name().equals(command)).findFirst().orElseThrow();
                assertTrue(entry.description().contains("state.controls"));
                assertFalse(entry.inputSchema().get("additionalProperties").booleanValue());
            }
            var tower = JSON.createObjectNode().put("id", "tower");
            assertThrows(IllegalArgumentException.class, () ->
                    game.execute("press", tower.deepCopy().put("date", "2028-03-14")));
            for (String season : List.of("SUMMER", "AUTUMN", "WINTER", "SPRING")) {
                click(game, "tower");
                var state = game.state();
                assertEquals(season, state.path("season").asText());
                assertEquals(!season.equals("SPRING"), state.path("seasonPreview").asBoolean());
            }
            assertTrue(game.execute("press", tower).path("ok").asBoolean());
            click(game, "more");
            assertTrue(control(game, "calendar_edit").path("nativeOnly").asBoolean());
            assertThrows(IllegalArgumentException.class, () -> game.execute("press", tower));
            click(game, "room");
            assertEquals("SPRING", game.state().path("season").asText());
            assertFalse(game.state().path("seasonPreview").asBoolean());
            assertFalse(game.hearTower(LocalDate.now().atTime(18, 0)));
        }
        assertEquals(settings, StudioRoomOptions.load(profile));
        assertFalse(Files.exists(profile.resolve("studio/last-bells.txt")));
        assertFalse(Files.exists(profile.resolve("studio/post.json")));
    }

    @Test void archivedBirthdayIsReachableByDiscoveredControlsWithoutRepeatingDelivery() throws Exception {
        var profile = home.resolve("player");
        var birthday = LocalDate.of(LocalDate.now().getYear() - 1, 3, 14);
        String card = StudioPost.letters(profile, birthday, 0).getLast();
        try (var game = new ResearchSession(home, profile, false)) {
            click(game, "more");
            click(game, "post");
            assertEquals("POST", game.state().path("screen").asText());
            var firstTitle = game.render().getRGB(84, 162, 754, 50, null, 0, 754);
            click(game, "post_next");
            assertEquals(card, game.letters.get(game.postPage));
            assertFalse(game.state().toString().contains(card.lines().findFirst().orElseThrow()));
            var shown = ImageIO.read(new ByteArrayInputStream(game.screenshot()));
            assertFalse(Arrays.equals(firstTitle, shown.getRGB(84, 162, 754, 50, null, 0, 754)));
            click(game, "more");
            click(game, "post");
            assertEquals(1, game.letters.stream().filter(card::equals).count());
            assertArrayEquals(firstTitle, game.render().getRGB(84, 162, 754, 50, null, 0, 754));
            assertEquals(0, game.state().path("papers").asInt());
        }
    }
}
