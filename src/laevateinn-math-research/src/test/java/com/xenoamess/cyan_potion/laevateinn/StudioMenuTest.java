package com.xenoamess.cyan_potion.laevateinn;

import java.awt.Rectangle;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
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
                assertControls(canvas, "post", "calendar", "calendar_edit", "moment", "room_options", "voice_options", "resources", "guide");
                var left = canvas.find("resources");
                var right = canvas.find("guide");
                assertEquals(left.y(), right.y());
                assertEquals(canvas.find("post").x(), left.x());
                assertEquals(canvas.find("calendar").x(), right.x());
            }
        }
    }

    @Test void guideKeepsTheResearchRouteAndExistingHelpOnOnePage() throws IOException {
        var canvas = new StudioCanvas();
        canvas.g = canvas.frame.createGraphics();
        try {
            StudioMenu.guide(canvas);
        } finally {
            canvas.g.dispose();
        }
        assertControls(canvas, "keymap");
        // Draw on a transparent frame so a misplaced row or a lost line gap is visible.
        int bands = 0;
        boolean previous = false;
        for (int y = 0; y < canvas.frame.getHeight(); y++) {
            boolean ink = false;
            for (int x = 0; x < canvas.frame.getWidth(); x++) {
                if (canvas.frame.getRGB(x, y) >>> 24 == 0) continue;
                assertTrue(PANEL.contains(x, y), "Guide exceeds the paper panel");
                if ((y >= 206 && y < 300 || y >= 334 && y < 498) && x >= 284 && x < 293) {
                    fail("Shortcut labels must stay clear of their descriptions");
                }
                ink = true;
            }
            if (ink && !previous) bands++;
            previous = ink;
        }
        // Title, four headings, four routes, seven shortcuts, three storage/exit and three account lines.
        assertTrue(bands >= 1 + 4 + 4 + 7 + 3 + 3, "Guide lines must remain separate");
    }

    @Test void guideLeadsToAccountSetupBeforeAnyPlanCheck(@TempDir Path home) throws IOException {
        try (var session = new ResearchSession(home, home.resolve("profile"), false)) {
            press(session, "more", "MORE");
            press(session, "guide", "GUIDE");
            press(session, "settings", "SETTINGS");
            assertFalse(session.state().path("controls").valueStream()
                    .anyMatch(c -> "account_test".equals(c.path("id").asText())));
            press(session, "accounts", "ACCOUNTS");
            assertTrue(session.state().path("controls").valueStream()
                    .anyMatch(c -> "account_add".equals(c.path("id").asText()) && c.path("nativeOnly").asBoolean()));
        }
    }

    @Test void guideRoutesAndEscapeMatchDailyActivityDestinations(@TempDir Path home) throws IOException {
        try (var session = new ResearchSession(home, home.resolve("profile"), false)) {
            press(session, "more", "MORE");
            press(session, "guide", "GUIDE");
            key(session, "ESCAPE", "MORE");
            press(session, "post", "POST");
            key(session, "ESCAPE", "MORE");
            press(session, "moment", "REPORT");
            key(session, "ESCAPE", "MORE");
            press(session, "calendar", "REPORT");
            key(session, "ESCAPE", "MORE");
            key(session, "ESCAPE", "ROOM");
            press(session, "more", "MORE");
            key(session, "ALT+2", "POOL");
            assertTrue(session.state().required("deckOpen").asBoolean());
            session.execute("add_topic", JSON.createObjectNode().put("title", "Paths").put("question", "Count paths."));
            key(session, "TAB", "POOL");
            assertTrue(session.state().path("trash").asBoolean());
            key(session, "TAB", "POOL");
            assertFalse(session.state().path("trash").asBoolean());
            key(session, "ALT+3", "LIBRARY");
            key(session, "ALT+4", "SETTINGS");
            key(session, "ALT+1", "ROOM");
        }
    }

    private static void press(ResearchSession session, String id, String screen) {
        session.execute("press", JSON.createObjectNode().put("id", id));
        assertEquals(screen, session.state().path("screen").textValue(), id);
    }

    private static void key(ResearchSession session, String key, String screen) {
        session.execute("ui_key", JSON.createObjectNode().put("key", key));
        assertEquals(screen, session.state().path("screen").textValue(), key);
    }

    private static void assertControls(StudioCanvas canvas, String... expected) {
        assertEquals(List.of(expected), canvas.controls.stream().map(StudioCanvas.Control::id).toList());
        var drawn = new ArrayList<Rectangle>();
        for (var control : canvas.controls) {
            assertEquals(List.of("keymap", "room_options", "voice_options", "calendar_edit").contains(control.id()), control.nativeOnly());
            var rect = new Rectangle(control.x(), control.y(), control.w(), control.h());
            assertTrue(PANEL.contains(rect));
            assertFalse(drawn.stream().anyMatch(rect::intersects));
            drawn.add(rect);
            assertEquals(control.id(), canvas.hit((int) rect.getCenterX(), (int) rect.getCenterY()));
        }
    }
}
