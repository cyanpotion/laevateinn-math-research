package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.story.StoryBook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.awt.Color;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Path;
import java.time.LocalDate;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

final class StudioCalendarStoryLayoutTest {
    // The game scales one logical canvas with linear filtering. Sample it at half size.
    private static BufferedImage small(BufferedImage source) {
        var image = new BufferedImage(720, 450, BufferedImage.TYPE_INT_RGB);
        var g = image.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.drawImage(source, 0, 0, 720, 450, null);
        } finally {
            g.dispose();
        }
        return image;
    }

    private static boolean ink(BufferedImage image, int left, int top, int right, int bottom) {
        for (int y = top; y < bottom; y++) {
            for (int x = left; x < right; x++) {
                if ((image.getRGB(x, y) >> 16 & 255) < 160) return true;
            }
        }
        return false;
    }

    @Test void allUnlockedChapterTitlesFitBeforeTheirButtons(@TempDir Path profile) throws IOException {
        var story = new StudioStory(profile);
        story.open(100, 100, false);
        var chapters = StoryBook.chapters();
        for (int i = 1; i < chapters.size(); i++) {
            story.press("story_chapter_" + i);
            story.press("story_skip");
        }
        var c = new StudioCanvas();
        c.g = c.frame.createGraphics();
        try {
            c.g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            story.paint(c, false);
            var view = small(c.frame);
            for (int i = 0; i < chapters.size(); i++) {
                var button = c.find("story_chapter_" + (i + 1));
                assertNotNull(button);
                // Measure the full label with the same title font outside the visible canvas.
                String title = chapters.get(i).title();
                c.title(title, 0, -100, 23, Color.BLACK);
                int end = (166 + c.g.getFontMetrics().stringWidth(title)) / 2;
                int top = button.y() / 2;
                int right = button.x() / 2;
                assertTrue(end <= right - 6, button.id());
                assertTrue(ink(view, end - 12, top, end + 1, top + 20), button.id());
                assertFalse(ink(view, right - 5, top, right, top + 20), button.id());
            }
        } finally {
            c.g.dispose();
        }
    }

    @Test void wrappedCalendarKeepsTheLastRowsClearOfThePageControls(@TempDir Path home) throws IOException {
        var profile = home.resolve("profile");
        var day = LocalDate.now();
        var form = new StringBuilder(StudioCalendar.template(profile, day));
        for (int i = 0; i < 35; i++) {
            form.append(day.plusDays(i)).append(" | 待办 | ").append("核对引理").append(i);
            if (i == 9) form.append("边界条件".repeat(40));
            form.append('\n');
        }
        assertTrue(StudioCalendar.save(profile, day, form.toString()).startsWith("已保存"));
        try (var room = new ResearchSession(home, profile, false)) {
            press(room, "daily");
            press(room, "calendar");
            press(room, "calendar_summary");
            int visibleRows = 0;
            for (int page = 0; page < 3; page++) {
                if (page > 0) press(room, "report_next");
                var view = small(room.render());
                assertEquals(page, room.reportPage);
                assertTrue(ink(view, 39, 61, 110, 82), "calendar heading");
                assertTrue(ink(view, 206, 334, 257, 351), "page counter");
                assertFalse(ink(view, 420, 90, 432, 317), "right margin");
                assertFalse(ink(view, 39, 318, 415, 327), "gap above the page controls");
                for (int row = 0; row < 16; row++) {
                    int top = 91 + row * 14;
                    if (ink(view, 40, top, 418, top + 13)) visibleRows++;
                }
            }
            assertTrue(visibleRows > room.report.lines().filter(line -> !line.isBlank()).count(),
                    "A long reminder continues on another row");
            assertFalse(room.state().path("controls").valueStream()
                    .anyMatch(button -> "report_next".equals(button.path("id").asText())));
        }
    }

    private static void press(ResearchSession room, String id) {
        assertTrue(room.execute("press", JSON.createObjectNode().put("id", id)).path("ok").asBoolean(), id);
    }
}
