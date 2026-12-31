package com.xenoamess.cyan_potion.laevateinn.window;

import com.xenoamess.cyan_potion.base.GameWindow;
import java.awt.image.BufferedImage;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Simulate the window manager independently of GLFW and the desktop tray. */
final class RoomTrayRestoreTest {
    @Test void secondLaunchShowsAHiddenRoomWithoutRefocusingItOnLaterRequests() {
        var window = new Window();
        window.iconified = false;
        try (var tray = window.tray) {
            tray.reopen(() -> fail("Hidden but not iconified"));
            assertTrue(window.isShowing());
            assertEquals(1, window.focuses);
            tray.reopen(() -> fail("Already visible"));
            tray.update();
            assertEquals(1, window.focuses);
        }
    }

    @Test void secondLaunchRestoresAnOrdinaryMinimizeBeforeAnyTrayInstallation() {
        var window = new Window();
        window.setShowing(true);
        try (var tray = window.tray) {
            tray.reopen(() -> window.iconified = false);
            assertFalse(window.iconified);
            assertEquals(1, window.focuses);
            tray.update();
            assertEquals(1, window.focuses);
        }
    }

    @Test void secondLaunchReturnsToTheExistingEditorAndHonorsClose() {
        var window = new Window();
        window.editing = true;
        try (var tray = window.tray) {
            tray.reopen(() -> fail("Editor owns input"));
            assertEquals(1, window.editorRequests);
            assertFalse(window.isShowing());
        }
        window.editing = false;
        window.tray.reopen(() -> fail("Room closed"));
        assertFalse(window.isShowing());
        assertEquals(0, window.focuses);
    }

    @Test void slowRestoreIsNotMistakenForAnotherMinimize() {
        var window = new Window();
        try (var tray = window.tray) {
            tray.reopen(() -> window.restores++);
            assertTrue(window.isShowing());
            assertEquals(1, window.restores);
            tray.update();
            tray.update();
            assertEquals(0, window.focuses);
            window.iconified = false;
            tray.update();
            tray.update();
            assertEquals(1, window.focuses);
            window.iconified = true;
            tray.update();
            assertTrue(window.isShowing());
            assertEquals(1, window.focuses);
        }
    }

    @Test void immediateRestoreDoesNotSwallowTheNextMinimize() {
        var window = new Window();
        try (var tray = window.tray) {
            tray.showRoom(() -> window.iconified = false);
            assertTrue(window.isShowing());
            assertEquals(1, window.focuses);
            window.iconified = true;
            tray.update();
            assertTrue(window.isShowing());
            assertEquals(1, window.focuses);
        }
    }

    @Test void delayedAcknowledgementCannotStealEditorFocusOrOutliveTheRoom() {
        var window = new Window();
        try (var tray = window.tray) {
            tray.showRoom(() -> window.restores++);
            window.editing = true;
            window.iconified = false;
            tray.update();
            assertEquals(0, window.focuses);
        }
        window.editing = false;
        window.tray.update();
        assertEquals(0, window.focuses);
    }

    private static final class Window extends GameWindow {
        boolean iconified = true;
        boolean editing;
        int restores, focuses, editorRequests;
        final RoomTray tray = new RoomTray(this, new BufferedImage(32, 32, BufferedImage.TYPE_INT_ARGB),
                task -> fail(), () -> editing, () -> editorRequests++, () -> fail());

        Window() {
            super(null);
            setShowing(false);
        }

        @Override public boolean isIconified() { return iconified; }
        @Override public void showWindow() { setShowing(true); }
        @Override public void focusWindow() { focuses++; }
    }
}
