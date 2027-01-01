package com.xenoamess.cyan_potion.laevateinn.window;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JPanel;
import javax.swing.KeyStroke;
import javax.swing.SwingConstants;
import java.awt.Color;
import java.awt.Dialog;
import java.awt.Dimension;
import java.awt.GraphicsConfiguration;
import java.awt.GridLayout;
import java.awt.Insets;
import java.awt.MouseInfo;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.Toolkit;
import java.awt.Window;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;

/**
 * Java2D paints the labels directly. Windows AWT native menu peers can substitute boxes
 * even with a matching physical font when the JVM and desktop code pages differ.
 * All methods run on the AWT event thread.
 */
final class TrayPopup extends MouseAdapter implements AutoCloseable {
    private static final Color PAPER = new Color(0xfffaec), INK = new Color(0x143e37);
    private final JPanel entries = new JPanel(new GridLayout(2, 1));
    private final Runnable open;
    private JDialog popup;
    private String title;

    TrayPopup(RoomTray.MenuText style, Runnable open, Runnable quit) {
        this.open = open;
        title = style.open();
        entries.setBorder(BorderFactory.createLineBorder(new Color(0xb08c50)));
        entries.add(item(style, style.open(), open));
        entries.add(item(style, style.quit(), quit));
    }

    void update(RoomTray.MenuText style, String title) {
        this.title = title;
        item(0).setText(style.open());
        item(1).setText(style.quit());
        for (int i = 0; i < 2; i++) item(i).setFont(style.font());
        if (popup != null) {
            popup.setTitle(title);
            popup.pack();
        }
    }

    JButton item(int index) { return (JButton) entries.getComponent(index); }

    private JButton item(RoomTray.MenuText style, String label, Runnable action) {
        var button = new JButton(label);
        button.setFont(style.font());
        button.setHorizontalAlignment(SwingConstants.LEADING);
        button.setBorder(BorderFactory.createEmptyBorder(8, 18, 8, 26));
        button.setContentAreaFilled(false);
        button.setOpaque(true);
        button.getModel().addChangeListener(event -> {
            boolean hot = button.getModel().isRollover() || button.getModel().isArmed();
            button.setForeground(hot ? PAPER : INK);
            button.setBackground(hot ? INK : PAPER);
        });
        button.setBackground(PAPER);
        button.setForeground(INK);
        button.setRolloverEnabled(true);
        button.addActionListener(event -> {
            close();
            action.run();
        });
        return button;
    }

    @Override public void mouseClicked(MouseEvent event) {
        if (event.getButton() == MouseEvent.BUTTON1) {
            close();
            open.run();
        }
    }

    @Override public void mouseReleased(MouseEvent event) {
        if (event.getButton() != MouseEvent.BUTTON3 && !event.isPopupTrigger()) return;
        var pointer = MouseInfo.getPointerInfo();
        if (pointer != null) show(pointer.getLocation(), pointer.getDevice().getDefaultConfiguration());
    }

    JDialog show(Point anchor, GraphicsConfiguration screen) {
        close();
        var dialog = new JDialog((Window) null, title, Dialog.ModalityType.MODELESS, screen);
        dialog.setUndecorated(true);
        dialog.setType(Window.Type.POPUP);
        dialog.setAlwaysOnTop(true);
        dialog.setDefaultCloseOperation(JDialog.DISPOSE_ON_CLOSE);
        dialog.setContentPane(entries);
        dialog.getRootPane().registerKeyboardAction(e -> close(), KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0),
                JComponent.WHEN_IN_FOCUSED_WINDOW);
        dialog.addWindowFocusListener(new WindowAdapter() {
            @Override public void windowLostFocus(WindowEvent e) {
                if (popup == dialog) close();
            }
        });
        dialog.pack();
        dialog.setLocation(position(anchor, dialog.getSize(), screen.getBounds(),
                Toolkit.getDefaultToolkit().getScreenInsets(screen)));
        popup = dialog;
        dialog.setVisible(true);
        dialog.toFront();
        item(0).requestFocusInWindow();
        return dialog;
    }

    static Point position(Point anchor, Dimension size, Rectangle screen, Insets insets) {
        int left = screen.x + insets.left, top = screen.y + insets.top;
        int right = screen.x + screen.width - insets.right, bottom = screen.y + screen.height - insets.bottom;
        int x = anchor.x + size.width <= right ? anchor.x : anchor.x - size.width;
        int y = anchor.y + size.height <= bottom ? anchor.y : anchor.y - size.height;
        return new Point(Math.clamp(x, left, Math.max(left, right - size.width)),
                Math.clamp(y, top, Math.max(top, bottom - size.height)));
    }

    @Override public void close() {
        var dialog = popup;
        popup = null;
        if (dialog != null) dialog.dispose();
    }
}
