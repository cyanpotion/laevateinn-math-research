package com.xenoamess.cyan_potion.laevateinn.window;

import com.xenoamess.cyan_potion.base.GameWindow;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Simulate the window manager independently of GLFW and the desktop tray. */
final class RoomTrayRestoreTest {
    @Test void slowRestoreIsNotMistakenForAnotherMinimize() {
        var window = new Window();
        try (var tray = window.tray) {
            tray.showRoom(() -> window.restores++);
            assertTrue(window.isShowing());
            assertEquals(1, window.restores);
            assertFalse(tray.pollMinimize(), "Same game frame as the explicit open request");
            assertFalse(tray.pollMinimize(), "Waiting for the window manager");
            assertEquals(0, window.focuses);
            window.iconified = false;
            assertFalse(tray.pollMinimize());
            assertFalse(tray.pollMinimize());
            assertEquals(1, window.focuses);
            window.iconified = true;
            assertTrue(tray.pollMinimize(), "A later minimize must still work");
        }
    }

    @Test void immediateRestoreDoesNotSwallowTheNextMinimize() {
        var window = new Window();
        try (var tray = window.tray) {
            tray.showRoom(() -> window.iconified = false);
            assertTrue(window.isShowing());
            assertEquals(1, window.focuses);
            window.iconified = true;
            assertTrue(tray.pollMinimize());
        }
    }

    @Test void delayedAcknowledgementCannotStealEditorFocusOrOutliveTheRoom() {
        var window = new Window();
        try (var tray = window.tray) {
            tray.showRoom(() -> window.restores++);
            window.editing = true;
            window.iconified = false;
            assertFalse(tray.pollMinimize());
            assertEquals(0, window.focuses);
        }
        window.editing = false;
        assertFalse(window.tray.pollMinimize());
        assertEquals(0, window.focuses);
    }

    private static final class Window extends GameWindow {
        boolean iconified = true;
        boolean editing;
        int restores, focuses;
        final RoomTray tray = new RoomTray(this, task -> fail(), () -> editing, () -> fail(), () -> fail());

        Window() {
            super(null);
            setShowing(false);
        }

        @Override public boolean isIconified() { return iconified; }
        @Override public void showWindow() { setShowing(true); }
        @Override public void focusWindow() { focuses++; }
    }
}
