package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

final class StudioHistoryFolderTest {
    @Test void sameTitleAndHistoricalEditionOpenTheirOwnPaperRootEvenAfterARename(@TempDir Path home)
            throws IOException {
        Path profile = home.resolve("profile");
        var store = new PaperStore(home.resolve("researches"));
        String title = "Counting paths";
        byte[] pdf = PaperPdf.draft(title, "A short path.");
        var first = store.create("shared-a", title);
        var second = store.create("shared-b", title);
        store.saveDraft(first.id(), "First paper", pdf);
        store.saveDraft(second.id(), "Second paper", pdf);
        store.saveDraft(second.id(), "Source-only revision", null);
        var opened = new ArrayList<Path>();
        try (var s = new ResearchSession(home, profile, false)) {
            s.fileManager = opened::add;
            press(s, "library", "book_0");
            assertTrue(clickFolder(s));
            press(s, "library", "book_1");
            assertEquals(2, s.edition);
            assertNull(s.pdf);
            assertTrue(clickFolder(s));
            press(s, "older");
            assertEquals(1, s.edition);
            assertTrue(clickFolder(s));
            assertEquals(List.of(first.directory(), second.directory(), second.directory()), opened);
        }

        // Renaming changes the shelf order. Resuming must resolve the permanent ID again.
        Path renamed = Files.move(second.directory(), second.directory().resolveSibling("01 论文 Læ"));
        opened.clear();
        try (var s = new ResearchSession(home, profile, false)) {
            s.fileManager = opened::add;
            press(s, "last_page");
            assertEquals(second.id(), s.paper.id());
            assertEquals(1, s.edition);
            assertTrue(clickFolder(s));
            assertEquals(List.of(renamed), opened);

            // A same-title neighbor takes over the displayed path while the desk is still open.
            Files.move(renamed, second.directory());
            Files.move(first.directory(), renamed);
            assertFalse(clickFolder(s));
            assertEquals(List.of(renamed), opened);
            press(s, "library", "book_1", "older");
            assertTrue(clickFolder(s));
            assertEquals(List.of(renamed, second.directory()), opened);
        }
    }

    private static void press(ResearchSession s, String... ids) {
        for (String id : ids) {
            assertTrue(s.execute("press", JSON.createObjectNode().put("id", id)).path("ok").asBoolean(), id);
        }
    }

    private static boolean clickFolder(ResearchSession s) {
        var control = s.state().path("controls").valueStream()
                .filter(c -> c.path("id").asText().equals("folder")).findFirst().orElseThrow();
        assertTrue(control.path("nativeOnly").asBoolean());
        return s.input("ui_click", JSON.createObjectNode().put("x", control.path("x").asInt())
                .put("y", control.path("y").asInt())).path("ok").asBoolean();
    }
}
