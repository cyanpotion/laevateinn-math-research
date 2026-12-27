package com.xenoamess.cyan_potion.laevateinn.window;

import com.xenoamess.cyan_potion.base.GameWindow;
import java.awt.AWTException;
import java.awt.Color;
import java.awt.EventQueue;
import java.awt.Font;
import java.awt.GraphicsEnvironment;
import java.awt.MenuItem;
import java.awt.PopupMenu;
import java.awt.SystemTray;
import java.awt.TrayIcon;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.beans.PropertyChangeListener;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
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
    private final Consumer<Runnable> gameQueue;
    private final BooleanSupplier editing;
    private final Runnable revealEditor;
    private final Runnable requestExit;
    private boolean parking;
    private boolean restoring;
    private volatile boolean closed;
    private volatile IconState state = IconState.NEW;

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

    void park() {
        park(this::install);
    }

    void park(BooleanSupplier install) {
        if (closed) return;
        parking = !returnToEditor() && window.isShowing();
        if (!parking) return;
        restoring = false;
        if (state == IconState.NEW) {
            state = IconState.INSTALLING;
            EventQueue.invokeLater(() -> {
                if (!closed) state = install.getAsBoolean() ? IconState.READY : IconState.UNAVAILABLE;
            });
        }
    }

    void update() {
        if (parking || restoring) update(this::hide, () -> glfwIconifyWindow(window.getWindow()));
    }

    void update(Runnable hide, Runnable minimize) {
        if (closed) return;
        if (restoring && !editing.getAsBoolean() && window.isShowing()) finishRestore();
        if (!parking) return;
        if (returnToEditor() || !window.isShowing()) {
            parking = false;
            return;
        }
        if (state == IconState.INSTALLING) return;
        parking = false;
        if (state == IconState.READY) {
            hide.run();
            window.setShowing(false);
        } else if (!window.isIconified()) minimize.run();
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
        owner.remove(icon);
        icon = null;
        owner = null;
    }

    record MenuText(Font font, String open, String quit) {}

    static MenuText menuText(String... families) {
        var installed = Arrays.asList(families);
        var ordered = new LinkedHashSet<>(List.of("Microsoft YaHei UI", "Microsoft YaHei", "SimSun", "SimHei",
                "Noto Sans CJK SC", "Source Han Sans SC", "PingFang SC"));
        ordered.retainAll(installed);
        ordered.addAll(installed);
        // Java's logical fonts can report full coverage via fallback faces the native menu cannot use.
        var logical = List.of(Font.DIALOG, Font.DIALOG_INPUT, Font.SERIF, Font.SANS_SERIF, Font.MONOSPACED);
        String open = "打开研究室", quit = "保存并退出";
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
            var text = menuText(GraphicsEnvironment.getLocalGraphicsEnvironment()
                    .getAvailableFontFamilyNames(Locale.ENGLISH));
            var menu = new PopupMenu();
            menu.setFont(text.font());
            var open = new MenuItem(text.open());
            open.setFont(text.font());
            open.addActionListener(event -> gameQueue.accept(this::restore));
            menu.add(open);
            var quit = new MenuItem(text.quit());
            quit.setFont(text.font());
            quit.addActionListener(event -> gameQueue.accept(this::quit));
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
            return true;
        } catch (AWTException | UnsupportedOperationException | SecurityException unavailable) {
            uninstall();
            System.err.println("系统托盘不可用，已保留普通最小化窗口。");
            return false;
        }
    }

    void quit() {
        if (closed || state != IconState.READY) return;
        parking = false;
        if (!returnToEditor()) requestExit.run();
    }

    private void restore() {
        if (closed || state != IconState.READY) return;
        parking = false;
        if (!returnToEditor()) showRoom(this::unminimize);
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
        parking = false;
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
        if (state != IconState.NEW) EventQueue.invokeLater(this::uninstall);
    }
}
