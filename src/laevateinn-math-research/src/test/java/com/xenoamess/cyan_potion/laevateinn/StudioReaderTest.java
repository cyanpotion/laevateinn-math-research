package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.awt.Color;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.stream.Collectors;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

final class StudioReaderTest {
    @TempDir Path home;

    @Test void aRenderedPdfKeepsNativePixelsAndOverlappingScrollPositions() throws IOException {
        Path draft = Files.write(home.resolve("draft.pdf"),
                PaperPdf.draft("Reading proof", "Step 1. Choose a point.\n".repeat(40)));
        try (var session = new ResearchSession(home, home.resolve("profile"), false)) {
            session.pdf = PaperPdf.render(draft, 0, 1080);
            session.edition = 1;
            session.pages = 1;
            session.readZoom = 100;
            int last = StudioReader.maxOffset(session.pdf, session.readZoom);
            assertEquals(40, StudioReader.STRIDE);
            assertEquals(session.pdf.getHeight() - 620, last);
            var canvas = new StudioCanvas();
            for (int offset = 0; ; offset = Math.min(last, offset + StudioReader.STRIDE)) {
                session.readOffset = offset;
                paint(canvas, session);
                assertArrayEquals(session.pdf.getRGB(0, offset, 1080, 620, null, 0, 1080),
                        canvas.frame.getRGB(180, 109, 1080, 620, null, 0, 1080));
                assertEquals(offset > 0, canvas.find("scroll_up") != null);
                assertEquals(offset < last, canvas.find("scroll_down") != null);
                assertNull(canvas.find("previous"));
                assertNull(canvas.find("next"));
                if (offset == last) break;
            }
        }
    }

    @Test void navigationReflectsTheCurrentPageAndClampsStaleOffsets() throws IOException {
        try (var session = new ResearchSession(home, home.resolve("profile"), false)) {
            var canvas = new StudioCanvas();
            session.pdf = new BufferedImage(1080, 1500, BufferedImage.TYPE_INT_RGB);
            session.pdf.setRGB(0, 0, Color.RED.getRGB());
            session.pdf.setRGB(1079, 1499, Color.BLUE.getRGB());
            session.pages = 3;
            session.edition = 2;
            session.readZoom = 100;
            session.readOffset = -1;
            assertEquals(Set.of("reader_close", "scroll_down", "next", "reader_zoom_out", "reader_fit"),
                    paint(canvas, session));
            assertEquals(Color.RED.getRGB(), canvas.frame.getRGB(180, 109));
            session.page = 1;
            session.readOffset = StudioReader.STRIDE;
            assertEquals(Set.of("reader_close", "scroll_up", "scroll_down", "previous", "next",
                            "reader_zoom_out", "reader_fit"),
                    paint(canvas, session));
            session.page = 2;
            session.readOffset = Integer.MAX_VALUE;
            assertEquals(Set.of("reader_close", "scroll_up", "previous", "reader_zoom_out", "reader_fit"),
                    paint(canvas, session));
            assertEquals(Color.BLUE.getRGB(), canvas.frame.getRGB(1259, 728));
        }
    }

    @Test void shortAndWidePagesAreCenteredWithoutUnnecessaryScrollControls() throws IOException {
        try (var session = new ResearchSession(home, home.resolve("profile"), false)) {
            var canvas = new StudioCanvas();
            assertEquals(0, StudioReader.maxOffset(null, session.readZoom));
            assertEquals(Set.of("reader_close"), paint(canvas, session));
            session.edition = 1;
            session.pages = 1;
            session.readZoom = 100;
            for (int width : new int[]{540, 2160}) {
                session.pdf = new BufferedImage(width, width / 2, BufferedImage.TYPE_INT_RGB);
                assertEquals(0, StudioReader.maxOffset(session.pdf, session.readZoom));
                assertEquals(Set.of("reader_close", "reader_zoom_out", "reader_fit"), paint(canvas, session));
                int halfWidth = Math.min(width, 1080) / 2;
                int halfHeight = halfWidth / 2;
                assertEquals(Color.BLACK.getRGB(), canvas.frame.getRGB(720 - halfWidth, 419 - halfHeight));
                assertEquals(Color.BLACK.getRGB(), canvas.frame.getRGB(719 + halfWidth, 418 + halfHeight));
                assertNotEquals(Color.BLACK.getRGB(), canvas.frame.getRGB(720 - halfWidth - 1, 419));
                assertNotEquals(Color.BLACK.getRGB(), canvas.frame.getRGB(720, 419 + halfHeight));
            }
        }
    }

    @Test void scaledPagesKeepBothOuterPixelCentersAtTopAndBottom() throws IOException {
        try (var session = new ResearchSession(home, home.resolve("profile"), false)) {
            var canvas = new StudioCanvas();
            session.pdf = new BufferedImage(3241, 2239, BufferedImage.TYPE_BYTE_GRAY);
            session.pdf.setRGB(0, 0, Color.WHITE.getRGB());
            session.pdf.setRGB(3240, 2238, Color.WHITE.getRGB());
            session.pages = 3;
            session.page = 1;
            session.edition = 1;
            session.readZoom = 100;
            paint(canvas, session);
            // Java2D's bilinear sampler can round a white border down by a few levels.
            assertTrue((canvas.frame.getRGB(180, 109) & 255) >= 250);
            session.readOffset = StudioReader.maxOffset(session.pdf, session.readZoom);
            assertEquals(Set.of("reader_close", "scroll_up", "previous", "next", "reader_zoom_out", "reader_fit"),
                    paint(canvas, session));
            assertTrue((canvas.frame.getRGB(1259, 728) & 255) >= 250);
        }
    }

    @Test void progressTracksTheDisplayedPageAndOnlyShowsTheEndAtTheLastRow() {
        var tall = new BufferedImage(5, 100_000, BufferedImage.TYPE_BYTE_GRAY);
        int limit = StudioReader.maxOffset(tall, 100);
        assertEquals(99_380, limit);
        assertEquals("页首", StudioReader.position(-1, limit));
        assertEquals("本页 50%", StudioReader.position(limit / 2, limit));
        assertEquals("本页 99%", StudioReader.position(limit - 1, limit));
        assertEquals("页底", StudioReader.position(limit, limit));
        assertEquals("整页可见", StudioReader.position(limit, 0));
    }

    @Test void legacyReaderCanLocateThePaperAndReviewThePreviousEditionWithoutExposingTheFolderToMcp()
            throws IOException {
        try (var session = new ResearchSession(home, home.resolve("profile"), false)) {
            var store = session.notebook.store();
            store.create("paths", "路径上的边数与顶点数".repeat(4));
            for (String body : new String[]{"Count the vertices.", "Count consecutive pairs."}) {
                store.saveDraft("paths", body, PaperPdf.draft("Paths", body));
            }
            for (String action : new String[]{"library", "book_0", "reader"}) press(session, action);
            assertFalse(StudioResearch.hasRecord(session));
            assertEquals("READER", session.state().path("screen").asText());
            press(session, "reader_fit");
            var canvas = new StudioCanvas();
            var latest = paint(canvas, session);
            assertTrue(latest.containsAll(Set.of("folder", "older", "diff")));
            assertFalse(latest.contains("newer"));
            assertArrayEquals(session.pdf.getRGB(0, session.readOffset, 1080, 620, null, 0, 1080),
                    canvas.frame.getRGB(180, 109, 1080, 620, null, 0, 1080));
            var folder = canvas.find("folder");
            assertThrows(IllegalArgumentException.class, () -> press(session, "folder"));
            assertThrows(IllegalArgumentException.class, () -> session.execute("ui_click", JSON.createObjectNode()
                    .put("x", folder.x() + folder.w() / 2).put("y", folder.y() + folder.h() / 2)));
            press(session, "scroll_down");
            press(session, "older");
            assertEquals("DESK", session.state().path("screen").asText());
            assertEquals(1, session.edition);
            assertEquals(0, session.readOffset);
            press(session, "reader");
            var historical = paint(canvas, session);
            assertTrue(historical.containsAll(Set.of("folder", "newer")));
            assertFalse(historical.contains("older"));
            assertFalse(historical.contains("diff"));
            press(session, "newer");
            press(session, "reader");
            press(session, "diff");
            assertEquals("DIFF", session.state().path("screen").asText());
            assertEquals(2, session.edition);
        }
    }

    @Test void scannedImportReachesItsActualLastPageWithoutTextOrAnExtraStep() throws IOException {
        Path scan = home.resolve("scan.pdf");
        try (var document = new PDDocument()) {
            for (var ink : new Color[]{Color.RED, Color.BLUE}) {
                var page = new PDPage(new PDRectangle(360, 180));
                document.addPage(page);
                var pixels = new BufferedImage(16, 8, BufferedImage.TYPE_INT_RGB);
                for (int x = 0; x < 16; x++) for (int y = 0; y < 8; y++) pixels.setRGB(x, y, ink.getRGB());
                try (var content = new PDPageContentStream(document, page)) {
                    content.drawImage(LosslessFactory.createFromImage(document, pixels), 0, 0, 360, 180);
                }
            }
            document.save(scan.toFile());
        }
        try (var session = new ResearchSession(home, home.resolve("profile"), false)) {
            session.notebook.importPdf(scan);
            Files.delete(scan);
            for (String action : new String[]{"library", "book_0", "reader"}) press(session, action);
            var canvas = new StudioCanvas();
            assertEquals(Set.of("reader_close", "paper_rename", "folder", "next", "reader_jump", "reader_find", "reader_mark",
                    "reading_open", "reader_zoom_out", "reader_zoom_in", "reader_fit"), paint(canvas, session));
            assertEquals(Color.RED.getRGB(), canvas.frame.getRGB(720, 419));
            press(session, "next");
            assertEquals(2, session.state().path("page").asInt());
            assertEquals(2, session.state().path("pages").asInt());
            assertEquals(Set.of("reader_close", "paper_rename", "folder", "previous", "reader_jump", "reader_find", "reader_mark",
                    "reading_open", "reader_zoom_out", "reader_zoom_in", "reader_fit"), paint(canvas, session));
            assertEquals(Color.BLUE.getRGB(), canvas.frame.getRGB(720, 419));
            assertThrows(IllegalArgumentException.class, () -> press(session, "next"));
            assertEquals(2, session.state().path("page").asInt());
        }
    }

    @Test void longTitleLeavesThePageUntouchedAndSourceOnlyNeighboursOpenAtTheDesk() throws IOException {
        try (var session = new ResearchSession(home, home.resolve("profile"), false)) {
            var store = session.notebook.store();
            store.create("synthetic", ("路径 A" + "\u0302".repeat(80) + " 连接\n").repeat(8));
            store.saveDraft("synthetic", "first source", null);
            store.saveDraft("synthetic", "second source", PaperPdf.draft("Paths", "Count the edges."));
            store.saveDraft("synthetic", "third source", null);
            for (String action : new String[]{"library", "book_0", "older", "reader"}) press(session, action);
            press(session, "reader_fit");
            var canvas = new StudioCanvas();
            assertTrue(paint(canvas, session).containsAll(Set.of("older", "newer")));
            assertArrayEquals(session.pdf.getRGB(0, session.readOffset, 1080, 620, null, 0, 1080),
                    canvas.frame.getRGB(180, 109, 1080, 620, null, 0, 1080));
            for (String direction : new String[]{"older", "newer"}) {
                press(session, direction);
                assertEquals("DESK", session.state().path("screen").asText());
                assertEquals(direction.equals("older") ? 1 : 3, session.edition);
                assertEquals(0, session.state().path("page").asInt());
                assertEquals(0, session.pages);
                assertNull(session.pdf);
                assertThrows(IllegalArgumentException.class, () -> press(session, "reader"));
                if (direction.equals("older")) {
                    press(session, "newer");
                    press(session, "reader");
                }
            }
        }
    }

    private static void press(ResearchSession session, String id) {
        session.execute("press", JSON.createObjectNode().put("id", id));
    }

    static Set<String> paint(StudioCanvas canvas, ResearchSession session) {
        canvas.controls.clear();
        canvas.g = canvas.frame.createGraphics();
        try {
            StudioReader.paint(canvas, session);
        } finally {
            canvas.g.dispose();
        }
        boolean desk = StudioDeskPdf.active(session);
        for (var button : canvas.controls) {
            assertEquals(Set.of("folder", "reader_jump", "reader_find", "reader_mark", "reading_open",
                            "desk_cite", "chat", "cancel", "paper_rename", "project_zip", "auto_start", "pause",
                            "desk_retry", "desk_receipt", "desk_decide", "desk_resume")
                    .contains(button.id()), button.nativeOnly());
            var bounds = new Rectangle(button.x(), button.y(), button.w(), button.h());
            assertTrue(new Rectangle(48, 100, 1344, desk ? 770 : 638).contains(bounds));
            assertFalse(bounds.intersects(180, desk ? 170 : 109, 1080, 620));
            assertTrue(canvas.controls.stream().noneMatch(other -> other != button
                    && bounds.intersects(other.x(), other.y(), other.w(), other.h())), button.id());
            assertEquals(button.id(), canvas.hit(button.x() + button.w() / 2, button.y() + button.h() / 2));
        }
        return canvas.controls.stream().map(StudioCanvas.Control::id).collect(Collectors.toSet());
    }
}
