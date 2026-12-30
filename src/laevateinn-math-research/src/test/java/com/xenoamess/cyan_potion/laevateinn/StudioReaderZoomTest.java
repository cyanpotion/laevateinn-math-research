package com.xenoamess.cyan_potion.laevateinn;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Path;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

final class StudioReaderZoomTest {
    @TempDir Path home;

    private ResearchSession reader() throws IOException {
        var s = new ResearchSession(home, home.resolve("profile"), false);
        s.screen = ResearchSession.Screen.READER;
        s.pages = 1;
        s.pdf = new BufferedImage(1080, 1500, BufferedImage.TYPE_INT_RGB);
        return s;
    }

    private static void press(ResearchSession s, String id) {
        assertTrue(s.execute("press", JSON.createObjectNode().put("id", id)).path("ok").asBoolean(), id);
    }

    private static void key(ResearchSession s, String key) {
        assertTrue(s.execute("ui_key", JSON.createObjectNode().put("key", key)).path("ok").asBoolean(), key);
    }

    @Test void zoomKeepsTheReadingCenterAndScrollingMovesInDisplayPixels() throws IOException {
        try (var s = reader()) {
            assertEquals(80, s.state().path("readZoom").asInt());
            assertEquals(580, StudioReader.maxOffset(s.pdf, s.readZoom));
            key(s, "DOWN");
            assertEquals(40, s.readOffset);
            press(s, "scroll_down");
            assertEquals(80, s.readOffset);
            // The displayed centre at 80% corresponds to row 487.5 of the original.
            key(s, "ZOOM_IN");
            assertEquals(90, s.readZoom);
            assertEquals(129, s.readOffset);
            press(s, "reader_fit");
            assertEquals(100, s.state().path("readZoom").asInt());
            assertEquals(178, s.readOffset);
            press(s, "reader_zoom_out");
            key(s, "ZOOM_OUT");
            assertEquals(80, s.readZoom);
            assertEquals(80, s.readOffset);
            press(s, "scroll_up");
            key(s, "UP");
            assertEquals(0, s.readOffset);
        }
    }

    @Test void aWholePageCentersVerticallyAndBothZoomLimitsAreInert() throws IOException {
        try (var s = reader()) {
            var image = s.pdf;
            for (int zoom = 70; zoom >= 10; zoom -= 10) {
                press(s, "reader_zoom_out");
                assertEquals(zoom, s.readZoom);
                assertEquals(0, s.readOffset);
            }
            key(s, "ZOOM_OUT");
            assertEquals(10, s.readZoom);
            assertThrows(IllegalArgumentException.class, () -> press(s, "reader_zoom_out"));
            assertThrows(IllegalArgumentException.class, () -> press(s, "scroll_down"));
            press(s, "reader_zoom_in");
            assertEquals(20, s.readZoom);
            press(s, "reader_fit");
            assertEquals(440, s.readOffset);
            key(s, "ZOOM_IN");
            assertThrows(IllegalArgumentException.class, () -> press(s, "reader_zoom_in"));
            assertEquals(100, s.readZoom);
            assertEquals(440, s.readOffset);
            assertSame(image, s.pdf);
        }
    }

    @Test void theDefaultViewPreservesBothMarginsAndClampsTheLastScroll() throws IOException {
        try (var s = reader()) {
            var image = s.pdf;
            image.setRGB(0, 0, Color.WHITE.getRGB());
            image.setRGB(1079, 0, Color.WHITE.getRGB());
            image.setRGB(0, 1499, Color.WHITE.getRGB());
            image.setRGB(1079, 1499, Color.WHITE.getRGB());
            int left = (1440 - 864) / 2, right = left + 863;
            var frame = s.render();
            for (int x : new int[]{left, right}) assertTrue((frame.getRGB(x, 109) & 255) >= 250);
            assertEquals(0, frame.getRGB(left + 1, 109) & 255);
            s.readOffset = 560;
            press(s, "scroll_down");
            assertEquals(580, s.readOffset);
            frame = s.render();
            for (int x : new int[]{left, right}) assertTrue((frame.getRGB(x, 728) & 255) >= 250);
            press(s, "reader_zoom_out");
            assertEquals(430, s.readOffset);
            assertThrows(IllegalArgumentException.class, () -> press(s, "scroll_down"));
        }
    }
}
