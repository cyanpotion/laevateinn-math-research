package com.xenoamess.cyan_potion.laevateinn.window;

import com.xenoamess.cyan_potion.laevateinn.ResearchSession;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

final class ResearchSceneExitTest {
    @Test void titleBarCloseClearsTheNativeFlagBeforeParkingWithoutAnExitPrompt() {
        var events = new ArrayList<String>();
        var actions = new ResearchScene.CloseActions(() -> false, () -> fail(), exit -> fail("Unexpected exit prompt"),
                () -> fail("Closing the room must leave the game running"));

        actions.windowClose(false, () -> events.add("cancel"), () -> events.add("park"));

        assertEquals(List.of("cancel", "park"), events);
    }

    @Test void automationWindowCloseCancelsTheNativeCloseAndRespectsAnExitWarning() {
        var events = new ArrayList<String>();
        var pending = new ArrayList<Runnable>();
        var actions = new ResearchScene.CloseActions(() -> false, () -> fail(), exit -> {
            events.add("check");
            pending.add(exit);
            return true;
        }, () -> events.add("exit"));

        actions.windowClose(true, () -> events.add("cancel"), () -> fail("Automation cannot park"));
        assertEquals(List.of("cancel", "check"), events);
        assertEquals(1, pending.size());

        pending.getFirst().run();
        assertEquals(List.of("cancel", "check", "exit"), events);
    }

    @Test void mcpQuitBypassesNativeExitPromptsAndStopsTheSession(@TempDir Path root) throws Exception {
        try (var room = new ResearchSession(root.resolve("game"), root.resolve("profile"), false)) {
            room.nativeExit(() -> fail("A direct quit command cannot wait for a desktop prompt"));
            assertFalse(room.quitting());

            assertTrue(room.execute("quit", JSON.createObjectNode()).path("ok").asBoolean());

            assertTrue(room.quitting());
            assertTrue(room.state().path("quitting").asBoolean());
        }
    }

    @Test void explicitExitRestoresAnOpenFormEvenWhenNoResearchIsRunning() {
        var events = new ArrayList<String>();
        var open = new AtomicBoolean(true);
        var actions = new ResearchScene.CloseActions(open::get, () -> events.add("restore"),
                exit -> false, () -> events.add("exit"));
        actions.requestExit();
        assertEquals(List.of("restore"), events);
        open.set(false);
        actions.requestExit();
        assertEquals(List.of("restore", "exit"), events);
    }

    @Test void aPreviewOpenedDuringTheExitWarningSurvivesAConfirmation() {
        var events = new ArrayList<String>();
        var pending = new ArrayList<Runnable>();
        var open = new AtomicBoolean();
        var actions = new ResearchScene.CloseActions(open::get, () -> events.add("restore"),
                pending::add, () -> events.add("exit"));
        actions.requestExit();
        assertEquals(1, pending.size());
        open.set(true);
        pending.getFirst().run();
        assertEquals(List.of("restore"), events);
    }
}
