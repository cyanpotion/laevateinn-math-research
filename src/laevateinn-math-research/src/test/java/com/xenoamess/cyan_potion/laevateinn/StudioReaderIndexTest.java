package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.encryption.AccessPermission;
import org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class StudioReaderIndexTest {
    private static byte[] save(PDDocument doc) throws IOException {
        var bytes = new ByteArrayOutputStream();
        doc.save(bytes);
        return bytes.toByteArray();
    }

    private static byte[] pdf(String... contents) throws IOException {
        try (var doc = new PDDocument()) {
            var font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
            doc.getDocumentInformation().setTitle("Metadata Only");
            for (String content : contents) {
                var page = new PDPage();
                doc.addPage(page);
                if (content == null) continue;
                try (var writer = new PDPageContentStream(doc, page)) {
                    if (content.isEmpty()) {
                        var scan = new BufferedImage(12, 12, BufferedImage.TYPE_INT_RGB);
                        writer.drawImage(LosslessFactory.createFromImage(doc, scan), 10, 10);
                        continue;
                    }
                    writer.beginText();
                    writer.setFont(font, 10);
                    writer.setLeading(14);
                    writer.newLineAtOffset(45, 750);
                    for (String line : content.split("\n")) {
                        writer.showText(line);
                        writer.newLine();
                    }
                    writer.endText();
                }
            }
            return save(doc);
        }
    }

    @Test void orderedImmutablePagesOnlyIncludeVisibleLayerMatchesWithinEachPage() throws Exception {
        byte[] bytes = pdf("Graph  theory   graph THEORY", "graph", "theory", "GRAPH\ntheory");
        byte[] snapshot = bytes.clone();
        var result = StudioReaderIndex.find(bytes, "  gRAPH\tTheory ");
        assertEquals(List.of(0, 3), result.pages());
        assertTrue(result.hasText());
        assertFalse(result.partial());
        assertThrows(UnsupportedOperationException.class, () -> result.pages().add(4));
        assertArrayEquals(snapshot, bytes);
        assertFalse(result.toString().contains("Graph"));
        var miss = StudioReaderIndex.find(bytes, "Metadata Only");
        assertTrue(miss.pages().isEmpty());
        assertTrue(miss.hasText());
        assertFalse(miss.partial());
    }

    @Test void literalNotationAndComposedAccentsWorkAcrossLineWraps() throws Exception {
        byte[] bytes = pdf("co\nhomology: A[0]+B.*", "co homology: A0B", "Étude");
        assertEquals(List.of(0), StudioReaderIndex.find(bytes, "COHOMOLOGY").pages());
        assertEquals(List.of(0), StudioReaderIndex.find(bytes, "[0]+b.*").pages());
        assertEquals(List.of(2), StudioReaderIndex.find(bytes, "e\u0301TUDE").pages());
        assertTrue(StudioReaderIndex.find(bytes, "^.*$").pages().isEmpty());
    }

    @Test void firstMatchUsesTheRotatedCropAndDoesNotKeepOffPageCoordinates() throws Exception {
        try (var doc = new PDDocument()) {
            var font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
            for (int angle : List.of(0, 90, 180, 270, 0)) {
                var page = new PDPage();
                page.setCropBox(new PDRectangle(20, 70, 500, 600));
                page.setRotation(angle);
                doc.addPage(page);
                try (var writer = new PDPageContentStream(doc, page)) {
                    writer.beginText();
                    writer.setFont(font, 10);
                    writer.newLineAtOffset(120, doc.getNumberOfPages() == 5 ? 710 : 220);
                    writer.showText("Needle");
                    writer.endText();
                }
            }
            var result = StudioReaderIndex.find(save(doc), "needle");
            assertEquals(List.of(0, 1, 2, 3, 4), result.pages());
            assertEquals(List.of(0.75f, 0.2f, 0.25f, 0.8f), result.pages().stream().limit(4)
                    .map(result.baselines()::get).toList());
            assertFalse(result.baselines().containsKey(4));
            assertThrows(UnsupportedOperationException.class, () -> result.baselines().clear());
        }
    }

    @Test void blankAndImageOnlyPagesNeitherShiftNumbersNorCountAsSearchable() throws Exception {
        var scans = StudioReaderIndex.find(pdf("", null), "Metadata");
        assertFalse(scans.hasText());
        assertTrue(scans.partial());
        assertTrue(scans.pages().isEmpty());
        var mixed = StudioReaderIndex.find(pdf(null, "Find me", "", "Find me"), "find me");
        assertTrue(mixed.hasText());
        assertTrue(mixed.partial());
        assertEquals(List.of(1, 3), mixed.pages());
    }

    @Test void findsTheEndOfADensePageAndContinuesToTheNextPage() throws Exception {
        var result = StudioReaderIndex.find(pdf("needle", "x".repeat(51_000) + " needle", "needle"), "needle");
        assertEquals(List.of(0, 1, 2), result.pages());
        assertEquals(result.baselines().get(0), result.baselines().get(1));
        assertTrue(result.hasText());
        assertFalse(result.partial());
    }

    @Test void findsTheEndOfAMillionGlyphPageAndTheFollowingPage() throws Exception {
        var result = StudioReaderIndex.find(pdf("x".repeat(1_100_001) + "\nNeedle", "needle"), "needle");
        assertEquals(List.of(0, 1), result.pages());
        assertEquals(56 / 792f, result.baselines().get(0));
        assertEquals(42 / 792f, result.baselines().get(1));
        assertTrue(result.hasText());
        assertFalse(result.partial());
    }

    @Test void keepsLineGeometryAndResetsPageStateAfterDenseContent() throws Exception {
        byte[] bytes = pdf("x".repeat(50_000) + "\nfirst marker", "second marker");
        var result = StudioReaderIndex.find(bytes, "marker");
        assertEquals(List.of(0, 1), result.pages());
        assertFalse(result.partial());
        assertTrue(result.baselines().get(0) > result.baselines().get(1));
        assertTrue(StudioReaderIndex.find(bytes, "marker second").pages().isEmpty());
    }

    @Test void searchesTheWholeBookBeyondThreeHundredPages() throws Exception {
        var contents = new String[321];
        Arrays.fill(contents, "x".repeat(3500));
        contents[0] = "Needle";
        contents[320] = "Last needle";
        var result = StudioReaderIndex.find(pdf(contents), "needle");
        assertEquals(List.of(0, 320), result.pages());
        assertFalse(result.partial());
    }

    @Test void layoutAndSearchBlocksPreserveWrappedMatchesButNeverJoinRealSpaces() throws Exception {
        String prefix = "x".repeat(16_384 - 3);
        byte[] bytes = pdf(prefix + "Needle", prefix + "Nee\ndle", prefix + "Nee dle");
        var result = StudioReaderIndex.find(bytes, "needle");
        assertEquals(List.of(0, 1), result.pages());
        assertEquals(42 / 792f, result.baselines().get(1));
        assertEquals(List.of(1, 2), StudioReaderIndex.find(bytes, "nee dle").pages());
        assertFalse(result.partial());
    }

    @ParameterizedTest @ValueSource(ints = {16_384 - 6, 51_000})
    void overlappingBoldTextIsNotCountedTwiceAcrossOrWithinBlocks(int prefix) throws Exception {
        try (var doc = new PDDocument()) {
            var page = new PDPage();
            doc.addPage(page);
            try (var writer = new PDPageContentStream(doc, page)) {
                writer.beginText();
                writer.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 10);
                writer.newLineAtOffset(45, 750);
                writer.showText("x".repeat(prefix));
                writer.newLineAtOffset(0, -14);
                writer.showText("Needle");
                writer.newLineAtOffset(0, 0);
                writer.showText("Needle");
                writer.endText();
            }
            assertTrue(StudioReaderIndex.find(save(doc), "needlenee").pages().isEmpty());
        }
    }

    @Test void cancellingMidPageDoesNotReturnEarlierHitsAsACompleteResult() throws Exception {
        var bytes = pdf("needle", "x".repeat(100_000));
        var search = new FutureTask<>(() -> {
            assertThrows(InterruptedIOException.class, () -> StudioReaderIndex.find(bytes, "needle"));
            return Thread.currentThread().isInterrupted();
        });
        // Deliver the interrupt during extraction without depending on an elapsed time or a race.
        var worker = new Thread(search) {
            private int checks;
            @Override public boolean isInterrupted() {
                if (++checks == 30_000) interrupt();
                return super.isInterrupted();
            }
        };
        worker.start();
        assertTrue(search.get(30, TimeUnit.SECONDS));
    }

    @Test void acceptsEightyCodePointsAndRejectsEmptyInvalidOrOverlongQueries() throws Exception {
        byte[] bytes = pdf("Summary");
        String astral = "\uD835\uDC9C".repeat(80);
        assertTrue(StudioReaderIndex.find(bytes, astral).pages().isEmpty());
        assertThrows(IOException.class, () -> StudioReaderIndex.find(bytes, null));
        for (String bad : List.of("", " \n\t\u00A0", "\uD800", "A\u0000B", "abc\u202E", astral + "x", "a".repeat(81))) {
            assertThrows(IOException.class, () -> StudioReaderIndex.find(bytes, bad));
        }
    }

    @Test void invalidAndEncryptedDocumentsFailWithoutEchoingTheInput() throws Exception {
        assertThrows(IOException.class, () -> StudioReaderIndex.find(null, "term"));
        for (byte[] bytes : List.of(new byte[0], "%PDF-1.6 private-text".getBytes(UTF_8), new byte[(32 << 20) + 1])) {
            var failure = assertThrows(IOException.class, () -> StudioReaderIndex.find(bytes, "private-query"));
            assertFalse(failure.getMessage().contains("private"));
        }
        try (var doc = new PDDocument()) {
            doc.addPage(new PDPage());
            doc.protect(new StandardProtectionPolicy("owner", "reader", new AccessPermission()));
            var encrypted = save(doc);
            assertThrows(IOException.class, () -> StudioReaderIndex.find(encrypted, "term"));
        }
    }

    @Test void theBookshelfDraftIsSearchableAndCancellationKeepsTheInterruptFlag() throws Exception {
        byte[] draft = PaperPdf.draft("A graph", "We count paths by their length.");
        assertEquals(List.of(0), StudioReaderIndex.find(draft, "count paths").pages());
        try {
            Thread.currentThread().interrupt();
            assertThrows(InterruptedIOException.class, () -> StudioReaderIndex.find(draft, "paths"));
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
    }
}
