package com.xenoamess.cyan_potion.laevateinn;

import java.awt.Rectangle;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

final class StudioMenuTest {
    private static final Rectangle PANEL = new Rectangle(58, 115, 807, 598);

    @Test void menuKeepsEveryDestinationAvailableDuringARequest(@TempDir Path home) throws IOException {
        try (var session = new ResearchSession(home, home.resolve("profile"), false)) {
            var canvas = new StudioCanvas();
            for (String progress : List.of("", "正在使用 ChatGPT 方案")) {
                session.progress = progress;
                canvas.controls.clear();
                canvas.g = canvas.frame.createGraphics();
                try {
                    StudioMenu.paint(canvas, session);
                } finally {
                    canvas.g.dispose();
                }
                assertControls(canvas, "prologue", "resources", "accounts", "guide");
            }
        }
    }

    @Test void guideOffersOnlyTheReturnToMenuControl() throws IOException {
        var canvas = new StudioCanvas();
        canvas.g = canvas.frame.createGraphics();
        try {
            StudioMenu.guide(canvas);
        } finally {
            canvas.g.dispose();
        }
        assertControls(canvas, "more");
    }

    private static void assertControls(StudioCanvas canvas, String... expected) {
        assertEquals(List.of(expected), canvas.controls.stream().map(StudioCanvas.Control::id).toList());
        var drawn = new ArrayList<Rectangle>();
        for (var control : canvas.controls) {
            assertFalse(control.nativeOnly());
            var rect = new Rectangle(control.x(), control.y(), control.w(), control.h());
            assertTrue(PANEL.contains(rect));
            assertFalse(drawn.stream().anyMatch(rect::intersects));
            drawn.add(rect);
            assertEquals(control.id(), canvas.hit((int) rect.getCenterX(), (int) rect.getCenterY()));
        }
    }
}
