package com.xenoamess.cyan_potion.laevateinn.window;

import com.xenoamess.cyan_potion.i18n.I18n;
import com.xenoamess.cyan_potion.laevateinn.StudioLanguage;

import com.xenoamess.cyan_potion.base.GameWindow;
import java.awt.AWTException;
import java.awt.EventQueue;
import java.awt.Font;
import java.awt.GraphicsEnvironment;
import java.awt.Image;
import java.awt.SystemTray;
import java.awt.TrayIcon;
import java.awt.image.BufferedImage;
import java.beans.PropertyChangeListener;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import static org.lwjgl.glfw.GLFW.GLFW_FALSE;
import static org.lwjgl.glfw.GLFW.GLFW_FOCUS_ON_SHOW;
import static org.lwjgl.glfw.GLFW.glfwHideWindow;
import static org.lwjgl.glfw.GLFW.glfwIconifyWindow;
import static org.lwjgl.glfw.GLFW.glfwRestoreWindow;
import static org.lwjgl.glfw.GLFW.glfwSetWindowAttrib;

/** Only an explicit close request can park the room. Ordinary minimization stays on the taskbar. */
final class RoomTray implements AutoCloseable {
    private enum IconState { NEW, INSTALLING, READY, UNAVAILABLE }
    private final GameWindow window;
    private final I18n texts;
    private long menuRevision = -1;
    private final BufferedImage emblem;
    private final Consumer<Runnable> gameQueue;
    private final BooleanSupplier editing;
    private final Runnable revealEditor;
    private final Runnable requestExit;
    private boolean parking;
    private boolean restoring;
    private volatile boolean closed;
    private volatile IconState state = IconState.NEW;
    private volatile Reminder reminder;

    private record Reminder(Runnable review, BiConsumer<String, String> display) { }

    // AWT owns the icon and its subscriptions. Never query or mutate GLFW state on that thread.
    private SystemTray owner;
    private TrayIcon icon;
    private TrayPopup popup;
    private final PropertyChangeListener watch = event ->
            EventQueue.invokeLater(() -> checkAvailability(event.getNewValue()));

    private void checkAvailability(Object value) {
        if (owner == null || closed) return;
        if (value == null || !Arrays.asList(owner.getTrayIcons()).contains(icon)) {
            uninstall();
            gameQueue.accept(() -> {
                // Restore the taskbar entry without taking focus from another application.
                restoring = false;
                reminder = null;
                if (!closed && !window.isShowing()) window.showWindow();
            });
        }
    }

    RoomTray(GameWindow window, BufferedImage emblem, Consumer<Runnable> gameQueue, BooleanSupplier editing,
             Runnable revealEditor, Runnable requestExit) {
        this(window, emblem, gameQueue, editing, revealEditor, requestExit, StudioLanguage.chinese());
    }

    RoomTray(GameWindow window, BufferedImage emblem, Consumer<Runnable> gameQueue, BooleanSupplier editing,
             Runnable revealEditor, Runnable requestExit, I18n texts) {
        this.texts = texts;
        this.window = window;
        this.emblem = emblem;
        this.gameQueue = gameQueue;
        this.editing = editing;
        this.revealEditor = revealEditor;
        this.requestExit = requestExit;
    }

    // Check when the queued request actually runs. A form may have opened since the tray click.
    boolean returnToEditor() {
        if (closed || !editing.getAsBoolean()) return false;
        revealEditor.run();
        return true;
    }

    void park() {
        park(this::install);
    }

    void park(BooleanSupplier install) {
        if (closed) return;
        if (returnToEditor() || !window.isShowing()) {
            cancelParking();
            return;
        }
        parking = true;
        restoring = false;
        if (state == IconState.NEW) {
            state = IconState.INSTALLING;
            EventQueue.invokeLater(() -> {
                if (!closed) state = install.getAsBoolean() ? IconState.READY : IconState.UNAVAILABLE;
            });
        }
    }

    void update() {
        // A previously installed icon remains alive while the room is visible.
        if (state == IconState.READY && menuRevision != texts.revision()) {
            menuRevision = texts.revision();
            EventQueue.invokeLater(() -> {
                if (!closed && popup != null) {
                    popup.update(currentMenu(), texts.get("native.tray.title"));
                    icon.setToolTip(texts.get("laevateinn.title"));
                }
            });
        }
        if (parking || restoring) update(this::hide, () -> glfwIconifyWindow(window.getWindow()));
    }

    void update(Runnable hide, Runnable minimize) {
        if (closed) return;
        if (restoring && !editing.getAsBoolean() && window.isShowing()) finishRestore();
        if (!parking) return;
        if (returnToEditor() || !window.isShowing()) {
            cancelParking();
            return;
        }
        if (state == IconState.INSTALLING) return;
        parking = false;
        if (state == IconState.READY) {
            hide.run();
            window.setShowing(false);
            notifyParked();
        } else {
            reminder = null;
            if (!window.isIconified()) minimize.run();
        }
    }

    void collision(Runnable review) {
        collision(review, (title, text) -> icon.displayMessage(title, text, TrayIcon.MessageType.WARNING));
    }

    // A single reminder per stay in the tray. Keep the first waiting paper as its destination.
    void collision(Runnable review, BiConsumer<String, String> display) {
        if (closed || reminder != null || state == IconState.UNAVAILABLE) return;
        if (!parking && (state != IconState.READY || window.isShowing())) return;
        reminder = new Reminder(review, display);
        if (!parking) notifyParked();
    }

    private void notifyParked() {
        var pending = reminder;
        if (pending == null) return;
        EventQueue.invokeLater(() -> {
            if (closed || state != IconState.READY || pending != reminder) return;
            try {
                pending.display().accept(texts.get("native.tray.collision"), texts.get("native.tray.review"));
            } catch (RuntimeException unavailable) {
                // Desktop notifications are optional. The decision stays in the research journal.
            }
        });
    }

    private void hide() {
        // Only an explicit open request should focus this window.
        glfwSetWindowAttrib(window.getWindow(), GLFW_FOCUS_ON_SHOW, GLFW_FALSE);
        glfwHideWindow(window.getWindow());
    }

    private void uninstall() {
        state = IconState.UNAVAILABLE;
        if (owner == null) return;
        owner.removePropertyChangeListener("trayIcons", watch);
        owner.removePropertyChangeListener("systemTray", watch);
        if (popup != null) {
            icon.removeMouseListener(popup);
            popup.close();
            popup = null;
        }
        if (icon != null) owner.remove(icon);
        icon = null;
        owner = null;
    }

    record MenuText(Font font, String open, String quit) {}

    private MenuText currentMenu() {
        return menuText(texts, GraphicsEnvironment.getLocalGraphicsEnvironment()
                .getAvailableFontFamilyNames(Locale.ENGLISH));
    }

    static MenuText menuText(String... families) { return menuText(StudioLanguage.chinese(), families); }

    static MenuText menuText(I18n texts, String... families) {
        var installed = Arrays.asList(families);
        var ordered = new LinkedHashSet<>(List.of("Microsoft YaHei UI", "Microsoft YaHei", "SimSun", "SimHei",
                "Noto Sans CJK SC", "Source Han Sans SC", "PingFang SC"));
        ordered.retainAll(installed);
        ordered.addAll(installed);
        // Java's logical fonts can report full coverage via fallback faces the native menu cannot use.
        var logical = List.of(Font.DIALOG, Font.DIALOG_INPUT, Font.SERIF, Font.SANS_SERIF, Font.MONOSPACED);
        String open = texts.get("native.tray.open"), quit = texts.get("native.tray.quit");
        for (String family : ordered) {
            var font = new Font(family, Font.PLAIN, 14);
            if (logical.contains(font.getFamily(Locale.ENGLISH))) continue;
            if (font.canDisplayUpTo(open + quit) < 0) return new MenuText(font, open, quit);
        }
        var latin = new Font(installed.contains("Segoe UI") ? "Segoe UI" : Font.DIALOG, Font.PLAIN, 14);
        return new MenuText(latin, "Open Research Room", "Save and Exit");
    }

    private boolean install() {
        try {
            owner = SystemTray.getSystemTray();
            var text = currentMenu();
            popup = new TrayPopup(text, () -> gameQueue.accept(this::restore), () -> gameQueue.accept(this::quit));
            popup.update(text, texts.get("native.tray.title"));
            var size = owner.getTrayIconSize();
            var scaled = emblem.getScaledInstance(size.width, size.height, Image.SCALE_AREA_AVERAGING);
            icon = new TrayIcon(scaled, texts.get("laevateinn.title"));
            icon.setImageAutoSize(true);
            icon.addMouseListener(popup);
            icon.addActionListener(event -> gameQueue.accept(this::openReminder));
            owner.addPropertyChangeListener("trayIcons", watch);
            owner.addPropertyChangeListener("systemTray", watch);
            owner.add(icon);
            return true;
        } catch (AWTException | UnsupportedOperationException | SecurityException unavailable) {
            uninstall();
            System.err.println(texts.get("native.tray.unavailable"));
            return false;
        }
    }

    // A collision can arrive during icon installation. If we stay visible, that reminder
    // must not be carried over to the next stay. Keep reminders for an already hidden room.
    private void cancelParking() {
        if (!parking) return;
        parking = false;
        reminder = null;
    }

    void quit() {
        if (closed || state != IconState.READY) return;
        cancelParking();
        if (!returnToEditor()) requestExit.run();
    }

    void openReminder() {
        if (reminder != null) restore();
    }

    private void restore() {
        if (closed || state != IconState.READY) return;
        var pending = reminder;
        cancelParking();
        if (returnToEditor()) return;
        showRoom(this::unminimize);
        if (pending != null) pending.review().run();
    }

    private void unminimize() {
        glfwRestoreWindow(window.getWindow());
    }

    void reopen() {
        reopen(this::unminimize);
    }

    // A second launch also works without a tray icon. Leave a visible room in the background.
    void reopen(Runnable unminimize) {
        // A launch can arrive while AWT is still installing the icon for a close request.
        cancelParking();
        if (closed || returnToEditor()) return;
        reminder = null;
        if (!window.isShowing() || window.isIconified()) showRoom(unminimize);
    }

    void showRoom(Runnable unminimize) {
        reminder = null;
        if (!window.isShowing()) window.showWindow();
        if (window.isIconified()) unminimize.run();
        finishRestore();
    }

    private void finishRestore() {
        restoring = window.isIconified();
        if (!restoring) window.focusWindow();
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        reminder = null;
        if (state != IconState.NEW) EventQueue.invokeLater(this::uninstall);
    }
}
