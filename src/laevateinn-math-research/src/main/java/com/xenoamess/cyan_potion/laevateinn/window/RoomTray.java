package com.xenoamess.cyan_potion.laevateinn.window;

import com.xenoamess.cyan_potion.base.GameWindow;
import java.awt.AWTException;
import java.awt.Color;
import java.awt.EventQueue;
import java.awt.MenuItem;
import java.awt.PopupMenu;
import java.awt.SystemTray;
import java.awt.TrayIcon;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.beans.PropertyChangeListener;
import java.util.Arrays;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import static org.lwjgl.glfw.GLFW.GLFW_FALSE;
import static org.lwjgl.glfw.GLFW.GLFW_FOCUS_ON_SHOW;
import static org.lwjgl.glfw.GLFW.glfwHideWindow;
import static org.lwjgl.glfw.GLFW.glfwRestoreWindow;
import static org.lwjgl.glfw.GLFW.glfwSetWindowAttrib;

/** Keeps normal minimization available until the desktop successfully accepts the restore icon. */
final class RoomTray implements AutoCloseable {
    private final GameWindow window;
    private final Consumer<Runnable> gameQueue;
    private final BooleanSupplier editing;
    private final Runnable revealEditor;
    private final Runnable requestExit;
    private boolean attempted;
    private boolean restoring;
    private volatile boolean closed;
    private volatile boolean available;

    // AWT owns the icon and its subscriptions. Never query or mutate GLFW state on that thread.
    private SystemTray owner;
    private TrayIcon icon;
    private final PropertyChangeListener watch = event ->
            EventQueue.invokeLater(() -> checkAvailability(event.getNewValue()));

    private void checkAvailability(Object value) {
        if (owner == null || closed) return;
        if (value == null || !Arrays.asList(owner.getTrayIcons()).contains(icon)) {
            uninstall();
            gameQueue.accept(() -> {
                // Restore the taskbar entry without taking focus from another application.
                restoring = false;
                if (!closed && !window.isShowing()) window.showWindow();
            });
        }
    }

    RoomTray(GameWindow window, Consumer<Runnable> gameQueue, BooleanSupplier editing, Runnable revealEditor,
             Runnable requestExit) {
        this.window = window;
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

    boolean pollMinimize() {
        if (closed || editing.getAsBoolean() || !window.isShowing()) return false;
        // The window manager may acknowledge a restore after the tray callback's game frame.
        if (!restoring) return window.isIconified();
        finishRestore();
        return false;
    }

    void update() {
        if (!pollMinimize()) return;
        if (!attempted) {
            attempted = true;
            EventQueue.invokeLater(this::install);
        } else if (available) {
            // Only an explicit open request should focus this window.
            glfwSetWindowAttrib(window.getWindow(), GLFW_FOCUS_ON_SHOW, GLFW_FALSE);
            glfwHideWindow(window.getWindow());
            window.setShowing(false);
        }
    }

    private void uninstall() {
        available = false;
        if (owner == null) return;
        owner.removePropertyChangeListener("trayIcons", watch);
        owner.removePropertyChangeListener("systemTray", watch);
        owner.remove(icon);
        icon = null;
        owner = null;
    }

    private void install() {
        if (closed) return;
        try {
            owner = SystemTray.getSystemTray();
            var menu = new PopupMenu();
            var open = new MenuItem("打开研究室");
            open.addActionListener(event -> gameQueue.accept(this::restore));
            menu.add(open);
            var quit = new MenuItem("保存并退出");
            quit.addActionListener(event -> gameQueue.accept(() -> {
                if (!closed && available && !returnToEditor()) requestExit.run();
            }));
            menu.add(quit);
            icon = new TrayIcon(notebook(), "Mathematical Days with Dr. Lævateinn", menu);
            icon.setImageAutoSize(true);
            icon.addMouseListener(new MouseAdapter() {
                @Override public void mouseClicked(MouseEvent event) {
                    if (event.getButton() == MouseEvent.BUTTON1) gameQueue.accept(RoomTray.this::restore);
                }
            });
            owner.addPropertyChangeListener("trayIcons", watch);
            owner.addPropertyChangeListener("systemTray", watch);
            owner.add(icon);
            available = true;
        } catch (AWTException | UnsupportedOperationException | SecurityException unavailable) {
            uninstall();
            System.err.println("系统托盘不可用，已保留普通最小化窗口。");
        }
    }

    private void restore() {
        if (closed || !available || returnToEditor()) return;
        showRoom(this::unminimize);
    }

    private void unminimize() {
        glfwRestoreWindow(window.getWindow());
    }

    void reopen() {
        reopen(this::unminimize);
    }

    // A second launch also works without a tray icon. Leave a visible room in the background.
    void reopen(Runnable unminimize) {
        if (closed || returnToEditor()) return;
        if (!window.isShowing() || window.isIconified()) showRoom(unminimize);
    }

    void showRoom(Runnable unminimize) {
        if (!window.isShowing()) window.showWindow();
        if (window.isIconified()) unminimize.run();
        finishRestore();
    }

    private void finishRestore() {
        restoring = window.isIconified();
        if (!restoring) window.focusWindow();
    }

    private static BufferedImage notebook() {
        var image = new BufferedImage(32, 32, BufferedImage.TYPE_INT_ARGB);
        var g = image.createGraphics();
        try {
            g.setColor(new Color(0x134739));
            g.fillRoundRect(3, 1, 26, 30, 6, 6);
            g.setColor(new Color(0xf8d890));
            g.fillRect(7, 2, 2, 28);
            g.fillRect(14, 9, 10, 2);
            g.fillRect(14, 15, 6, 2);
        } finally {
            g.dispose();
        }
        return image;
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        if (attempted) EventQueue.invokeLater(this::uninstall);
    }
}
