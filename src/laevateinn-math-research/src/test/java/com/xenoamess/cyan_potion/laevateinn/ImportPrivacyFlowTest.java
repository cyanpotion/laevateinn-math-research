package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

class ImportPrivacyFlowTest {
    private static final String AUTHOR = "Synthetic, Hidden";
    private static final String CONTACT = "private@example.invalid";

    @Test
    @Timeout(45)
    void importedIdentitiesStayOutOfTheRoomAndBlockAnUnrelatedByline(@TempDir Path home) throws Exception {
        Path source = home.resolve("reading.pdf");
        try (var document = new PDDocument()) {
            document.addPage(new PDPage());
            var info = document.getDocumentInformation();
            info.setAuthor(AUTHOR);
            info.setCustomMetadataValue("ReviewContact", CONTACT);
            document.save(source.toFile());
        }
        byte[] original = Files.readAllBytes(source);
        var modified = Files.getLastModifiedTime(source);
        Path profile = home.resolve("profile");
        var notebook = new Notebook(home, profile);
        String id = notebook.importPdf(source).id();
        Path archive = notebook.store().pdf(id, 1).orElseThrow();
        assertFalse(Files.isSameFile(source, archive));

        // Reopen from disk. Navigate through the same controls as the desktop, without a native file chooser.
        try (var room = new ResearchSession(home, profile, false)) {
            press(room, "library");
            press(room, "book_0");
            assertEquals("IMPORTED", room.state().get("kind").asText());
            assertFalse(visible(room, "edit"));
            assertThrows(IllegalArgumentException.class, () -> room.execute("save_draft",
                    JSON.createObjectNode().put("title", "Edited").put("body", "No replacement allowed.")));
            assertFalse(visible(room, "research_record"));
            press(room, "paper_tools");
            press(room, "assistants");
            while (!visible(room, "helper_preprints") && visible(room, "help_next")) press(room, "help_next");
            press(room, "helper_preprints");
            while (room.state().get("busy").asBoolean()) {
                room.tick();
                Thread.sleep(5);
            }
            assertEquals("REPORT", room.state().get("screen").asText());
            assertTrue(room.report.contains("只读导入件"));
            assertTrue(room.report.contains("未确认作者"));
            assertTrue(room.report.contains("文档属性"));
            assertRedacted(room.report, home);
            assertRedacted(room.state().toString(), home);
            assertRedacted(StudioAssistantActions.template("preprints", room.notebook, id, 1, home, profile), home);
        }

        var publicFields = new ZenodoClient.Metadata("Reading", "Abstract", "Proofreading only.",
                List.of(new ZenodoClient.Author("Example, Public", "", "")),
                List.of(), LocalDate.of(2026, 1, 1), "cc-by-4.0");
        // Only prepare the frozen local preview. No upload or connection check.
        try (var client = new ZenodoClient(ZenodoClient.Site.SANDBOX, "offline-placeholder".toCharArray())) {
            IOException blocked = assertThrows(IOException.class, () -> client.prepare(id, "v1", archive, publicFields));
            assertTrue(blocked.getMessage().contains("未确认作者"));
            assertRedacted(blocked.getMessage(), home);
        }
        assertEquals(Notebook.Kind.IMPORTED, notebook.kind(id));
        assertEquals(1, notebook.store().open(id).versions().size());
        assertArrayEquals(original, Files.readAllBytes(archive));
        assertArrayEquals(original, Files.readAllBytes(source));
        assertEquals(modified, Files.getLastModifiedTime(source));
        assertFalse(Files.exists(profile.resolve("publications")));
    }

    private static void assertRedacted(String value, Path home) {
        assertFalse(value.contains(AUTHOR));
        assertFalse(value.contains(CONTACT));
        assertFalse(value.contains(home.toString()));
    }

    private static boolean visible(ResearchSession room, String id) {
        for (var control : room.state().get("controls")) {
            if (id.equals(control.get("id").asText())) return true;
        }
        return false;
    }

    private static void press(ResearchSession room, String id) {
        room.execute("press", JSON.createObjectNode().put("id", id));
    }
}
