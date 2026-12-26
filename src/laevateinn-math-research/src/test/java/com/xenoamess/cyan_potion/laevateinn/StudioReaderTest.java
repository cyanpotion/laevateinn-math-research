package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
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
            int last = StudioReader.maxOffset(session.pdf);
            assertTrue(StudioReader.STRIDE > 0 && StudioReader.STRIDE < 620);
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
            session.readOffset = -1;
            assertEquals(Set.of("reader_close", "scroll_down", "next"), paint(canvas, session));
            assertEquals(Color.RED.getRGB(), canvas.frame.getRGB(180, 109));
            session.page = 1;
            session.readOffset = StudioReader.STRIDE;
            assertEquals(Set.of("reader_close", "scroll_up", "scroll_down", "previous", "next"),
                    paint(canvas, session));
            session.page = 2;
            session.readOffset = Integer.MAX_VALUE;
            assertEquals(Set.of("reader_close", "scroll_up", "previous"), paint(canvas, session));
            assertEquals(Color.BLUE.getRGB(), canvas.frame.getRGB(1259, 728));
        }
    }

    @Test void shortAndWidePagesAreCenteredWithoutUnnecessaryScrollControls() throws IOException {
        try (var session = new ResearchSession(home, home.resolve("profile"), false)) {
            var canvas = new StudioCanvas();
            assertEquals(0, StudioReader.maxOffset(null));
            assertEquals(Set.of("reader_close"), paint(canvas, session));
            session.edition = 1;
            session.pages = 1;
            for (int width : new int[]{540, 2160}) {
                session.pdf = new BufferedImage(width, width / 2, BufferedImage.TYPE_INT_RGB);
                assertEquals(0, StudioReader.maxOffset(session.pdf));
                assertEquals(Set.of("reader_close"), paint(canvas, session));
                int halfWidth = Math.min(width, 1080) / 2;
                int halfHeight = halfWidth / 2;
                assertEquals(Color.BLACK.getRGB(), canvas.frame.getRGB(720 - halfWidth, 419 - halfHeight));
                assertEquals(Color.BLACK.getRGB(), canvas.frame.getRGB(719 + halfWidth, 418 + halfHeight));
                assertNotEquals(Color.BLACK.getRGB(), canvas.frame.getRGB(720 - halfWidth - 1, 419));
                assertNotEquals(Color.BLACK.getRGB(), canvas.frame.getRGB(720, 419 + halfHeight));
            }
        }
    }

    private static Set<String> paint(StudioCanvas canvas, ResearchSession session) {
        canvas.controls.clear();
        canvas.g = canvas.frame.createGraphics();
        try {
            StudioReader.paint(canvas, session);
        } finally {
            canvas.g.dispose();
        }
        for (var button : canvas.controls) {
            assertFalse(button.nativeOnly());
            var bounds = new Rectangle(button.x(), button.y(), button.w(), button.h());
            assertTrue(new Rectangle(48, 100, 1344, 638).contains(bounds));
            assertFalse(new Rectangle(180, 109, 1080, 620).intersects(bounds));
            assertEquals(button.id(), canvas.hit(button.x() + button.w() / 2, button.y() + button.h() / 2));
        }
        return canvas.controls.stream().map(StudioCanvas.Control::id).collect(Collectors.toSet());
    }
}
