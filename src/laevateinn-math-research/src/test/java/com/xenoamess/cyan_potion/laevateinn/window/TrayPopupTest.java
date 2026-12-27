package com.xenoamess.cyan_potion.laevateinn.window;

import java.awt.Dimension;
import java.awt.EventQueue;
import java.awt.GraphicsEnvironment;
import java.awt.Insets;
import java.awt.Point;
import java.awt.Rectangle;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

final class TrayPopupTest {
    @Test void staysOnTheClickedMonitorAndAvoidsTheTaskbar() {
        var panel = new Dimension(144, 78);
        var screen = new Rectangle(-1920, 100, 1920, 1080);
        var taskbar = new Insets(0, 0, 48, 0);
        assertEquals(new Point(-164, 1054), TrayPopup.position(new Point(-20, 1172), panel, screen, taskbar));
        assertEquals(new Point(-1920, 100), TrayPopup.position(new Point(-1920, 100), panel, screen, taskbar));
        assertEquals(new Point(-1880, 100), TrayPopup.position(new Point(-1900, 100), panel, screen,
                new Insets(0, 40, 0, 0)));
    }

    @Test void renderedItemsAreIndependentAndOnlyActivateTheChosenAction() throws Exception {
        EventQueue.invokeAndWait(() -> {
            var style = RoomTray.menuText(GraphicsEnvironment.getLocalGraphicsEnvironment()
                    .getAvailableFontFamilyNames(Locale.ENGLISH));
            var opens = new AtomicInteger();
            var quits = new AtomicInteger();
            try (var popup = new TrayPopup(style, opens::incrementAndGet, quits::incrementAndGet)) {
                assertEquals(style.open(), popup.item(0).getText());
                assertEquals(style.quit(), popup.item(1).getText());
                for (int i = 0; i < 2; i++) {
                    var button = popup.item(i);
                    assertEquals(-1, button.getFont().canDisplayUpTo(button.getText()));
                    assertTrue(button.getPreferredSize().width > button.getFontMetrics(style.font())
                            .stringWidth(button.getText()));
                }
                popup.item(0).doClick(0);
                assertEquals(1, opens.get());
                assertEquals(0, quits.get());
                popup.item(1).doClick(0);
                assertEquals(1, quits.get());
                assertEquals(1, opens.get());
            }
        });
    }
}
