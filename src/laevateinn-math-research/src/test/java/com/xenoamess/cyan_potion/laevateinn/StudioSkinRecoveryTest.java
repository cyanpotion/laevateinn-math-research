package com.xenoamess.cyan_potion.laevateinn;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

class StudioSkinRecoveryTest {
    @Test void onlyApplyingASelectionReplacesADamagedPreference(@TempDir Path home) throws Exception {
        Path profile = home.resolve("player");
        Path file = Files.createDirectories(profile.resolve("studio")).resolve("card-skin.txt");
        byte[] damaged = {'i', 'n', 'k', (byte) 0xff};
        Files.write(file, damaged);

        try (var room = new ResearchSession(home, profile, false)) {
            assertEquals("campus", room.state().path("cardSkin").asText());
            press(room, "pool");
            press(room, "card_skins");
            press(room, "skin_pick_ink");
            press(room, "skin_view_back");
            assertEquals("ink", room.state().path("skinPreview").asText());
            assertArrayEquals(damaged, Files.readAllBytes(file));
            press(room, "skin_cancel");
            assertArrayEquals(damaged, Files.readAllBytes(file));

            press(room, "card_skins");
            var reopened = room.state();
            assertEquals("campus", reopened.path("skinPreview").asText());
            assertEquals("a", reopened.path("skinView").asText());
            press(room, "skin_pick_paper");
            press(room, "skin_apply");
            assertEquals("paper", room.state().path("cardSkin").asText());
            assertEquals("paper", Files.readString(file));
        }
        try (var room = new ResearchSession(home, profile, false)) {
            assertEquals("paper", room.state().path("cardSkin").asText());
        }
    }

    private static void press(ResearchSession room, String id) {
        assertTrue(room.execute("press", JSON.createObjectNode().put("id", id)).path("ok").asBoolean(), id);
    }
}
