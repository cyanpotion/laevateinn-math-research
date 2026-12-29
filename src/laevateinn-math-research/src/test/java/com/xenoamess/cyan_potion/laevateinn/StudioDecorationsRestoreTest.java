package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.career.Career.Completion;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import java.util.stream.IntStream;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

final class StudioDecorationsRestoreTest {
    private static void restore(Path profile, int count) throws IOException {
        var history = IntStream.range(0, count)
                .mapToObj(i -> new Completion("p" + i, "t" + i, 2, "2025-01-01", Set.of(4))).toList();
        var file = Files.createDirectories(profile.resolve("career")).resolve("shelf.json");
        Files.write(file, JSON.writeValueAsBytes(Map.of("schema", 1, "completions", history)));
    }

    private static void press(ResearchSession room, String id) {
        assertTrue(room.execute("press", JSON.createObjectNode().put("id", id)).path("ok").asBoolean(), id);
    }

    private static int[] shelf(BufferedImage frame) {
        return frame.getRGB(70, 78, 400, 112, null, 0, 400);
    }

    private static int rightEdge(int[] background, int[] decorated) {
        int edge = -1;
        for (int i = 0; i < decorated.length; i++) {
            if (decorated[i] != background[i]) edge = Math.max(edge, i % 400);
        }
        return edge;
    }

    @Test void olderRoomRestoresOnlyEarnedSpinesAndRefreshesCountsBetweenMilestones(@TempDir Path home)
            throws IOException {
        var profile = home.resolve("player");
        var options = Files.createDirectories(profile.resolve("studio")).resolve("room.txt");
        String legacy = "\uFEFF触碰=关\r\n动态光照=关\r\n按时问候=关";
        Files.writeString(options, legacy);
        int[] last;
        try (var room = new ResearchSession(home, profile, false)) {
            var blank = shelf(room.render());
            last = blank;
            int edge = -1;
            for (int count : new int[]{1, 2, 3, 9, 10, 49, 50, 99, 100, 101}) {
                press(room, "career");
                restore(profile, count);
                press(room, "career_refresh");
                press(room, "room");
                var current = shelf(room.render());
                int next = rightEdge(blank, current);
                if (Set.of(1, 3, 10, 50, 100).contains(count)) assertTrue(next > edge, "milestone " + count);
                else assertEquals(edge, next, "unchanged spines at " + count);
                assertFalse(Arrays.equals(last, current), "new book count " + count);
                last = current;
                edge = next;
            }
        }
        try (var reopened = new ResearchSession(home, profile, false)) {
            assertArrayEquals(last, shelf(reopened.render()));
        }
        assertEquals(legacy, Files.readString(options));
    }

    @Test void litShelfNeverLeaksIntoAnotherProfileOrSurvivesAnInvalidArchive(@TempDir Path home)
            throws IOException {
        var player = home.resolve("player");
        restore(player, 100);
        var canvas = new StudioCanvas();
        var night = LocalDateTime.of(2025, 11, 1, 21, 0);
        try (var room = new ResearchSession(home, player, false);
             var guest = new ResearchSession(home, home.resolve("guest"), false)) {
            canvas.paint(room, night);
            int[] earned = shelf(canvas.frame);
            canvas.paint(guest, night);
            int[] empty = shelf(canvas.frame);
            assertFalse(Arrays.equals(earned, empty));
            press(room, "career");
            Path ledger = player.resolve("career/shelf.json");
            Files.writeString(ledger, "{");
            assertThrows(IllegalArgumentException.class, () -> press(room, "career_refresh"));
            press(room, "room");
            canvas.paint(room, night);
            assertArrayEquals(empty, shelf(canvas.frame));
            assertEquals("{", Files.readString(ledger));
        }
    }
}
