package com.xenoamess.cyan_potion.laevateinn.provider;

import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.graphics.color.PDDeviceGray;
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

final class ChatDocumentPreviewTest {
    private static ChatDocument scans() throws IOException {
        try (var pdf = new PDDocument()) {
            var bars = new BufferedImage(2, 1, BufferedImage.TYPE_INT_RGB);
            bars.setRGB(0, 0, Color.RED.getRGB());
            bars.setRGB(1, 0, Color.BLUE.getRGB());
            var scan = LosslessFactory.createFromImage(pdf, bars);
            for (int angle : List.of(0, 90, 180)) {
                var page = new PDPage(new PDRectangle(200, 100));
                page.setRotation(angle);
                pdf.addPage(page);
                try (var stream = new PDPageContentStream(pdf, page)) {
                    stream.drawImage(scan, 0, 0, 200, 100);
                }
            }
            var damaged = new PDPage(new PDRectangle(200, 100));
            pdf.addPage(damaged);
            try (var stream = new PDPageContentStream(pdf, damaged)) {
                var broken = new PDImageXObject(pdf, new ByteArrayInputStream(new byte[]{0, 0, 0, 1}),
                        COSName.JBIG2_DECODE, 32, 32, 1, PDDeviceGray.INSTANCE);
                stream.drawImage(broken, 0, 0, 200, 100);
            }
            var bytes = new ByteArrayOutputStream();
            pdf.save(bytes);
            return ChatDocument.pdf("scans.pdf", bytes.toByteArray(), 1);
        }
    }

    private static BufferedImage decode(String url) throws IOException {
        String prefix = "data:image/png;base64,";
        assertTrue(url.startsWith(prefix));
        var bytes = Base64.getDecoder().decode(url.substring(prefix.length()));
        return ImageIO.read(new ByteArrayInputStream(bytes));
    }

    @Test void automaticScansUseLessSpaceWhileExplicitImagesKeepTheirFullDetail() throws IOException {
        var book = scans();
        assertTrue(book.text(1).isEmpty());
        var full = decode(book.image(1));
        var scan = decode(book.autoImage(1));
        assertEquals(1600, full.getWidth());
        assertEquals(1024, scan.getWidth());
        assertEquals(512, scan.getHeight());
        assertEquals(Color.RED.getRGB(), scan.getRGB(150, 160));
        assertEquals(Color.BLUE.getRGB(), scan.getRGB(820, 160));
        var rotated = decode(book.autoImage(2));
        assertEquals(1024, rotated.getWidth());
        assertEquals(2048, rotated.getHeight());
        assertThrows(IOException.class, () -> book.autoImage(0));
    }

    @Test void theSheetUsesOnlyRequestedPagesInOrderAndFitsRotatedContentBelowItsLabel() throws IOException {
        var sheet = decode(scans().contactSheet(List.of(2, 3, 1, 2), () -> {}).image());
        assertEquals(1080, sheet.getWidth());
        assertEquals(960, sheet.getHeight());
        // Rotated portrait, reversed landscape, original landscape, then a new row.
        assertEquals(Color.RED.getRGB(), sheet.getRGB(180, 120));
        assertEquals(Color.BLUE.getRGB(), sheet.getRGB(180, 400));
        assertEquals(Color.BLUE.getRGB(), sheet.getRGB(420, 250));
        assertEquals(Color.RED.getRGB(), sheet.getRGB(780, 250));
        assertEquals(Color.RED.getRGB(), sheet.getRGB(180, 600));
        int background = sheet.getRGB(0, 0);
        assertEquals(background, sheet.getRGB(40, 250));
        assertEquals(background, sheet.getRGB(420, 120));
        assertEquals(background, sheet.getRGB(540, 730));
        for (int[] pos : List.of(new int[]{0, 0}, new int[]{360, 0}, new int[]{720, 0}, new int[]{0, 480})) {
            var label = sheet.getRGB(pos[0], pos[1], 120, 28, null, 0, 120);
            assertTrue(java.util.Arrays.stream(label).anyMatch(pixel -> pixel != background));
        }
    }

    @Test void unavailablePagesGetExplicitMarkersWithoutChangingTheOrderOfOtherThumbnails() throws IOException {
        var book = scans();
        assertThrows(IOException.class, () -> book.autoImage(4));
        var result = book.contactSheet(List.of(1, 4, 2), () -> {});
        assertEquals(List.of(4), result.unavailable());
        var sheet = decode(result.image());
        assertEquals(Color.RED.getRGB(), sheet.getRGB(80, 250));
        assertEquals(Color.BLUE.getRGB(), sheet.getRGB(900, 400));
        var marker = sheet.getRGB(360, 200, 360, 80, null, 0, 360);
        assertTrue(java.util.Arrays.stream(marker).anyMatch(pixel -> pixel != sheet.getRGB(0, 0)));
        assertThrows(IOException.class, () -> book.contactSheet(List.of(), () -> {}));
        assertThrows(IOException.class, () -> book.contactSheet(List.of(1, 5), () -> fail("Validate all pages first")));
        assertThrows(IOException.class, () -> ChatDocument.text("note", "text").contactSheet(List.of(1), () -> {}));
        assertEquals(360, decode(book.contactSheet(List.of(1), () -> {}).image()).getWidth());
    }

    @Test void stoppingBetweenThumbnailsPropagatesRevocationAndInterruption() throws IOException {
        var book = scans();
        var checks = new AtomicInteger();
        // Page four cannot decode. Revocation must be checked before its renderer starts.
        assertThrows(CancellationException.class, () -> book.contactSheet(List.of(1, 4), () -> {
            if (checks.incrementAndGet() == 2) throw new CancellationException();
        }));
        assertEquals(2, checks.get());
        try {
            Thread.currentThread().interrupt();
            assertThrows(InterruptedIOException.class, () -> book.autoImage(1));
            assertThrows(InterruptedIOException.class, () -> book.contactSheet(List.of(1), () -> {}));
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
    }
}
