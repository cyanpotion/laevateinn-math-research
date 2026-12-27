package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

final class StudioLatePageMarksTest {
    @Test void invalidTargetPageDoesNotChangeAnExistingSet(@TempDir Path home) throws IOException {
        Path profile = home.resolve("profile");
        String hash = "ab".repeat(32);
        assertEquals(List.of(2), StudioPageMarks.toggle(profile, home, "trees", 1, hash, 2, 3));
        assertThrows(IOException.class, () -> StudioPageMarks.toggle(profile, home, "trees", 1, hash, 3, 3));
        assertThrows(IOException.class, () -> StudioPageMarks.toggle(profile, home, "trees", 1, hash, -1, 3));
        assertEquals(List.of(2), StudioPageMarks.load(profile, home, "trees", 1, hash));
    }

    @Test void changedRecordWithAnOutOfRangePageSurvivesRemovalAndCanBeReloadedAfterRepair(@TempDir Path home)
            throws IOException {
        try (var s = new ResearchSession(home, home.resolve("profile"), false)) {
            var store = s.notebook.store();
            byte[] pdf = PaperPdf.draft("Trees", "A single page.");
            String hash = StudioReadTools.hash(pdf);
            store.create("trees", "Trees");
            store.saveDraft("trees", "Draft", pdf);
            for (String id : List.of("library", "book_0", "reader")) {
                assertTrue(s.execute("press", JSON.createObjectNode().put("id", id)).path("ok").asBoolean(), id);
            }
            assertEquals(1, s.pages);
            clickMark(s);
            assertTrue(s.state().path("bookmarked").asBoolean());

            // A second writer adds a syntactically valid but impossible page after the reader loaded its marks.
            StudioPageMarks.toggle(s.profile, s.collection, "trees", 1, hash, 1);
            clickMark(s);
            assertEquals(List.of(0, 1), StudioPageMarks.load(s.profile, s.collection, "trees", 1, hash));
            assertEquals(0, s.state().path("bookmarkCount").asInt(-1));
            assertEquals(1, s.state().path("page").asInt());

            StudioPageMarks.toggle(s.profile, s.collection, "trees", 1, hash, 1);
            clickMark(s);
            assertTrue(s.state().path("bookmarked").asBoolean());
            clickMark(s);
            assertTrue(StudioPageMarks.load(s.profile, s.collection, "trees", 1, hash).isEmpty());
        }
    }

    private static void clickMark(ResearchSession s) {
        var mark = s.state().path("controls").valueStream()
                .filter(c -> c.path("id").asText().equals("reader_mark")).findFirst().orElseThrow();
        assertTrue(mark.path("nativeOnly").asBoolean());
        assertTrue(s.input("ui_click", JSON.createObjectNode().put("x", mark.path("x").asInt())
                .put("y", mark.path("y").asInt())).path("ok").asBoolean());
    }
}
