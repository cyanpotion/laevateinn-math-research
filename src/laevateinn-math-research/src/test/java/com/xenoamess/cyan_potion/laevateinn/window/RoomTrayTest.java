package com.xenoamess.cyan_potion.laevateinn.window;

import com.xenoamess.cyan_potion.base.GameWindow;
import java.awt.image.BufferedImage;
import java.awt.EventQueue;
import java.awt.Font;
import java.awt.GraphicsEnvironment;
import java.awt.SystemTray;
import java.awt.Toolkit;
import java.awt.TrayIcon;
import java.awt.event.ActionEvent;
import java.util.Arrays;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledIf;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import static org.junit.jupiter.api.Assertions.*;

final class RoomTrayTest {
    @Test void bothMenuLabelsUseOneInstalledFaceWithCompleteGlyphCoverage() {
        String[] names = GraphicsEnvironment.getLocalGraphicsEnvironment().getAvailableFontFamilyNames(Locale.ENGLISH);
        var text = RoomTray.menuText(names);
        assertEquals(-1, text.font().canDisplayUpTo(text.open() + text.quit()));
        for (String family : new String[]{"Microsoft YaHei UI", "Microsoft YaHei", "SimSun", "SimHei"}) {
            if (!Arrays.asList(names).contains(family)) continue;
            assertEquals(family, text.font().getFamily(Locale.ENGLISH));
            assertEquals("打开研究室", text.open());
            assertEquals("保存并退出", text.quit());
            break;
        }
    }

    @Test void logicalFontsAndUnresolvedFamiliesCannotMaskMissingNativeGlyphs() {
        var text = RoomTray.menuText("No such physical menu face", Font.DIALOG, Font.DIALOG_INPUT,
                Font.SERIF, Font.SANS_SERIF, Font.MONOSPACED);
        assertEquals("Open Research Room", text.open());
        assertEquals("Save and Exit", text.quit());
        assertEquals(-1, text.font().canDisplayUpTo(text.open() + text.quit()));
    }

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
            tray.park();
            tray.update();
            assertEquals(1, window.editorRequests);
            window.editing = false;
            tray.close();
            tray.park();
            tray.update();
            assertEquals(0, window.checks);
        }
    }

    @Test void onlyAnExplicitCloseParksEvenAfterTheTrayIsInstalled() throws Exception {
        var window = new TestWindow();
        try (var tray = window.tray) {
            window.iconified = true;
            tray.update();
            assertEquals(0, window.checks);
            window.iconified = false;
            tray.park(() -> true);
            window.drain();
            window.frame();
            assertFalse(window.isShowing());
            assertEquals(1, window.hides);
            tray.reopen();
            window.iconified = true;
            tray.update();
            window.frame();
            assertTrue(window.isShowing());
            assertTrue(window.iconified);
            assertEquals(1, window.hides);
            assertEquals(0, window.minimizes);
            window.iconified = false;
            tray.park();
            window.frame();
            assertFalse(window.isShowing());
            assertEquals(2, window.hides);
        }
    }

    @Test void collisionsWaitForParkingAndShareOneNoticeUntilTheRoomIsReopened() throws Exception {
        var window = new TestWindow();
        var notices = new AtomicInteger();
        var reviews = new AtomicInteger();
        try (var tray = window.tray) {
            tray.collision(() -> fail(), (title, text) -> notices.incrementAndGet());
            var ready = new CompletableFuture<Boolean>();
            try {
                tray.park(ready::join);
                tray.collision(reviews::incrementAndGet, (title, text) -> {
                    if (EventQueue.isDispatchThread()) notices.incrementAndGet();
                });
                window.frame();
            } finally {
                ready.complete(true);
            }
            window.drain();
            assertTrue(window.isShowing());
            assertEquals(0, notices.get());
            window.frame();
            tray.collision(() -> fail(), (title, text) -> notices.incrementAndGet());
            window.drain();
            assertFalse(window.isShowing());
            assertEquals(1, notices.get());
            window.editing = true;
            tray.openReminder();
            assertEquals(1, window.editorRequests);
            assertEquals(0, reviews.get());
            assertFalse(window.isShowing());
            window.editing = false;
            tray.openReminder();
            tray.openReminder();
            assertTrue(window.isShowing());
            assertEquals(1, reviews.get());
            assertEquals(1, window.focusRequests);
            tray.collision(() -> fail(), (title, text) -> notices.incrementAndGet());
            window.iconified = true;
            tray.collision(() -> fail(), (title, text) -> notices.incrementAndGet());
            window.drain();
            assertEquals(1, notices.get());
        }
    }

    @Test void cancellingExitBeforeFirstHideCannotCarryAnOldReminderIntoTheNextStay() throws Exception {
        var window = new TestWindow();
        var notices = new ConcurrentLinkedQueue<String>();
        var reviews = new ConcurrentLinkedQueue<String>();
        try (var tray = window.tray) {
            var ready = new CompletableFuture<Boolean>();
            try {
                tray.park(ready::join);
                tray.collision(() -> reviews.add("old"), (title, text) -> notices.add("old"));
                window.frame();
            } finally {
                ready.complete(true);
            }
            window.drain();
            // The menu can be used before the next frame hides the room. Continue running.
            tray.quit();
            window.frame();
            assertEquals(1, window.exitRequests);
            assertTrue(window.isShowing());
            assertTrue(notices.isEmpty());

            tray.park();
            window.frame();
            tray.collision(() -> reviews.add("new"), (title, text) -> notices.add("new"));
            window.drain();
            assertArrayEquals(new String[]{"new"}, notices.toArray());
            tray.quit();
            tray.openReminder();
            assertArrayEquals(new String[]{"new"}, reviews.toArray());
        }
    }

    @Test void fallbackToTheTaskbarDiscardsAnyPendingReminder() throws Exception {
        var window = new TestWindow();
        var notices = new AtomicInteger();
        try (var tray = window.tray) {
            var ready = new CompletableFuture<Boolean>();
            try {
                tray.park(ready::join);
                tray.collision(() -> fail(), (title, text) -> notices.incrementAndGet());
            } finally {
                ready.complete(false);
            }
            window.drain();
            window.frame();
            tray.collision(() -> fail(), (title, text) -> notices.incrementAndGet());
            window.drain();
            tray.openReminder();
            assertEquals(0, notices.get());
            assertEquals(1, window.minimizes);
            assertEquals(0, window.focusRequests);
        }
    }

    @Test void reopeningOrClosingCancelsAQueuedNotificationBeforeItCanBeDisplayed() throws Exception {
        var window = new TestWindow();
        var notices = new AtomicInteger();
        try (var tray = window.tray) {
            tray.park(() -> true);
            window.drain();
            window.frame();
            var ready = new CompletableFuture<Void>();
            try {
                EventQueue.invokeLater(ready::join);
                tray.collision(() -> fail(), (title, text) -> notices.incrementAndGet());
                tray.reopen();
                tray.openReminder();
                tray.park();
                window.frame();
                tray.collision(() -> fail(), (title, text) -> notices.incrementAndGet());
                tray.close();
            } finally {
                ready.complete(null);
            }
            window.drain();
            tray.openReminder();
            assertEquals(0, notices.get());
            assertEquals(1, window.focusRequests);
        }
    }

    @Test void trayExitReopensTheHiddenRoomForAnEmbeddedForm() throws Exception {
        var window = new TestWindow();
        try (var tray = window.tray) {
            tray.park(() -> true);
            window.drain();
            window.frame();
            assertFalse(window.isShowing());
            var close = new ResearchScene.CloseActions(() -> true, () -> tray.showRoom(() -> fail()),
                    exit -> fail("The form must be resolved first"), () -> fail("Draft discarded"));
            window.requestExit = close::requestExit;
            tray.quit();
            assertTrue(window.isShowing());
            assertEquals(1, window.focusRequests);
            assertEquals(0, window.editorRequests);
        }
    }

    @Test void reopeningWhileInstallationIsPendingCancelsBothHideAndFallback() throws Exception {
        for (boolean installed : new boolean[] {true, false}) {
            var window = new TestWindow();
            try (var tray = window.tray) {
                var ready = new CompletableFuture<Boolean>();
                try {
                    tray.park(ready::join);
                    window.frame();
                    tray.reopen();
                } finally {
                    ready.complete(installed);
                }
                window.drain();
                window.frame();
                assertTrue(window.isShowing());
                assertEquals(0, window.hides);
                assertEquals(0, window.minimizes);
                assertEquals(0, window.focusRequests);
            }
        }
    }

    @Test void anEditorOpenedDuringInstallationCancelsParkingAndReceivesQuitRequests() throws Exception {
        var window = new TestWindow();
        try (var tray = window.tray) {
            tray.quit();
            assertEquals(0, window.exitRequests);
            tray.park(() -> true);
            window.editing = true;
            window.drain();
            window.frame();
            assertEquals(1, window.editorRequests);
            tray.quit();
            assertEquals(2, window.editorRequests);
            assertEquals(0, window.exitRequests);
            window.editing = false;
            window.frame();
            assertTrue(window.isShowing());
            tray.quit();
            assertEquals(1, window.exitRequests);
        }
        window.tray.quit();
        assertEquals(1, window.exitRequests);
    }

    @Test
    @DisabledIf("java.awt.SystemTray#isSupported")
    void closingWithoutATrayFallsBackToTheTaskbarOnce() throws Exception {
        var window = new TestWindow();
        try (var tray = window.tray) {
            tray.park();
            window.drain();
            window.frame();
            window.frame();
            assertTrue(window.isShowing());
            assertTrue(window.iconified);
            assertEquals(1, window.minimizes);
            assertEquals(0, window.hides);
            assertEquals(0, window.focusRequests);
        }
    }

    @Test
    @EnabledIfSystemProperty(named = "laevateinn.test.tray", matches = "true")
    void nativeTrayActivationAndMenuOpenReturnToThePendingDecisionOnlyOnce() throws Exception {
        var window = new TestWindow();
        var reviews = new AtomicInteger();
        try (var tray = window.tray) {
            var icon = window.park(SystemTray.getSystemTray());
            tray.collision(reviews::incrementAndGet);
            window.drain();
            assertFalse(window.isShowing());
            var events = Toolkit.getDefaultToolkit().getSystemEventQueue();
            for (int i = 0; i < 2; i++) events.postEvent(new ActionEvent(icon, ActionEvent.ACTION_PERFORMED, ""));
            window.drain();
            assertTrue(window.isShowing());
            assertEquals(1, reviews.get());
            assertEquals(1, window.focusRequests);
            tray.park();
            window.frame();
            tray.collision(reviews::incrementAndGet, (title, body) -> { throw new SecurityException(); });
            open(icon);
            window.drain();
            assertTrue(window.isShowing());
            assertEquals(2, reviews.get());
            assertEquals(2, window.focusRequests);
        } finally {
            EventQueue.invokeAndWait(() -> { });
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
            var left = first.park(desktop);
            var right = second.park(desktop);
            EventQueue.invokeAndWait(() -> {
                var menu = popup(right);
                assertNull(right.getPopupMenu(), "Windows must not paint the labels through its AWT menu peer");
                var text = RoomTray.menuText(GraphicsEnvironment.getLocalGraphicsEnvironment()
                        .getAvailableFontFamilyNames(Locale.ENGLISH));
                assertEquals(text.font(), menu.item(0).getFont());
                assertEquals(text.font(), menu.item(1).getFont());
                assertEquals(text.open(), menu.item(0).getText());
                assertEquals(text.quit(), menu.item(1).getText());
            });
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

    private static TrayPopup popup(TrayIcon icon) {
        return Arrays.stream(icon.getMouseListeners()).filter(TrayPopup.class::isInstance)
                .map(TrayPopup.class::cast).findFirst().orElseThrow();
    }

    private static void click(TrayIcon icon, int index) throws Exception {
        EventQueue.invokeAndWait(() -> popup(icon).item(index).doClick(0));
    }

    private static final class TestWindow extends GameWindow {
        private final ConcurrentLinkedQueue<Runnable> queue = new ConcurrentLinkedQueue<>();
        private boolean editing;
        private boolean iconified;
        private int hides;
        private int minimizes;
        private int focusRequests;
        private int checks;
        private int editorRequests;
        private int exitRequests;
        private Runnable requestExit = () -> exitRequests++;
        private final RoomTray tray = new RoomTray(this, new BufferedImage(32, 32, BufferedImage.TYPE_INT_ARGB),
                queue::add, () -> editing,
                () -> editorRequests++, () -> requestExit.run());

        TestWindow() {
            super(null);
            setShowing(true);
        }

        TrayIcon park(SystemTray desktop) throws Exception {
            var before = Arrays.asList(desktop.getTrayIcons());
            tray.park();
            drain();
            frame();
            return Arrays.stream(desktop.getTrayIcons()).filter(icon -> !before.contains(icon)).findFirst().orElseThrow();
        }

        void frame() {
            tray.update(() -> hides++, () -> {
                minimizes++;
                iconified = true;
            });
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
