package com.xenoamess.cyan_potion.laevateinn.sources;

import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.sources.ReadingPassages.Passage;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.common.PDStream;
import org.apache.pdfbox.pdmodel.documentinterchange.markedcontent.PDPropertyList;
import org.apache.pdfbox.pdmodel.encryption.AccessPermission;
import org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory;
import org.apache.pdfbox.pdmodel.graphics.state.RenderingMode;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationFreeText;
import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.List;
import java.util.stream.Collectors;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class ReadingPassagesTest {
    @Test void keepsPhysicalPagesAndSkipsBlanksScansAndIsolatedPageNumbers() throws Exception {
        byte[] pdf = pdf(null, "Two paths", "", "4", "A[2] < B[3]", null);
        byte[] original = pdf.clone();
        var read = ReadingPassages.extract(pdf);
        assertEquals(6, read.pageCount());
        assertEquals(List.of(1, 3, 4, 6), read.unreadablePages());
        assertEquals(List.of(new Passage(2, 1, "Two paths"), new Passage(5, 1, "A[2] < B[3]")), read.passages());
        assertEquals("Two pathsA[2] < B[3]".length(), read.characters());
        assertTrue(read.page(3).isEmpty());
        assertEquals(read.passages().getLast(), read.page(5).getFirst());
        assertFalse(read.passages().toString().contains("Two paths"));
        assertThrows(UnsupportedOperationException.class, () -> read.page(2).clear());
        assertThrows(UnsupportedOperationException.class, () -> read.passages().clear());
        assertThrows(UnsupportedOperationException.class, () -> read.unreadablePages().clear());
        assertArrayEquals(original, pdf);
    }

    @Test void croppedAndRotatedPagesDoNotIncludeOffPageText() throws Exception {
        try (var doc = new PDDocument()) {
            var font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
            for (int angle : List.of(0, 90, 180, 270)) {
                var page = new PDPage();
                page.setRotation(angle);
                page.setCropBox(new PDRectangle(100, 100, 400, 400));
                doc.addPage(page);
                try (var out = new PDPageContentStream(doc, page)) {
                    out.beginText();
                    out.setFont(font, 10);
                    out.newLineAtOffset(120, 530);
                    out.showText("Outside");
                    out.newLineAtOffset(0, -200);
                    out.showText("Inside");
                    out.endText();
                }
            }
            var read = ReadingPassages.extract(save(doc));
            for (int page = 1; page <= 4; page++) {
                assertEquals("Inside", read.page(page).getFirst().text());
            }
        }
    }

    @Test void scansAloneHaveNoTextToSend() throws Exception {
        var read = ReadingPassages.extract(pdf("", null, "  "));
        assertEquals(List.of(1, 2, 3), read.unreadablePages());
        assertTrue(read.passages().isEmpty());
        assertEquals(0, read.characters());
    }

    @Test void aReplacementCharacterInAFormulaFlagsTheWholePageForReview() throws Exception {
        try (var doc = new PDDocument()) {
            var font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
            var mapping = new PDStream(doc);
            try (var writer = mapping.createOutputStream()) {
                writer.write("""
                        begincmap
                        1 begincodespacerange <00> <FF> endcodespacerange
                        1 beginbfchar <3C> <FFFD> endbfchar
                        endcmap
                        """.getBytes(UTF_8));
            }
            font.getCOSObject().setItem(COSName.TO_UNICODE, mapping);
            for (String value : List.of("x < y", "x = y")) {
                var page = new PDPage();
                doc.addPage(page);
                try (var out = new PDPageContentStream(doc, page)) {
                    out.beginText();
                    out.setFont(font, 10);
                    out.newLineAtOffset(30, 400);
                    out.showText(value);
                    out.endText();
                }
            }
            var read = ReadingPassages.extract(save(doc));
            assertEquals(List.of(1), read.unreadablePages());
            assertEquals(List.of(new Passage(2, 1, "x = y")), read.passages());
        }
    }

    @Test void skipsPrivateMarkupAndNonPrintingText() throws Exception {
        try (var doc = new PDDocument()) {
            doc.getDocumentInformation().setAuthor("Private byline");
            var page = new PDPage();
            doc.addPage(page);
            var annotation = new PDAnnotationFreeText();
            annotation.setContents("Private review");
            page.getAnnotations().add(annotation);
            try (var out = new PDPageContentStream(doc, page)) {
                out.beginText();
                out.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 10);
                out.newLineAtOffset(50, 700);
                var properties = new COSDictionary();
                properties.setString(COSName.ACTUAL_TEXT, "Private replacement");
                out.beginMarkedContent(COSName.getPDFName("Span"), PDPropertyList.create(properties));
                out.showText("Read me");
                out.endMarkedContent();
                out.setRenderingMode(RenderingMode.NEITHER);
                out.showText("Private hidden layer");
                out.endText();
            }
            var read = ReadingPassages.extract(save(doc));
            assertEquals("Read me", read.passages().getFirst().text());
        }
    }

    @Test void longPagesBreakAtLinesAndRestartNumberingWithoutTruncation() throws Exception {
        String line = "We compare two paths in this graph and count their common edges.";
        String page = (line + "\n").repeat(48);
        byte[] pdf = pdf(page, "Next page");
        var read = ReadingPassages.extract(pdf);
        assertEquals(read.passages(), ReadingPassages.extract(pdf).passages());
        var first = read.page(1);
        assertTrue(first.size() > 1);
        for (int i = 0; i < first.size(); i++) {
            assertEquals(i + 1, first.get(i).part());
            assertTrue(first.get(i).text().length() <= 1600);
        }
        assertEquals(page.strip(), first.stream().map(Passage::text).collect(Collectors.joining("\n")));
        assertEquals(new Passage(2, 1, "Next page"), read.page(2).getFirst());
    }

    @Test void longUnbrokenFormulaDoesNotSplitAstralOrCombiningCharacters() {
        for (String symbol : List.of("𝒜", "a\u0301")) {
            String prefix = "x".repeat(1599);
            String input = prefix + symbol + "z".repeat(1600);
            var parts = ReadingPassages.split(3, input);
            assertEquals(prefix, parts.getFirst().text());
            assertTrue(parts.get(1).text().startsWith(symbol));
            assertEquals(input, parts.stream().map(Passage::text).collect(Collectors.joining()));
        }
    }

    @Test void denseVisiblePageKeepsAllGlyphsThroughTheLastPageOfALongBook() throws Exception {
        try (var doc = new PDDocument()) {
            var font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
            for (int i = 0; i < 300; i++) doc.addPage(new PDPage());
            var page = new PDPage();
            doc.addPage(page);
            try (var out = new PDPageContentStream(doc, page)) {
                out.beginText();
                out.setFont(font, 1);
                out.setLeading(2);
                out.newLineAtOffset(4, 750);
                for (int i = 0; i < 46; i++) {
                    out.showText("x".repeat(1200));
                    out.newLine();
                }
                out.showText("Last visible line");
                out.endText();
            }
            var read = ReadingPassages.extract(save(doc));
            assertEquals(301, read.pageCount());
            assertEquals(300, read.unreadablePages().size());
            assertTrue(read.page(300).isEmpty());
            assertEquals(read.passages(), read.page(301));
            assertEquals(301, read.passages().getFirst().page());
            assertEquals(55_200, read.passages().stream().flatMapToInt(s -> s.text().chars())
                    .filter(c -> c == 'x').count());
            assertTrue(read.passages().getLast().text().endsWith("Last visible line"));
        }
    }

    @Test void expandedUnicodePassagesReachTheEndWithoutChangingSelectionSize() throws Exception {
        // Exercise the full text volume with a small PDF and relatively few glyph positions.
        try (var doc = new PDDocument()) {
            var font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
            var mapping = new PDStream(doc);
            try (var writer = mapping.createOutputStream()) {
                writer.write("""
                        begincmap
                        1 begincodespacerange <00> <FF> endcodespacerange
                        1 beginbfchar <78> <%s> endbfchar
                        endcmap
                        """.formatted("0078".repeat(64)).getBytes(UTF_8));
            }
            font.getCOSObject().setItem(COSName.TO_UNICODE, mapping);
            for (int i = 0; i < 55; i++) {
                var page = new PDPage();
                doc.addPage(page);
                try (var out = new PDPageContentStream(doc, page)) {
                    out.beginText();
                    out.setFont(font, 1);
                    out.newLineAtOffset(10, 400);
                    out.showText("x".repeat(1000));
                    out.endText();
                }
            }
            var read = ReadingPassages.extract(save(doc));
            assertEquals(3_520_000, read.characters());
            assertEquals(2200, read.passages().size());
            String part = "x".repeat(1600);
            assertEquals(new Passage(55, 40, part), read.passages().getLast());
            assertEquals(new Passage(51, 1, part), read.passages().get(2000));
            assertEquals(new Passage(1, 1, part), read.page(1).getFirst());
            assertTrue(read.passages().stream().allMatch(p -> part.equals(p.text())));
        }
    }

    @Test void individuallyDrawnGlyphsStayReadableThroughTheLastPartOfALongBook() throws Exception {
        // Each page is small. Typesetters may emit one text-showing operator per glyph.
        try (var doc = new PDDocument()) {
            var resources = new PDResources();
            resources.put(COSName.getPDFName("F1"), new PDType1Font(Standard14Fonts.FontName.HELVETICA));
            String lines = ("(x) Tj\n".repeat(64) + "T*\n").repeat(32);
            for (int i = 1; i <= 1001; i++) {
                var page = new PDPage();
                page.setResources(resources);
                var content = new PDStream(doc);
                try (var out = content.createOutputStream(COSName.FLATE_DECODE)) {
                    out.write(("BT /F1 7 Tf 40 750 Td 9 TL\n" + lines + "(Page " + i + ") Tj ET\n").getBytes(UTF_8));
                }
                page.setContents(content);
                doc.addPage(page);
            }
            var read = ReadingPassages.extract(save(doc));
            assertEquals(1001, read.pageCount());
            assertTrue(read.unreadablePages().isEmpty());
            assertEquals(2002, read.passages().size());
            assertEquals(1001L * 32 * 64, read.passages().stream().flatMapToInt(p -> p.text().chars())
                    .filter(c -> c == 'x').count());
            for (int i : List.of(1, 500, 1001)) {
                assertEquals(read.page(i).getFirst(), read.passages().get((i - 1) * 2));
                var last = read.page(i).getLast();
                assertEquals(i, last.page());
                assertEquals(2, last.part());
                assertTrue(last.text().endsWith("Page " + i));
            }
        }
    }

    @Test void aSinglePageOfExcessiveDrawingOperationsStillAbortsThePreview() throws Exception {
        try (var doc = new PDDocument()) {
            var page = new PDPage();
            doc.addPage(page);
            var content = new PDStream(doc);
            try (var out = content.createOutputStream(COSName.FLATE_DECODE)) {
                // Ending an empty path costs CPU without using the visible glyph budget.
                byte[] block = "n\n".repeat(2_000).getBytes(UTF_8);
                for (int i = 0; i < 1_001; i++) out.write(block);
            }
            page.setContents(content);
            byte[] pdf = save(doc);
            var error = assertThrows(IOException.class, () -> ReadingPassages.extract(pdf));
            assertTrue(error.getMessage().contains("复杂"));
            assertNull(error.getCause());
        }
    }

    @Test void excessiveOffPageGlyphsAbortTheEntirePreview() throws Exception {
        byte[] pdf = pdf("First", "x".repeat(50_500), "Last");
        var error = assertThrows(IOException.class, () -> ReadingPassages.extract(pdf));
        assertTrue(error.getMessage().contains("复杂"));
        assertFalse(error.getMessage().contains("First"));
        assertNull(error.getCause());
    }

    @Test void documentBudgetCountsEvenInvisibleGlyphs() throws Exception {
        String[] pages = new String[23];
        java.util.Arrays.fill(pages, "x".repeat(50_000));
        byte[] pdf = pdf(pages);
        var error = assertThrows(IOException.class, () -> ReadingPassages.extract(pdf));
        assertTrue(error.getMessage().contains("复杂"));
    }

    @Test void invalidAndEncryptedPdfsFailWithoutExposingInput() throws Exception {
        var error = assertThrows(IOException.class,
                () -> ReadingPassages.extract("%PDF-1.7 private fragment".getBytes(UTF_8)));
        assertFalse(error.getMessage().contains("private"));
        assertNull(error.getCause());
        try (var doc = new PDDocument()) {
            doc.addPage(new PDPage());
            doc.protect(new StandardProtectionPolicy("owner", "reader", new AccessPermission()));
            byte[] encrypted = save(doc);
            assertThrows(IOException.class, () -> ReadingPassages.extract(encrypted));
        }
    }

    @Test void readsBookshelfDraftMathAndHonorsCancellation() throws Exception {
        byte[] pdf = PaperPdf.draft("On paths", "Theorem 1. For all n ≥ 2, x ≠ y.");
        var read = ReadingPassages.extract(pdf);
        assertTrue(read.passages().getFirst().text().contains("For all n ≥ 2, x ≠ y."));
        try {
            Thread.currentThread().interrupt();
            assertThrows(InterruptedIOException.class, () -> ReadingPassages.extract(pdf));
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
    }

    private static byte[] pdf(String... pages) throws IOException {
        try (var doc = new PDDocument()) {
            var font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
            for (String text : pages) {
                var page = new PDPage();
                doc.addPage(page);
                if (text == null) continue;
                try (var out = new PDPageContentStream(doc, page)) {
                    if (text.isEmpty()) {
                        var scan = new BufferedImage(10, 10, BufferedImage.TYPE_INT_RGB);
                        out.drawImage(LosslessFactory.createFromImage(doc, scan), 10, 10);
                        continue;
                    }
                    out.beginText();
                    out.setFont(font, 10);
                    out.setLeading(14);
                    out.newLineAtOffset(40, 750);
                    for (String line : text.split("\n")) {
                        out.showText(line);
                        out.newLine();
                    }
                    out.endText();
                }
            }
            return save(doc);
        }
    }

    private static byte[] save(PDDocument doc) throws IOException {
        var out = new ByteArrayOutputStream();
        doc.save(out);
        return out.toByteArray();
    }
}
