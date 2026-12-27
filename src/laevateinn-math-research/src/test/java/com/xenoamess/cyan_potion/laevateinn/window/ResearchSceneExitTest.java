package com.xenoamess.cyan_potion.laevateinn.window;

import com.xenoamess.cyan_potion.laevateinn.ResearchSession;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

final class ResearchSceneExitTest {
    @Test void titleBarCloseClearsTheNativeFlagBeforeParkingWithoutAnExitPrompt() {
        var events = new ArrayList<String>();
        var actions = new ResearchScene.CloseActions(exit -> fail("Unexpected exit prompt"),
                () -> fail("Closing the room must leave the game running"));

        actions.windowClose(false, () -> events.add("cancel"), () -> events.add("park"));

        assertEquals(List.of("cancel", "park"), events);
    }

    @Test void automationWindowCloseCancelsTheNativeCloseAndRespectsAnExitWarning() {
        var events = new ArrayList<String>();
        var pending = new ArrayList<Runnable>();
        var actions = new ResearchScene.CloseActions(exit -> {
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

    @Test void explicitExitChecksTheEditorEvenWhenNoResearchIsRunning() {
        var events = new ArrayList<String>();
        try (var editor = new TextEditor(task -> fail("An idle editor needs no prompt"))) {
            var actions = new ResearchScene.CloseActions(exit -> {
                events.add("check");
                return editor.deferExit(false, exit);
            }, () -> events.add("exit"));

            actions.requestExit();
            assertEquals(List.of("check", "exit"), events);
        }
    }

    @Test void explicitExitLeavesAnOpenEditorAloneAndWaitsForBusyExitConfirmation() {
        var events = new ArrayList<String>();
        var pending = new ArrayList<Runnable>();
        var actions = new ResearchScene.CloseActions(exit -> {
            // The first request returns to an existing form. Only the next request can open a warning.
            if (events.isEmpty()) events.add("reveal");
            else pending.add(exit);
            return true;
        }, () -> events.add("exit"));

        actions.requestExit();
        assertEquals(List.of("reveal"), events);
        assertTrue(pending.isEmpty());

        actions.requestExit();
        assertEquals(List.of("reveal"), events);
        assertEquals(1, pending.size());
        pending.getFirst().run();
        assertEquals(List.of("reveal", "exit"), events);
    }
}
