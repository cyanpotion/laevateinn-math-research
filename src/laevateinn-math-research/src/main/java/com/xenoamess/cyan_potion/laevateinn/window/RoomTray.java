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
import java.util.function.Consumer;
import static org.lwjgl.glfw.GLFW.glfwHideWindow;
import static org.lwjgl.glfw.GLFW.glfwRestoreWindow;

/** Keeps normal minimization available until the desktop successfully accepts the restore icon. */
final class RoomTray implements AutoCloseable {
    private final GameWindow window;
    private final Consumer<Runnable> gameQueue;
    private boolean attempted;
    private volatile TrayIcon icon;

    RoomTray(GameWindow window, Consumer<Runnable> gameQueue) {
        this.window = window;
        this.gameQueue = gameQueue;
    }

    void update() {
        if (!window.isShowing() || !window.isIconified()) return;
        if (!attempted) {
            attempted = true;
            EventQueue.invokeLater(this::install);
        } else if (icon != null) {
            glfwHideWindow(window.getWindow());
            window.setShowing(false);
        }
    }

    private void install() {
        try {
            var menu = new PopupMenu();
            var open = new MenuItem("打开研究室");
            open.addActionListener(event -> gameQueue.accept(this::restore));
            menu.add(open);
            var quit = new MenuItem("保存并退出");
            quit.addActionListener(event -> gameQueue.accept(() -> window.getGameManager().shutdown()));
            menu.add(quit);
            var trayIcon = new TrayIcon(notebook(), "Mathematical Days with Dr. Lævateinn", menu);
            trayIcon.setImageAutoSize(true);
            trayIcon.addMouseListener(new MouseAdapter() {
                @Override public void mouseClicked(MouseEvent event) {
                    if (event.getButton() == MouseEvent.BUTTON1) gameQueue.accept(RoomTray.this::restore);
                }
            });
            SystemTray.getSystemTray().add(trayIcon);
            icon = trayIcon;
        } catch (AWTException | UnsupportedOperationException | SecurityException unavailable) {
            System.err.println("系统托盘不可用，已保留普通最小化窗口。");
        }
    }

    private void restore() {
        if (!window.isShowing()) window.showWindow();
        if (window.isIconified()) glfwRestoreWindow(window.getWindow());
        window.focusWindow();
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
        if (attempted) EventQueue.invokeLater(() -> {
            if (icon != null) SystemTray.getSystemTray().remove(icon);
        });
    }
}
