package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

final class StudioAchievementEventsTest {
    @TempDir Path root;

    private record Unlock(Instant at, boolean backfilled) {}

    private Path profile() { return root.resolve("player"); }
    private Path ledger() { return profile().resolve("career/achievements.json"); }

    private ResearchSession open() throws IOException {
        return new ResearchSession(root.resolve("game"), profile(), false);
    }

    // Read the file directly. Visiting the career page could repair a missed event via backfill.
    private Map<String, Unlock> recorded() throws IOException {
        var saved = JSON.readTree(Files.readAllBytes(ledger()));
        assertEquals(1, saved.required("schema").intValue());
        var entries = saved.required("achievements");
        assertTrue(entries.isArray());
        var result = new HashMap<String, Unlock>();
        for (var entry : entries) {
            String id = entry.required("id").textValue();
            var time = entry.required("unlockedAt").textValue();
            assertTrue(time.endsWith("Z"), id);
            assertTrue(entry.required("backfilled").isBoolean(), id);
            assertNull(result.put(id, new Unlock(Instant.parse(time), entry.get("backfilled").booleanValue())), id);
        }
        return result;
    }

    private static void press(ResearchSession room, String id) {
        assertTrue(room.execute("press", JSON.createObjectNode().put("id", id)).path("ok").asBoolean(), id);
    }

    private static void add(ResearchSession room) {
        assertTrue(room.execute("add_topic", JSON.createObjectNode().put("title", "Paths")
                .put("question", "How many edges does a path on three vertices have?")).path("ok").asBoolean());
    }

    private static void save(ResearchSession room, String body) {
        assertTrue(room.execute("save_draft", JSON.createObjectNode().put("title", "Paths")
                .put("body", body)).path("ok").asBoolean());
    }

    private void earns(Map<String, Unlock> previous, String id, Runnable command) throws IOException {
        var start = Instant.now();
        command.run();
        var end = Instant.now();
        var current = recorded();
        var unlock = current.remove(id);
        assertNotNull(unlock, id);
        assertFalse(unlock.backfilled(), id);
        assertFalse(unlock.at().isBefore(start) || unlock.at().isAfter(end), id);
        assertEquals(previous, current);
        previous.put(id, unlock);
    }

    @Test void eachCommandRecordsItsOwnTimeBeforeTheFirstCareerVisit() throws IOException {
        var expected = new HashMap<String, Unlock>();
        try (var room = open()) {
            assertFalse(Files.exists(ledger()));
            press(room, "pool");
            earns(expected, "MANUAL_TOPIC", () -> add(room));
            earns(expected, "FIRST_PROJECT", () -> press(room, "start"));
            earns(expected, "FIRST_DRAFT", () -> save(room, "There are two edges."));
            save(room, "The edges are AB and BC.");
            assertEquals(expected, recorded());
            earns(expected, "THIRD_EDITION", () -> save(room, "The path A-B-C has exactly two edges."));
        }
        try (var reopened = open()) {
            assertEquals(expected, recorded());
            press(reopened, "career");
            press(reopened, "career_refresh");
            assertEquals(expected, recorded());
        }
    }

    @Test void oldDraftIsBackfilledOnOpenAndLaterEditsKeepTheOriginalStamps() throws IOException {
        // A pre-achievement notebook has cards and editions but no game session observing their saves.
        var old = new Notebook(root.resolve("game"), profile());
        var card = old.topics().add("Paths", "How many edges?");
        var paper = old.start(card.id(), "stable");
        old.saveDraft(paper.id(), "Paths", "A path on three vertices.");
        assertFalse(Files.exists(ledger()));

        var start = Instant.now();
        try (var room = open()) {
            var end = Instant.now();
            var recovered = recorded();
            assertEquals(Set.of("MANUAL_TOPIC", "FIRST_PROJECT", "FIRST_DRAFT"), recovered.keySet());
            recovered.forEach((id, unlock) -> {
                assertTrue(unlock.backfilled(), id);
                assertFalse(unlock.at().isBefore(start) || unlock.at().isAfter(end), id);
            });
            press(room, "library");
            press(room, "book_0");
            save(room, "There are two edges.");
            assertEquals(recovered, recorded());
            earns(recovered, "THIRD_EDITION", () -> save(room, "The edges are AB and BC."));
        }
    }

    @Test void aSwitchedShelfRecordsNewWorkAndAnEmptyShelfRetainsItOnReopen() throws IOException {
        var expected = new HashMap<String, Unlock>();
        Path empty = Files.createDirectory(root.resolve("empty"));
        try (var room = open()) {
            press(room, "settings");
            room.switchCollection(Files.createDirectory(root.resolve("second")), false);
            press(room, "pool");
            earns(expected, "MANUAL_TOPIC", () -> add(room));
            earns(expected, "FIRST_PROJECT", () -> press(room, "start"));
            earns(expected, "FIRST_DRAFT", () -> save(room, "A path on three vertices has two edges."));
            press(room, "settings");
            room.switchCollection(empty, false);
            assertEquals(expected, recorded());
        }
        try (var reopened = open()) {
            assertEquals(empty, reopened.collection);
            assertEquals(0, reopened.state().required("papers").intValue());
            assertEquals(expected, recorded());
            press(reopened, "career");
            assertEquals("3 / 6", StudioCareer.count(reopened.career.visibleBadges()));
            assertEquals(expected, recorded());
        }
    }
}
