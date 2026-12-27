package com.xenoamess.cyan_potion.laevateinn.window;

import com.xenoamess.cyan_potion.base.GameWindow;
import java.awt.EventQueue;
import java.awt.SystemTray;
import java.awt.TrayIcon;
import java.awt.event.ActionEvent;
import java.util.Arrays;
import java.util.concurrent.ConcurrentLinkedQueue;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledIf;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import static org.junit.jupiter.api.Assertions.*;

final class RoomTrayTest {
    @Test void pendingExitReturnsToTheEditorEvenIfItOpenedAfterTheRequest() throws Exception {
        var window = new TestWindow();
        try (var tray = window.tray) {
            assertFalse(tray.returnToEditor());
            window.queue.add(() -> assertTrue(tray.returnToEditor()));
            window.editing = true;
            window.drain();
            assertEquals(1, window.editorRequests);
            assertEquals(0, window.focusRequests);
            tray.close();
            assertFalse(tray.returnToEditor());
            assertEquals(1, window.editorRequests);
        }
    }

    @Test void closedOrEditingRoomNeverStartsMinimization() {
        var window = new TestWindow();
        try (var tray = window.tray) {
            window.editing = true;
            tray.update();
            window.editing = false;
            tray.close();
            tray.update();
            assertEquals(0, window.checks);
        }
    }

    @Test
    @DisabledIf("java.awt.SystemTray#isSupported")
    void noDesktopKeepsOrdinaryMinimizationAvailable() throws Exception {
        var window = new TestWindow();
        try (var tray = window.tray) {
            tray.update();
            window.drain();
            tray.update();
            assertTrue(window.isShowing());
            assertEquals(0, window.focusRequests);
        }
    }

    @Test
    @EnabledIfSystemProperty(named = "laevateinn.test.tray", matches = "true")
    void losingOneIconRestoresOnlyItsWindowAndClosingCancelsPendingActions() throws Exception {
        var desktop = SystemTray.getSystemTray();
        var before = desktop.getTrayIcons();
        int icons = desktop.getPropertyChangeListeners("trayIcons").length;
        int trays = desktop.getPropertyChangeListeners("systemTray").length;
        var first = new TestWindow();
        var second = new TestWindow();
        try (var a = first.tray; var b = second.tray) {
            var left = first.minimize(desktop);
            var right = second.minimize(desktop);
            EventQueue.invokeAndWait(() -> desktop.remove(left));
            first.drain();
            second.drain();
            assertTrue(first.isShowing());
            assertEquals(0, first.focusRequests);
            assertFalse(second.isShowing());
            first.iconified = true;
            a.update();
            assertTrue(first.isShowing());

            open(right);
            second.drain();
            assertTrue(second.isShowing());
            assertEquals(1, second.focusRequests);
            open(right);
            second.editing = true;
            second.drain();
            assertEquals(1, second.editorRequests);
            click(right, 1);
            second.drain();
            assertEquals(2, second.editorRequests);
            assertEquals(0, second.exitRequests);
            second.editing = false;
            click(right, 1);
            second.drain();
            assertEquals(1, second.exitRequests);
            open(right);
            click(right, 1);
            b.close();
            second.drain();
            assertEquals(1, second.focusRequests);
            assertEquals(1, second.exitRequests);
        } finally {
            EventQueue.invokeAndWait(() -> {});
        }
        assertArrayEquals(before, desktop.getTrayIcons());
        assertEquals(icons, desktop.getPropertyChangeListeners("trayIcons").length);
        assertEquals(trays, desktop.getPropertyChangeListeners("systemTray").length);
    }

    private static void open(TrayIcon icon) throws Exception {
        click(icon, 0);
    }

    private static void click(TrayIcon icon, int index) throws Exception {
        EventQueue.invokeAndWait(() -> {
            var item = icon.getPopupMenu().getItem(index);
            var event = new ActionEvent(item, ActionEvent.ACTION_PERFORMED, "open");
            for (var listener : item.getActionListeners()) listener.actionPerformed(event);
        });
    }

    private static final class TestWindow extends GameWindow {
        private final ConcurrentLinkedQueue<Runnable> queue = new ConcurrentLinkedQueue<>();
        private boolean editing;
        private boolean iconified = true;
        private int focusRequests;
        private int checks;
        private int editorRequests;
        private int exitRequests;
        private final RoomTray tray = new RoomTray(this, queue::add, () -> editing,
                () -> editorRequests++, () -> exitRequests++);

        TestWindow() {
            super(null);
            setShowing(true);
        }

        TrayIcon minimize(SystemTray desktop) throws Exception {
            var before = Arrays.asList(desktop.getTrayIcons());
            tray.update();
            drain();
            // Simulate the GLFW hide after installation, without requiring a native game window.
            setShowing(false);
            return Arrays.stream(desktop.getTrayIcons()).filter(icon -> !before.contains(icon)).findFirst().orElseThrow();
        }

        void drain() throws Exception {
            EventQueue.invokeAndWait(() -> {});
            Runnable task;
            while ((task = queue.poll()) != null) task.run();
        }

        @Override public boolean isIconified() { checks++; return iconified; }
        @Override public void showWindow() { iconified = false; setShowing(true); }
        @Override public void focusWindow() { focusRequests++; }
    }
}
