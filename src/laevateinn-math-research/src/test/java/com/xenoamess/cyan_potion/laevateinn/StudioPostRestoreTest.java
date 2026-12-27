package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

final class StudioPostRestoreTest {
    private static final LocalDate FIRST = LocalDate.of(2028, 3, 13);
    @TempDir Path profile;

    @Test void unsupportedSchemaCannotBeRewrittenByABirthdayDelivery() throws IOException {
        StudioPost.letters(profile, FIRST, 0);
        var file = profile.resolve("studio/post.json");
        String saved = Files.readString(file);
        for (String version : List.of("1.5", "\"1\"")) {
            String invalid = saved.replace("\"schema\":1", "\"schema\":" + version);
            assertNotEquals(saved, invalid);
            Files.writeString(file, invalid);
            assertThrows(IOException.class, () -> StudioPost.letters(profile, FIRST.plusDays(1), 3));
            assertEquals(invalid, Files.readString(file));
        }
    }

    @Test void restoredWindowsLetterKeepsItsOriginalAndDateAcrossAMissedBirthday() throws IOException {
        StudioPost.letters(profile, FIRST, 0);
        var file = profile.resolve("studio/post.json");
        var inbox = JSON.readTree(Files.readAllBytes(file));
        String original = "一张纸签\r\n\r\n手边还有一支铅笔。\r\n\r\nLævateinn";
        ((ObjectNode) inbox.at("/mail/0")).put("original", original);
        Files.write(file, JSON.writeValueAsBytes(inbox));

        var afterNewYear = LocalDate.of(2029, 1, 2);
        var restored = StudioPost.letters(profile, afterNewYear, 0);
        assertEquals(3, restored.size());
        assertEquals("一张纸签 · " + FIRST, restored.getFirst().lines().findFirst().orElseThrow());
        assertTrue(restored.get(1).contains("2029 年 1 月 1 日"));
        assertTrue(restored.getLast().contains("2028 年 3 月 14 日"));
        assertEquals(original, JSON.readTree(Files.readAllBytes(file)).at("/mail/0/original").asText());
        assertEquals(restored, StudioPost.letters(profile, FIRST.plusDays(1), 0));
        assertEquals(restored, StudioPost.letters(profile, afterNewYear.plusDays(1), 0));
    }
}
