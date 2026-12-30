package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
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

    @Test void searchScrollsToTheFirstMatchingLineOnEachPageAndMarksOnlyTheMargin() throws Exception {
        var file = home.resolve("cropped.pdf");
        try (var doc = new PDDocument()) {
            var font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
            for (int y : List.of(130, 400)) {
                var page = new PDPage();
                page.setCropBox(new PDRectangle(20, 70, 540, 700));
                doc.addPage(page);
                try (var writer = new PDPageContentStream(doc, page)) {
                    writer.beginText();
                    writer.setFont(font, 12);
                    writer.newLineAtOffset(60, 720);
                    writer.showText("Introduction");
                    writer.newLineAtOffset(0, y - 720);
                    writer.showText("Private   graph");
                    writer.newLineAtOffset(0, -15);
                    writer.showText("theory");
                    writer.newLineAtOffset(0, -15);
                    writer.showText("Graph theory again");
                    writer.endText();
                }
            }
            doc.save(file.toFile());
        }
        try (var session = new ResearchSession(home, home.resolve("profile"), false)) {
            session.notebook.importPdf(file);
            for (var id : List.of("library", "book_0", "reader")) press(session, id);
            find(session, "gRaPh theory");
            assertEquals(2, session.state().path("matchingPages").asInt(), session.message);
            assertFalse(session.state().toString().contains("gRaPh"));
            assertEquals(0, session.page);
            assertMarked(session, 1280);
            press(session, "reader_hit_next");
            assertEquals(1, session.page);
            assertMarked(session, 740);
            press(session, "reader_zoom_out");
            assertEquals(70, session.readZoom);
            assertMarked(session, 740);
            for (int i = 0; i < 3; i++) press(session, "reader_zoom_out");
            assertEquals(0, session.readOffset);
            assertMarked(session, 740);
            press(session, "reader_hit_prev");
            assertEquals(0, session.page);
            assertEquals(40, session.readZoom);
            assertMarked(session, 1280);
            press(session, "reader_fit");
            press(session, "reader_hit_next");
            press(session, "reader_hit_prev");
            assertEquals(100, session.readZoom);
            assertMarked(session, 1280);
            int position = session.readOffset;
            find(session, "absent");
            assertEquals(position, session.readOffset);
            var canvas = new StudioCanvas();
            canvas.paint(session);
            assertNotEquals(0xA76E27, canvas.frame.getRGB(170, 109 + 1280 - position) & 0xffffff);
        }
    }

    private static void assertMarked(ResearchSession session, int baseline) throws Exception {
        int width = 1080 * session.readZoom / 100;
        int height = 1400 * session.readZoom / 100;
        int row = baseline * session.readZoom / 100 - session.readOffset;
        assertTrue(row >= 0 && row < Math.min(height, 620), "Hit outside the reader at row " + row);
        var canvas = new StudioCanvas();
        canvas.paint(session);
        int x = (1440 - width) / 2;
        int y = 109 + Math.max(0, 620 - height) / 2 + row;
        assertEquals(0xA76E27, canvas.frame.getRGB(x - 10, y) & 0xffffff);
        assertEquals(0xffffff, canvas.frame.getRGB(x, y) & 0xffffff);
        if (height > 620) {
            int thumb = Math.max(16, 620 * 620 / height);
            int top = 109 + (int) Math.round((620 - thumb) * (double) session.readOffset / (height - 620));
            assertEquals(0xA76E27, canvas.frame.getRGB(1268, top + thumb / 2) & 0xffffff);
            assertEquals(0xD0BD95, canvas.frame.getRGB(1268, top > 120 ? 114 : 720) & 0xffffff);
        }
        if (session.readZoom == 100) {
            assertArrayEquals(session.pdf.getRGB(0, session.readOffset, 1080, 620, null, 0, 1080),
                    canvas.frame.getRGB(180, 109, 1080, 620, null, 0, 1080));
        }
    }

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
