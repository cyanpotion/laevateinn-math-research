package com.xenoamess.cyan_potion.laevateinn.sources;

import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory;
import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.awt.Font;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

public final class LocalPageOcrTest {
    public static ReadingPassages withoutRecognizer(byte[] pdf) throws IOException {
        var ocr = new LocalPageOcr();
        ocr.close();
        return ReadingPassages.extract(pdf, ocr);
    }

    public static byte[] book(String... scans) throws IOException {
        try (var pdf = new PDDocument()) {
            for (String line : scans) {
                var sheet = new PDPage(new PDRectangle(900, 450));
                pdf.addPage(sheet);
                if (line == null) continue;
                var pixels = new BufferedImage(1800, 900, BufferedImage.TYPE_INT_RGB);
                var g = pixels.createGraphics();
                try {
                    g.setColor(Color.WHITE);
                    g.fillRect(0, 0, 1800, 900);
                    g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 64));
                    g.setColor(Color.BLACK);
                    g.drawString(line, 180, 640);
                } finally { g.dispose(); }
                try (var out = new PDPageContentStream(pdf, sheet)) {
                    out.drawImage(LosslessFactory.createFromImage(pdf, pixels), 0, 0, 900, 450);
                }
            }
            var bytes = new ByteArrayOutputStream();
            pdf.save(bytes);
            return bytes.toByteArray();
        }
    }

    @Test void systemRecognizerUsesOnlyPagePixelsAndReturnsLocations() throws Exception {
        var pdf = book("There are two paths. x + y = 23.", "Conclusion of the proof.", "");
        boolean recognized = PaperPdf.readBook(pdf, document -> {
            try (var ocr = new LocalPageOcr()) {
                var lines = ocr.recognize(document, 1);
                if (ocr.unavailable()) return false;
                assertFalse(lines.isEmpty());
                var line = lines.getFirst();
                assertTrue(line.text().contains("paths"), line.text());
                assertEquals(1, line.region().page());
                assertTrue(line.region().left() > 0 && line.region().top() > 500);
                assertTrue(line.region().right() < 1000 && line.region().bottom() < 900);
                assertFalse(line.toString().contains("paths"));
                assertEquals(2, ocr.recognize(document, 2).getFirst().region().page());
                assertTrue(ocr.recognize(document, 3).isEmpty());
                assertFalse(ocr.unavailable(), "A blank scan still received a valid OCR reply");
            }
            return true;
        });
        assumeTrue(recognized, "System OCR unavailable");
    }

    @Test void onlyPagesNeedingRecognitionReportAnUnavailableWorker() throws Exception {
        var pdf = book(null, "Scanned image", null, "");
        var reading = withoutRecognizer(pdf);
        assertTrue(reading.passages().isEmpty());
        assertEquals(List.of(1, 2, 3, 4), reading.unreadablePages());
        assertEquals(List.of(2, 4), reading.ocrUnavailablePages());
        assertThrows(UnsupportedOperationException.class, () -> reading.ocrUnavailablePages().clear());
        assertTrue(ReadingPassages.extract(pdf).ocrUnavailablePages().isEmpty());
    }

    @Test void companionKeepsSeparatePhysicalPagesWithoutPromotingScansIntoSubmissionText() throws Exception {
        var pdf = book(null, "There are two paths. x + y = 23.", null, "Conclusion of the proof.");
        var original = pdf.clone();
        var reading = ReadingPassages.companion(pdf);
        assertTrue(ReadingPassages.extract(pdf).passages().isEmpty());
        assertArrayEquals(original, pdf);
        assumeFalse(reading.passages().isEmpty(), "System OCR unavailable");
        assertEquals(List.of(1, 3), reading.unreadablePages());
        assertEquals(List.of(2, 4), reading.passages().stream().map(p -> p.scan().page()).toList());
        var passage = reading.page(2).getFirst();
        assertEquals(1, passage.part());
        assertTrue(passage.text().contains("paths"));
        assertTrue(passage.text().contains("23"));
        assertTrue(passage.scan().top() > 500);
    }

    @Test void unavailableOrInterruptedRecognitionDoesNotProduceText() throws Exception {
        PaperPdf.readBook(book("An example"), document -> {
            var ocr = new LocalPageOcr();
            ocr.close();
            assertEquals(List.of(), ocr.recognize(document, 1));
            assertTrue(ocr.unavailable());
            Thread.currentThread().interrupt();
            try {
                assertThrows(InterruptedIOException.class, () -> ocr.recognize(document, 1));
                assertTrue(Thread.currentThread().isInterrupted());
            } finally {
                Thread.interrupted();
            }
            return null;
        });
    }
}
