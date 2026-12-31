package com.xenoamess.cyan_potion.laevateinn.paperio;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.encryption.AccessPermission;
import org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy;
import org.apache.pdfbox.pdmodel.graphics.color.PDDeviceGray;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageXYZDestination;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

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
            assertTrue(text.contains("∀ x ∈ ℝ"));
            assertTrue(text.contains("[U+1F332]"));
            assertTrue(text.contains("Page 1 of 1"));
        }
    }

    @Test
    void embedsSearchableSignsAndAccentsWithVisibleInkAtTheirTextPositions() throws IOException {
        String signs = "∀∃∈∉∅⇒∇⊂⊆∪∩∧∨↦≤≠∑α→⁰⁺⁻⁼⁽⁾ⁱ₊₋₌₍₎ₕₖₗₘₙₚₛₜⱼℕℤℚℝℂ⇐⇔ⱽ⊕⊗⋅∘∣∤∥∓∎⁎※";
        String accents = "Lævateinn’s résumé, naïve façade, Brontë, Łódź";
        byte[] draft = PaperPdf.draft("∀ and ∃", signs + "\n" + accents + "\ncafe\u0301 Go\u0308del");
        BufferedImage image = PaperPdf.preview(draft, 0, 1190).image();
        try (PDDocument document = Loader.loadPDF(draft)) {
            float scale = image.getWidth() / document.getPage(0).getCropBox().getWidth();
            Set<String> visible = new HashSet<>();
            PDFTextStripper reader = new PDFTextStripper() {
                @Override
                protected void processTextPosition(TextPosition position) {
                    String glyph = position.getUnicode();
                    if (glyph != null && glyph.length() == 1 && glyph.charAt(0) > 127) {
                        int left = Math.round(position.getXDirAdj() * scale) + 1;
                        int right = Math.round((position.getXDirAdj() + position.getWidthDirAdj()) * scale) - 1;
                        int baseline = Math.round(position.getYDirAdj() * scale);
                        int top = Math.round(baseline - position.getFontSizeInPt() * scale);
                        int ink = 0;
                        for (int x = left; x < right; x++) {
                            for (int y = top; y < baseline; y++) {
                                if ((image.getRGB(x, y) & 0xff) < 180) {
                                    ink++;
                                }
                            }
                        }
                        assertTrue(ink >= 4, "No visible ink for " + glyph);
                        visible.add(glyph);
                    }
                    super.processTextPosition(position);
                }
            };
            String text = reader.getText(document);
            assertTrue(text.contains("∀ and ∃"));
            assertTrue(text.contains(signs));
            assertTrue(text.contains(accents));
            assertTrue(text.contains("café Gödel"));
            assertFalse(text.contains("§[U+"));
            signs.codePoints().forEach(cp -> assertTrue(visible.contains(Character.toString(cp))));
        }
    }

    @Test
    void marksFallbacksWithoutConfusingLiteralTexOrSplittingCodePoints() throws IOException {
        String text = "∀ \\forall  ∃ \\exists  [U+1F332]  §[U+1F332]  🌲\n"
                + "x\u200By\u200D\u0007\n" + "X".repeat(56) + "𝒳".repeat(12);
        try (PDDocument doc = Loader.loadPDF(PaperPdf.draft("Fallbacks", text))) {
            String extracted = new PDFTextStripper().getText(doc);
            assertTrue(extracted.contains("∀ \\forall  ∃ \\exists"));
            assertTrue(extracted.contains("[U+1F332]  §§[U+1F332]  §[U+1F332]"));
            assertTrue(extracted.contains("x§[U+200B]y§[U+200D]§[U+0007]"));
            assertEquals(12, extracted.split(java.util.regex.Pattern.quote("§[U+1D4B3]"), -1).length - 1);
            assertTrue(extracted.contains("marks an unavailable or invisible character"));
        }
    }

    @Test
    void archivedDraftHasPageAccurateLocalBookmarksWithoutExecutingMarkup() throws Exception {
        var notes = new Notebook(folder, folder.resolve("profile"));
        String id = notes.start(notes.topics().add("Sets", "What is the domain?").id(), "stable").id();
        String title = "Number sets";
        String body = "A short example.\n".repeat(30) + """
                # Domains

                ℕ ⊂ ℤ ⊂ ℚ ⊂ ℝ ⊂ ℂ
                ## Necessity
                x ∈ ℝ ⇔ x ∈ ℝ
                xᵀ⊗yᵏ⊕zⁿ⋅f∘g∓aᵦ∣p∤q∥r∎\\footnote{See†Lemma‡2⁎}
                \\subsubsection*{Converse}
                ~~~tex
                \\section{Example only}
                ~~~
                \\section{Consequences}
                \\input{never-executed}
                ### Last remark
                """;
        notes.saveDraft(id, 0, title, body);
        byte[] bytes = PaperPdf.readValidated(notes.store().pdf(id, 1).orElseThrow());
        assertEquals(body, notes.draft(id).orElseThrow().body());
        assertTrue(PdfDisclosure.inspect(bytes, List.of(), title, "", List.of()).isEmpty());
        try (var document = Loader.loadPDF(bytes)) {
            var domains = document.getDocumentCatalog().getDocumentOutline().getFirstChild();
            assertEquals("Domains", domains.getTitle());
            assertNull(domains.getAction());
            var location = (PDPageXYZDestination) domains.getDestination();
            assertEquals(1, location.retrievePageNumber());
            assertTrue(location.getTop() > 700);
            var child = domains.getFirstChild();
            assertEquals("Necessity", child.getTitle());
            assertEquals("Converse", child.getFirstChild().getTitle());
            assertEquals("Consequences", domains.getNextSibling().getTitle());
            assertEquals("Last remark", domains.getNextSibling().getFirstChild().getTitle());
            assertNull(domains.getNextSibling().getNextSibling());
            var reader = new PDFTextStripper();
            reader.setStartPage(2);
            String page = reader.getText(document);
            assertTrue(page.contains("# Domains"));
            assertTrue(page.contains("ℕ ⊂ ℤ ⊂ ℚ ⊂ ℝ ⊂ ℂ"));
            assertTrue(page.contains("x ∈ ℝ ⇔ x ∈ ℝ"));
            assertTrue(page.contains("xᵀ⊗yᵏ⊕zⁿ⋅f∘g∓aᵦ∣p∤q∥r∎\\footnote{See†Lemma‡2⁎}"));
            assertTrue(page.contains("\\input{never-executed}"));
        }
    }

    @Test
    void snapshotPreviewUsesTheSameBytesForCountAndImageAfterFileReplacement() throws IOException {
        byte[] original = PaperPdf.draft("Initial", "Repeated line.\n".repeat(65));
        Path file = Files.write(folder.resolve("working.pdf"), original);
        byte[] snapshot = PaperPdf.readValidated(file);
        int count = PaperPdf.pageCount(file);
        assertTrue(count > 1);
        BufferedImage expected = PaperPdf.render(file, count - 1, 320);
        Files.write(file, PaperPdf.draft("Revised", "One page only."));
        assertEquals(1, PaperPdf.pageCount(file));
        PaperPdf.validate(snapshot);
        PaperPdf.Preview actual = PaperPdf.preview(snapshot, count - 1, 320);
        assertEquals(count, actual.pageCount());
        int height = expected.getHeight();
        assertEquals(320, actual.image().getWidth());
        assertArrayEquals(expected.getRGB(0, 0, 320, height, null, 0, 320),
                actual.image().getRGB(0, 0, 320, height, null, 0, 320));
        assertArrayEquals(original, snapshot);
        assertThrows(IOException.class, () -> PaperPdf.preview(snapshot, count, 320));
        assertThrows(IOException.class, () -> PaperPdf.preview(snapshot, 0, 0));
        assertThrows(IOException.class, () -> PaperPdf.preview(new byte[10], 0, 320));
        assertThrows(IOException.class, () -> PaperPdf.validate(null));
        assertThrows(IOException.class, () -> PaperPdf.validate(new byte[0]));
    }

    @Test
    void wrapsLongFormulasWithoutDetachingScriptsOrPrintingBlankContinuationLines() throws IOException {
        String term = "x₂ⁿ+";
        String formula = "W".repeat(40) + term.repeat(90) + "x₂ⁿ";
        String word = "interdisciplinary".repeat(24);
        String body = formula + "\nA" + " ".repeat(16000) + "B\nTwo    words. " + word;
        try (PDDocument doc = Loader.loadPDF(PaperPdf.draft("Layout", body))) {
            assertEquals(1, doc.getNumberOfPages());
            String text = new PDFTextStripper().getText(doc);
            assertTrue(text.replaceAll("\\s", "").contains(formula));
            assertTrue(text.contains("Two    words."));
            assertTrue(text.replaceAll("\\s", "").contains(word));
            assertFalse(text.lines().anyMatch(line -> line.startsWith("₂") || line.startsWith("ⁿ")));
        }
    }

    @Test
    void preservesSearchableSuperscriptsAndSubscriptsInLongEquations() throws IOException {
        String equation = "xₙ₊₁ = xₙ + y⁽ⁱ⁺¹⁾ + a⁰ + b⁻² + c₍ₘ₋₁₎";
        byte[] draft = PaperPdf.draft("Sequences", equation + "\n" + "xₙ⁺¹".repeat(140));
        try (PDDocument doc = Loader.loadPDF(draft)) {
            String text = new PDFTextStripper().getText(doc);
            assertTrue(text.contains(equation), text);
            assertTrue(text.replaceAll("\\s", "").contains("xₙ⁺¹".repeat(140)));
            assertFalse(text.contains("§[U+"));
        }
    }

    @Test
    void selectedPagesKeepFormulaIndicesAndFootnoteMarkersWithTheirBases() throws IOException {
        var body = new StringBuilder();
        for (String pair : List.of("xᵀ", "aᵦ", "fⱽ", "yᵏ", "x†", "x‡", "y⁎", "z※")) {
            body.append(pair.repeat(190)).append('\n');
        }
        String formula = "xᵀ⊗yᵏ⊕zⁿ⋅f∘g∓aᵦ∣p∤q∥r∎";
        body.append(formula.repeat(120)).append("\\footnote{See†Lemma‡2⁎}");
        try (var doc = Loader.loadPDF(PaperPdf.draft("Formulas", body.toString()))) {
            assertTrue(doc.getNumberOfPages() >= 2);
            var selected = new StringBuilder();
            for (int page = 1; page <= doc.getNumberOfPages(); page++) {
                var reader = new PDFTextStripper();
                reader.setStartPage(page);
                reader.setEndPage(page);
                for (String line : reader.getText(doc).lines().toList()) {
                    if (line.isBlank() || line.startsWith("RESEARCH NOTES") || line.equals("Formulas")
                            || line.startsWith("Page ")) continue;
                    assertFalse("ᵀᵦⱽᵏ†‡⁎※ⁿ".indexOf(line.charAt(0)) >= 0, line);
                    selected.append(line);
                }
            }
            assertEquals(body.toString().replace("\n", ""), selected.toString());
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
    void honorsRotationAndCropBoxAndDownsamplesBeforeAllocatingExtremeRasters() throws IOException {
        Path file = folder.resolve("rotated.pdf");
        try (PDDocument doc = new PDDocument()) {
            PDPage rotated = new PDPage();
            rotated.setCropBox(new PDRectangle(200, 400));
            rotated.setRotation(90);
            doc.addPage(rotated);
            doc.addPage(new PDPage(new PDRectangle(1, 10000)));
            var tall = new PDPage(new PDRectangle(8000, 100));
            tall.setRotation(270);
            doc.addPage(tall);
            try (var stream = new PDPageContentStream(doc, tall)) {
                stream.addRect(0, 0, 8000, 50);
                stream.fill();
            }
            doc.addPage(new PDPage(new PDRectangle(1000, 2000)));
            doc.save(file.toFile());
        }
        BufferedImage image = PaperPdf.render(file, 0, 640);
        assertEquals(640, image.getWidth());
        assertEquals(320, image.getHeight());
        var extreme = PaperPdf.render(file, 1, 1000);
        assertEquals(1, extreme.getWidth());
        assertEquals(8192, extreme.getHeight());
        byte[] book = PaperPdf.readBook(file);
        assertEquals(320, PaperPdf.previewBook(book, 0, 640).image().getHeight());
        var tall = PaperPdf.previewBook(book, 2, 1000);
        assertEquals(4, tall.pageCount());
        assertEquals(102, tall.image().getWidth());
        assertEquals(8192, tall.image().getHeight());
        assertFalse(tall.image().getRGB(10, 2000) == tall.image().getRGB(90, 6000));
        var large = PaperPdf.previewCompiled(book, 3, 4096).image();
        assertTrue(large.getWidth() >= 3463 && large.getWidth() <= 3464);
        assertTrue(large.getHeight() >= 6927 && large.getHeight() <= 6928);
        assertTrue((long) large.getWidth() * large.getHeight() <= 24_000_000);
    }

    @Test void unsafeScanFlagsItsPageAndLeavesTheOtherPagesReadable() throws IOException {
        try (var doc = new PDDocument()) {
            doc.addPage(new PDPage());
            doc.addPage(new PDPage());
            doc.addPage(new PDPage());
            try (var stream = new PDPageContentStream(doc, doc.getPage(1))) {
                var invalid = new PDImageXObject(doc, new ByteArrayInputStream(new byte[]{1}),
                        COSName.FLATE_DECODE, 65536, 65536, 8, PDDeviceGray.INSTANCE);
                stream.drawImage(invalid, 0, 0, 20, 20);
            }
            var buffer = new ByteArrayOutputStream();
            doc.save(buffer);
            byte[] bytes = buffer.toByteArray();
            assertEquals(3, PaperPdf.previewBook(bytes, 0, 256).pageCount());
            var error = assertThrows(PaperPdf.ImageUnavailable.class, () -> PaperPdf.previewBook(bytes, 1, 256));
            assertTrue(error.getMessage().contains("第 2 页"));
            assertNull(error.getCause());
            assertEquals(256, PaperPdf.previewBook(bytes, 2, 256).image().getWidth());
        }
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
        byte[] oversized = new byte[32 * 1024 * 1024 + 1];
        assertTrue(assertThrows(IOException.class, () -> PaperPdf.readSource(
                oversized, PDDocument::getNumberOfPages)).getMessage().contains("32 MiB"));
        assertThrows(IOException.class, () -> PaperPdf.previewDraft(oversized, 0, 128));
        assertThrows(IOException.class, () -> PaperPdf.draft("Title", " "));
        assertThrows(IOException.class, () -> PaperPdf.draft(" ", "Notes"));
    }

    @Test
    void oversizedNoteTextAndTitleRoundTripThroughEveryPageOfTheArchivedPreview() throws IOException {
        Path profile = folder.resolve("profile");
        var notes = new Notebook(folder, profile);
        String id = notes.start(notes.topics().add("Trees", "Count the edges.").id(), "stable").id();
        String title = "t".repeat(1_025);
        String body = "xyz".repeat(333_334) + "end";
        notes.saveDraft(id, 0, title, body);
        var reopened = new Notebook(folder, profile);
        assertEquals(new Notebook.Draft(title, body), reopened.draft(id, 1).orElseThrow());
        var archived = reopened.readingPdf(id, 1);
        assertFalse(archived.compiled());
        byte[] bytes = archived.bytes();
        int pages;
        try (PDDocument doc = Loader.loadPDF(bytes)) {
            pages = doc.getNumberOfPages();
            assertTrue(pages > PaperPdf.MAX_PAGES);
            assertEquals(title, doc.getDocumentInformation().getTitle());
            var reader = new PDFTextStripper();
            reader.setSuppressDuplicateOverlappingText(false);
            String text = reader.getText(doc);
            assertTrue(text.contains("Page " + pages + " of " + pages));
            var visible = new StringBuilder();
            text.lines().filter(line -> !line.startsWith("RESEARCH NOTES") && !line.startsWith("Page ")
                    && !line.startsWith("Plain-text preview.")).forEach(visible::append);
            assertTrue((title + body).contentEquals(visible));
        }
        var last = PaperPdf.previewDraft(bytes, pages - 1, 180);
        assertEquals(180, last.image().getWidth());
        assertEquals(pages, last.pageCount());
        assertThrows(PaperPdf.PageLimitExceeded.class, () -> PaperPdf.validate(bytes));
    }

    @Test
    void largeArchivedNoteKeepsItsLastPageWithoutOpeningTheExternalFileLimit() throws IOException {
        var notes = new Notebook(folder, folder.resolve("profile"));
        String id = notes.start(notes.topics().add("Cycles", "How many cycles?").id(), "stable").id();
        notes.saveDraft(id, 0, "Cycles", "A path.\n".repeat(45));
        // An uncompressed stream exercises the byte boundary without requiring millions of glyphs.
        byte[] large;
        try (PDDocument doc = Loader.loadPDF(notes.store().readPdf(id, 1))) {
            var stream = doc.getDocument().createCOSStream();
            try (var output = stream.createOutputStream()) {
                byte[] block = new byte[1024 * 1024];
                for (int i = 0; i < 32; i++) output.write(block);
            }
            doc.getDocumentCatalog().getCOSObject().setItem(COSName.getPDFName("Padding"), stream);
            var bytes = new ByteArrayOutputStream();
            doc.save(bytes);
            large = bytes.toByteArray();
        }
        assertTrue(large.length > 32 * 1024 * 1024);
        notes.store().saveDraft(id, 1, notes.store().readVersion(id, 1), large);
        var snapshot = notes.readingPdf(id, 2);
        assertFalse(snapshot.compiled());
        assertArrayEquals(large, snapshot.bytes());
        assertEquals(2, PaperPdf.previewDraft(snapshot.bytes(), 1, 160).pageCount());
        assertThrows(IOException.class, () -> PaperPdf.validate(large));
        assertThrows(IOException.class, () -> PaperPdf.readSource(large, PDDocument::getNumberOfPages));
        notes.store().saveDraft(id, 2, "Unrecognized source", large);
        assertThrows(IOException.class, () -> notes.readingPdf(id, 3));
    }

    @Test
    void draftAndCompiledPagesRespectCancellationAndValidateTheEntireTree() throws IOException {
        byte[] draft = PaperPdf.draft("Counting", "A short note.");
        Thread.currentThread().interrupt();
        try {
            assertThrows(InterruptedIOException.class, () -> PaperPdf.draft("Counting", "A short note."));
            assertThrows(InterruptedIOException.class, () -> PaperPdf.previewDraft(draft, 0, 128));
            assertThrows(InterruptedIOException.class, () -> PaperPdf.preview(draft, 0, 128));
            assertThrows(InterruptedIOException.class, () -> PaperPdf.validateCompiled(draft));
            assertThrows(InterruptedIOException.class, () -> PaperPdf.previewCompiled(draft, 0, 128));
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
        assertThrows(IOException.class, () -> PaperPdf.previewDraft(draft, 1, 128));
        assertThrows(IOException.class, () -> PaperPdf.previewDraft(draft, 0, 4097));
        try (var doc = Loader.loadPDF(draft)) {
            for (long count : new long[]{501, Integer.MAX_VALUE, (1L << 32) + 1}) {
                doc.getPages().getCOSObject().setLong(COSName.COUNT, count);
                var out = new ByteArrayOutputStream();
                doc.save(out);
                byte[] malformed = out.toByteArray();
                assertThrows(IOException.class, () -> PaperPdf.previewDraft(malformed, 0, 128));
                var error = assertThrows(IOException.class, () -> PaperPdf.validateCompiled(malformed));
                if (count == Integer.MAX_VALUE && count > Runtime.getRuntime().maxMemory() / 1024)
                    assertTrue(error.getMessage().contains("内存"));
                assertThrows(IOException.class, () -> PaperPdf.previewCompiled(malformed, 0, 128));
            }
        }
    }

    @Test
    void checksBothDeclaredAndActualPageCounts() throws IOException {
        Path file = folder.resolve("too-many.pdf");
        try (PDDocument doc = new PDDocument()) {
            for (int i = 0; i <= PaperPdf.MAX_PAGES; i++) {
                doc.addPage(new PDPage());
            }
            doc.save(file.toFile());
            var limit = assertThrows(PaperPdf.PageLimitExceeded.class, () -> PaperPdf.pageCount(file));
            assertEquals("PDF 共 301 页，超过单卷 300 页上限。", limit.getMessage());
            int pages = PaperPdf.readSource(Files.readAllBytes(file), PDDocument::getNumberOfPages);
            assertEquals(301, pages);
            for (long declared : new long[]{0, 1, Integer.MAX_VALUE, (1L << 32) + 301}) {
                doc.getPages().getCOSObject().setLong(COSName.COUNT, declared);
                Path inconsistent = folder.resolve("inconsistent-" + declared + ".pdf");
                doc.save(inconsistent.toFile());
                var invalid = assertThrows(IOException.class, () -> PaperPdf.readValidated(inconsistent));
                assertEquals(declared == Integer.MAX_VALUE, invalid instanceof PaperPdf.PageLimitExceeded);
                assertThrows(IOException.class, () -> PaperPdf.readSource(Files.readAllBytes(inconsistent),
                        ignored -> fail("Unverified page tree reached a reader")));
                assertThrows(IOException.class, () -> PaperPdf.readBook(inconsistent));
                assertThrows(IOException.class, () -> PaperPdf.readBook(Files.readAllBytes(inconsistent),
                        ignored -> fail("Unverified page tree reached the bookshelf")));
            }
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
            assertThrows(IOException.class, () -> PaperPdf.readSource(Files.readAllBytes(file),
                    ignored -> fail("Encrypted original reached a reader")));
            assertThrows(IOException.class, () -> PaperPdf.readBook(file));
            assertThrows(IOException.class, () -> PaperPdf.render(file, 0, 600));
        }
    }
}
