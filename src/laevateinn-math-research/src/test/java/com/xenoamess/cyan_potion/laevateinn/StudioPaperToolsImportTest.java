package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

class StudioPaperToolsImportTest {
    @TempDir Path root;

    private void imported(String id, String versions) throws IOException {
        var paper = root.resolve("researches/paper-" + id);
        Files.createDirectories(paper.resolve("research/workflow"));
        Files.writeString(paper.resolve("research/workflow/state.json"), """
                {"id":"%s","imported":true,"origin":null,"run":null}
                """.formatted(id));
        Files.writeString(paper.resolve("paper.json"), """
                {"schema":1,"paper_id":"%s","title":"Trees","versions":[%s]}
                """.formatted(id, versions));
    }

    @Test void interruptedImportUsesTheMissingPdfGuidanceInsteadOfAskingForADraft() throws IOException {
        imported("a", "");
        imported("b", """
                {"number":1,"created":"2025-01-01T00:00:00Z","sourceSha256":"%s","pdfSha256":"%s"}
                """.formatted("a".repeat(64), "b".repeat(64)));
        try (var session = new ResearchSession(root, root.resolve("player"), false)) {
            var canvas = new StudioCanvas();
            showTools(session, canvas, 0);
            int[] checks = canvas.frame.getRGB(68, 410, 701, 55, null, 0, 701);
            int[] export = canvas.frame.getRGB(824, 303, 551, 60, null, 0, 551);
            assertTrue(hasInk(checks));
            assertTrue(hasInk(export));

            showTools(session, canvas, 1);
            assertArrayEquals(checks, canvas.frame.getRGB(68, 410, 701, 55, null, 0, 701));
            assertArrayEquals(export, canvas.frame.getRGB(824, 303, 551, 60, null, 0, 551));
        }
    }

    private static boolean hasInk(int[] pixels) {
        return java.util.Arrays.stream(pixels).anyMatch(pixel -> (pixel >> 16 & 255) < 128);
    }

    private static void showTools(ResearchSession session, StudioCanvas canvas, int index) {
        for (String id : List.of("library", "book_" + index, "paper_tools")) {
            session.execute("press", JSON.createObjectNode().put("id", id));
        }
        assertEquals(Notebook.Kind.IMPORTED, session.kind);
        assertEquals(index, session.edition);
        canvas.paint(session);
        assertNotNull(canvas.find("check_library"));
        assertNull(canvas.find("export_zip"));
        assertNull(canvas.find("rebuild_zip"));
        assertTrue(canvas.find("verify_zip").nativeOnly());
    }
}
