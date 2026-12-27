package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.StudioRoomOptions.Season;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

final class StudioTourTest {
    @Test void allStartingDatesReturnToTheOriginalViewAndAMonthChangeStopsTheTour() {
        var seasons = List.of(Season.SPRING, Season.SUMMER, Season.AUTUMN, Season.WINTER);
        for (int n = 0; n < seasons.size(); n++) {
            var original = seasons.get(n);
            var tour = new StudioSeasons.Tour();
            for (int k = 1; k <= 4; k++) {
                assertFalse(tour.advance(original).isBlank());
                assertEquals(seasons.get((n + k) % seasons.size()), tour.view(original));
                assertEquals(k != 4, tour.touring(original));
            }
            tour.advance(original);
            assertEquals(Season.OFF, tour.view(Season.OFF));
            var other = seasons.get((n + 2) % 4);
            assertEquals(other, tour.view(other));
            assertFalse(tour.touring(other));
        }
    }

    @Test void roomPreviewChangesOnlyTheViewAndHonorsTheOffSwitch(@TempDir Path home) throws Exception {
        Path profile = home.resolve("profile");
        try (var s = new ResearchSession(home, profile, false)) {
            var original = StudioRoomOptions.load(profile);
            assertTrue(s.execute("press", JSON.createObjectNode().put("id", "tower")).path("ok").asBoolean());
            assertTrue(s.state().path("seasonPreview").asBoolean());
            assertEquals(original, StudioRoomOptions.load(profile));
            assertEquals(original, s.options);
            assertEquals(0, s.state().path("papers").asInt());
            assertEquals(0, s.state().path("cards").asInt());
            StudioRoomOptions.save(profile, original.template().replace("季节窗景=自动", "季节窗景=关"));
        }
        try (var s = new ResearchSession(home, profile, false)) {
            assertEquals("OFF", s.state().path("season").asText());
            assertFalse(s.state().path("seasonPreview").asBoolean());
            assertFalse(s.state().path("controls").valueStream().anyMatch(c -> c.path("id").asText().equals("tower")));
            assertThrows(IllegalArgumentException.class,
                    () -> s.execute("press", JSON.createObjectNode().put("id", "tower")));
        }
    }
}
