package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(90)
final class StudioReaderSearchEditTest {
    @TempDir Path home;

    @Test void submittingInvalidTextDiscardsPreviousHitsButCancellingKeepsThem() throws Exception {
        try (var session = new ResearchSession(home, home.resolve("profile"), false)) {
            var store = session.notebook.store();
            store.create("sample", "Finite trees");
            store.saveDraft("sample", "Tree paths", PaperPdf.draft("Finite trees", "Tree\npaths"));
            for (var id : List.of("library", "book_0", "reader")) press(session, id);

            for (String invalid : List.of(" \r\n", "𝑥".repeat(79) + "xy")) {
                find(session, "tree\r\npaths");
                assertEquals(1, session.state().path("matchingPages").asInt(), session.message);
                find(session, null);
                assertEquals(1, session.state().path("matchingPages").asInt());
                press(session, "reader_hit_next");

                find(session, invalid);
                assertTrue(session.message.contains("1 至 80"), session.message);
                assertEquals(0, session.state().path("matchingPages").asInt(-1));
                assertThrows(IllegalArgumentException.class, () -> press(session, "reader_hit_next"));
                assertThrows(IllegalArgumentException.class, () -> press(session, "reader_hit_prev"));
            }
        }
    }

    private static void press(ResearchSession session, String id) {
        assertTrue(session.execute("press", JSON.createObjectNode().put("id", id)).path("ok").asBoolean(), id);
    }

    private static void find(ResearchSession session, String value) throws InterruptedException {
        session.editor = (title, initial, accept) -> {
            if (value != null) accept.accept(value);
        };
        var control = session.state().path("controls").valueStream()
                .filter(c -> c.path("id").asText().equals("reader_find")).findFirst().orElseThrow();
        var at = JSON.createObjectNode().put("x", control.path("x").intValue()).put("y", control.path("y").intValue());
        assertTrue(session.input("ui_click", at).path("ok").asBoolean());
        while (!session.progress.isEmpty()) {
            session.tick();
            Thread.sleep(5);
        }
    }
}
