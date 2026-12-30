package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(120)
final class OldEditionAdviceTest {
    @Test void onlyTheCurrentClaimsPageCanOfferAnExcerptOrSaveAnnotations(@TempDir Path home) throws Exception {
        Path profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        String id = book.start(book.topics().add("Paths", "Count the edges.").id(), "stable").id();
        String body = "Claim 1. A path on n vertices has n - 1 edges.";
        book.saveDraft(id, 0, "Paths", body);
        String first = StudioAssistantActions.template("claims", book, id, 1, home, profile)
                + "P1｜1｜The length is n - 1.｜n vertices｜｜Count adjacent pairs｜Path.length\n";
        StudioAssistantActions.save("claims", book, id, 1, home, profile, first);
        String pending = StudioAssistantActions.template("claims", book, id, 1, home, profile);
        book.saveDraft(id, 1, "Paths", body + "\nClaim 2. Its length is even for odd n.");
        String second = StudioAssistantActions.template("claims", book, id, 2, home, profile)
                + "P2｜2｜The length is even.｜n odd｜｜Private evidence｜Path.parity\n";
        StudioAssistantActions.save("claims", book, id, 2, home, profile, second);

        try (var room = new ResearchSession(home, profile, false)) {
            press(room, "library");
            press(room, "book_0");
            assertEquals(2, room.edition);
            assistants(room);
            assertTrue(control(room, "edit_claims").path("nativeOnly").asBoolean());
            report(room, "helper_claims");
            assertTrue(room.hasHelper());
            assertTrue(control(room, "excerpt").path("nativeOnly").asBoolean());
            assertThrows(IllegalArgumentException.class, () -> press(room, "excerpt"));
            String available = StudioAssistantActions.excerpt("claims", book, id, 2, home, profile);
            assertTrue(available.contains("第 2 版结论清单"), available);
            assertFalse(available.contains("Private evidence"));

            press(room, "report_close");
            room.input("ui_key", JSON.createObjectNode().put("key", "ESCAPE"));
            press(room, "desk");
            press(room, "reader");
            press(room, "older");
            assertEquals(ResearchSession.Screen.READER, room.screen);
            assertEquals(1, room.edition);
            assistants(room);
            assertNull(control(room, "edit_claims"));
            report(room, "helper_claims");
            assertTrue(room.report.contains("P1 · 第 1 行"), room.report);
            assertFalse(room.report.contains("P2 · 第 2 行"));
            assertFalse(room.hasHelper());
            assertNull(control(room, "excerpt"));
            press(room, "report_close");
            report(room, "excerpt_index");
            assertTrue(room.report.contains("可预览 0 / 16"), room.report);
            assertFalse(room.hasHelper());
            assertNull(control(room, "excerpt"));
            assertThrows(IOException.class, () -> StudioAssistantActions.excerpt("claims", book, id, 1, home, profile));
            assertThrows(IOException.class, () -> StudioAssistantActions.save("claims", book, id, 1, home, profile,
                    pending.replace("Count adjacent pairs", "Stale edit")));
            assertEquals(available, StudioAssistantActions.excerpt("claims", book, id, 2, home, profile));
        }
    }

    private static void assistants(ResearchSession room) {
        press(room, "paper_tools");
        press(room, "research_record");
        press(room, "assistants");
    }

    private static void report(ResearchSession room, String id) throws InterruptedException {
        press(room, id);
        while (!room.progress.isEmpty()) {
            room.tick();
            if (!room.progress.isEmpty()) Thread.sleep(5);
        }
        assertEquals(ResearchSession.Screen.REPORT, room.screen, room.message);
    }

    private static JsonNode control(ResearchSession room, String id) {
        for (JsonNode button : room.state().path("controls")) {
            if (id.equals(button.path("id").asText())) return button;
        }
        return null;
    }

    private static void press(ResearchSession room, String id) {
        assertTrue(room.execute("press", JSON.createObjectNode().put("id", id)).path("ok").asBoolean(), id);
    }
}
