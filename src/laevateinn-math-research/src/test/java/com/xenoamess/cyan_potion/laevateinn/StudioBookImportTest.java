package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

class StudioBookImportTest {
    @TempDir Path home;

    private static void press(ResearchSession session, String id) {
        assertTrue(session.execute("press", JSON.createObjectNode().put("id", id)).path("ok").asBoolean(), id);
    }

    @Test void jumpToTheLastPhysicalPageAndResumeWithoutTheOriginalFile() throws Exception {
        Path file = home.resolve("large.pdf");
        try (var document = new PDDocument()) {
            for (int i = 0; i < 1000; i++) document.addPage(new PDPage());
            document.addPage(new PDPage(new PDRectangle(400, 200)));
            document.save(file.toFile());
        }
        Path profile = home.resolve("profile");
        try (var room = new ResearchSession(home, profile, false)) {
            var imported = room.notebook.importPdf(file);
            assertEquals(Notebook.Kind.IMPORTED, room.notebook.kind(imported.id()));
            Files.delete(file);
            press(room, "library");
            press(room, "book_0");
            press(room, "reader");
            assertEquals(1001, room.pages);
            assertEquals(0, room.page);
            var jump = room.state().path("controls").valueStream()
                    .filter(control -> control.path("id").asText().equals("reader_jump")).findFirst().orElseThrow();
            assertTrue(jump.path("nativeOnly").asBoolean());
            room.editor = (title, initial, submit) -> submit.accept("1001");
            assertTrue(room.input("ui_click", JSON.createObjectNode().put("x", jump.get("x").intValue())
                    .put("y", jump.get("y").intValue())).path("ok").asBoolean());
            assertEquals(1001, room.state().path("page").asInt());
            assertEquals(540, room.pdf.getHeight());
        }
        try (var restored = new ResearchSession(home, profile, false)) {
            press(restored, "library");
            press(restored, "last_page");
            press(restored, "reader");
            assertEquals(1000, restored.page);
            assertEquals(540, restored.pdf.getHeight());
            assertFalse(restored.articleArchive || restored.formalArticle);
        }
    }

    @Test void cancelledBooksNeverReachTheArchiveOrTheRenderer() throws IOException {
        var book = new Notebook(home, home.resolve("profile"));
        Path file = home.resolve("cancel.pdf");
        byte[] pdf = PaperPdf.draft("Notes", "Cancelled");
        Files.write(file, pdf);
        Thread.currentThread().interrupt();
        try {
            assertThrows(InterruptedIOException.class, () -> book.importPdf(file));
            assertThrows(InterruptedIOException.class, () -> PaperPdf.previewBook(pdf, 0, 128));
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
        assertTrue(book.store().list().isEmpty());
    }
}
