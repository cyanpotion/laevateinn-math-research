package com.xenoamess.cyan_potion.laevateinn.paperio;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.encryption.AccessPermission;
import org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PaperPdfTest {
    @TempDir
    Path folder;

    @Test
    void preservesPlainTextAndSimpleMathWithoutCompilingSource() throws IOException {
        String title = "Lævateinn’s notes";
        String formula = "π² ≥ 1, x ≠ 0, ∑ a² ≤ 2";
        String source = "$$\\sum_{i=1}^{n} i = n(n+1)/2$$";
        byte[] draft = PaperPdf.draft(title, formula + "\r\n" + source + "\n∀ x ∈ ℝ\t🌲");
        Path file = Files.write(folder.resolve("草稿 one.pdf"), draft);
        assertArrayEquals(draft, PaperPdf.readValidated(file));
        assertEquals(1, PaperPdf.pageCount(file));
        try (PDDocument doc = Loader.loadPDF(draft)) {
            assertEquals(title, doc.getDocumentInformation().getTitle());
            assertNull(doc.getDocumentInformation().getAuthor());
            String text = new PDFTextStripper().getText(doc);
            assertTrue(text.contains("PLAIN-TEXT DRAFT"));
            assertTrue(text.contains(title));
            assertTrue(text.contains(formula));
            assertTrue(text.contains(source));
            assertTrue(text.contains("\\mathbb{R}"));
            assertTrue(text.contains("[U+1F332]"));
            assertTrue(text.contains("Page 1 of 1"));
        }
    }

    @Test
    void wrapsLongLinesAndTokensAndRendersTheLastPage() throws IOException {
        String body = "W".repeat(400) + "\n" + "A pair of disjoint paths. ".repeat(60)
                + "\n" + "Another line.\n".repeat(80) + "End of notes.";
        Path file = Files.write(folder.resolve("pages.pdf"), PaperPdf.draft("Example", body));
        int count = PaperPdf.pageCount(file);
        assertTrue(count >= 3);
        try (PDDocument doc = Loader.loadPDF(file.toFile())) {
            String text = new PDFTextStripper().getText(doc);
            assertTrue(text.replaceAll("\\s", "").contains("W".repeat(400)));
            assertTrue(text.contains("End of notes."));
            assertTrue(text.contains("Page " + count + " of " + count));
        }
        BufferedImage first = PaperPdf.render(file, 0, 595);
        assertEquals(595, first.getWidth());
        assertTrue(first.getHeight() > 800);
        int ink = 0;
        for (int x = 0; x < first.getWidth(); x++) {
            for (int y = 0; y < first.getHeight(); y++) {
                if ((first.getRGB(x, y) & 0xff) < 180) {
                    assertTrue(x >= 60 && x <= 535, "Text crossed the page margin");
                    ink++;
                }
            }
        }
        assertTrue(ink > 2000);
        assertEquals(900, PaperPdf.render(file, count - 1, 900).getWidth());
        assertThrows(IOException.class, () -> PaperPdf.render(file, -1, 900));
        assertThrows(IOException.class, () -> PaperPdf.render(file, count, 900));
        assertThrows(IOException.class, () -> PaperPdf.render(file, 0, 4097));
    }

    @Test
    void honorsRotationAndCropBoxAndRejectsExtremeRasterSizes() throws IOException {
        Path file = folder.resolve("rotated.pdf");
        try (PDDocument doc = new PDDocument()) {
            PDPage rotated = new PDPage();
            rotated.setCropBox(new PDRectangle(200, 400));
            rotated.setRotation(90);
            doc.addPage(rotated);
            doc.addPage(new PDPage(new PDRectangle(1, 10000)));
            doc.save(file.toFile());
        }
        BufferedImage image = PaperPdf.render(file, 0, 640);
        assertEquals(640, image.getWidth());
        assertEquals(320, image.getHeight());
        assertThrows(IOException.class, () -> PaperPdf.render(file, 1, 1000));
    }

    @Test
    void rejectsMalformedAndOverLimitFiles() throws IOException {
        Path file = folder.resolve("invalid.pdf");
        Files.writeString(file, "Just notes.");
        assertThrows(IOException.class, () -> PaperPdf.readValidated(file));
        Files.writeString(file, "%PDF-1.7\n%%EOF\n");
        assertThrows(IOException.class, () -> PaperPdf.readValidated(file));
        try (FileChannel channel = FileChannel.open(file, StandardOpenOption.WRITE)) {
            channel.position(32L * 1024 * 1024);
            channel.write(ByteBuffer.wrap(new byte[]{0}));
        }
        assertTrue(assertThrows(IOException.class, () -> PaperPdf.readValidated(file))
                .getMessage().contains("32 MiB"));
        assertThrows(IOException.class, () -> PaperPdf.draft("Title", " "));
        assertThrows(IOException.class, () -> PaperPdf.draft("Title", "a\n".repeat(12000)));
    }

    @Test
    void checksBothDeclaredAndActualPageCounts() throws IOException {
        Path file = folder.resolve("too-many.pdf");
        try (PDDocument doc = new PDDocument()) {
            for (int i = 0; i <= PaperPdf.MAX_PAGES; i++) {
                doc.addPage(new PDPage());
            }
            doc.save(file.toFile());
            assertThrows(IOException.class, () -> PaperPdf.pageCount(file));
            doc.getPages().getCOSObject().setInt(COSName.COUNT, 1);
            Path inconsistent = folder.resolve("inconsistent.pdf");
            doc.save(inconsistent.toFile());
            assertThrows(IOException.class, () -> PaperPdf.readValidated(inconsistent));
        }
    }

    @Test
    void rejectsEncryptedDocumentsIncludingThoseWithAnEmptyReaderPassword() throws IOException {
        for (String password : new String[]{"", "reader"}) {
            Path file = folder.resolve("encrypted-" + password.length() + ".pdf");
            try (PDDocument doc = new PDDocument()) {
                doc.addPage(new PDPage());
                doc.protect(new StandardProtectionPolicy("owner", password, new AccessPermission()));
                doc.save(file.toFile());
            }
            assertTrue(assertThrows(IOException.class, () -> PaperPdf.readValidated(file))
                    .getMessage().contains("Encrypted"));
            assertThrows(IOException.class, () -> PaperPdf.render(file, 0, 600));
        }
    }
}
