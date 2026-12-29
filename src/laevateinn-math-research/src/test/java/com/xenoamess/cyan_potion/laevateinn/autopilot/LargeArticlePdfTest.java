package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.xenoamess.cyan_potion.laevateinn.notebook.ArticleSource;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

import static com.xenoamess.cyan_potion.laevateinn.autopilot.ReferenceStageInventory.sha;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class LargeArticlePdfTest {
    private static final String CITATION = "The count follows from [1].";
    private static final String ENTRY = "[1] A. Example. Counts. 2024. https://example.org/counts";

    private static void text(PDDocument document, PDPage page, String value) throws IOException {
        try (var content = new PDPageContentStream(document, page)) {
            content.beginText();
            content.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 11);
            content.newLineAtOffset(40, 720);
            content.showText(value);
            content.endText();
        }
    }

    // Exercise the archive and page-index boundaries without needing a 32 MiB TeX manuscript.
    private static byte[] syntheticPdf(Path file) throws IOException {
        try (var doc = new PDDocument()) {
            for (int i = 0; i < 1001; i++) doc.addPage(new PDPage());
            var padding = new PDStream(doc);
            try (var stream = padding.createOutputStream()) {
                byte[] block = new byte[64 * 1024];
                Arrays.fill(block, (byte) ' ');
                for (int i = 0; i < 512; i++) stream.write(block);
            }
            doc.getPage(0).setContents(padding);
            text(doc, doc.getPage(999), CITATION);
            text(doc, doc.getPage(1000), ENTRY);
            doc.save(file.toFile());
        }
        assertTrue(Files.size(file) > 32L << 20);
        return Files.readAllBytes(file);
    }

    private static byte[] receipt(String id, String source, byte[] bytes) throws IOException {
        String tex = sha(source.getBytes(UTF_8));
        String pdf = sha(bytes);
        String log = "engine=TeX-Live-pdflatex\nshellEscape=disabled\nsourceSha256=" + tex
                + "\npdfSha256=" + pdf + "\npages=1001\nexitCode=0\npasses=1\n";
        var json = new JsonMapper();
        return json.writeValueAsBytes(json.createObjectNode().put("schema", 1).put("paperId", id)
                .put("edition", 1).put("sourceSha256", tex).put("pdfSha256", pdf).put("log", log));
    }

    @Test void longBooksAndCompiledArticlesReopenSeparatelyFromBoundedExchangeFiles(@TempDir Path home) throws Exception {
        var profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        Path file = home.resolve("long.pdf");
        var pdf = syntheticPdf(file);
        var imported = book.importPdf(file);
        assertEquals(Notebook.Kind.IMPORTED, book.kind(imported.id()));
        var reading = new Notebook(home, profile).readingPdf(imported.id(), 1);
        assertFalse(reading.compiled());
        assertEquals(sha(pdf), sha(reading.bytes()));
        assertEquals(1001, PaperPdf.previewBook(reading.bytes(), 1000, 128).pageCount());
        assertThrows(IOException.class, () -> PaperPdf.previewBook(reading.bytes(), 1001, 128));
        assertThrows(IOException.class, () -> PaperPdf.previewBook(reading.bytes(), 1000, 4097));
        assertThrows(IOException.class, () -> PaperPdf.validate(pdf));
        assertThrows(IOException.class, () -> PaperPdf.preview(pdf, 0, 100));

        String id = book.start(book.topics().add("Counts", "How many?").id(), "").id();
        String source = ArticleSource.write("Counts", CITATION + "\n\n# References\n" + ENTRY);
        var saved = book.store().saveDraft(id, 0, source, pdf, receipt(id, source, pdf));
        var reopened = new Notebook(home, profile);
        var snapshot = reopened.readingPdf(id, 1);
        assertTrue(snapshot.compiled());
        assertEquals(sha(pdf), sha(snapshot.bytes()));
        assertEquals(1001, PaperPdf.previewCompiled(snapshot.bytes(), 1000, 128).pageCount());
        var inventory = ReferenceStageInventory.read(reopened, id, 1, Stage.revisionOf(reopened, id));
        assertEquals(1000, inventory.sites().get("C1").page());
        assertEquals(1001, inventory.sites().get("R1").page());
        Files.writeString(saved.directory().resolve("editions/v001/build.json"), "{}");
        assertThrows(IOException.class, () -> reopened.readingPdf(id, 1));
    }

    @Test void articleTextAloneCannotBypassImportLimitsOrValidateMalformedPageCounts(@TempDir Path home) throws Exception {
        try (var doc = new PDDocument()) {
            for (int i = 0; i < 301; i++) doc.addPage(new PDPage());
            var output = new ByteArrayOutputStream();
            doc.save(output);
            byte[] pdf = output.toByteArray();
            var book = new Notebook(home, home.resolve("profile"));
            String id = book.start(book.topics().add("Counts", "How many?").id(), "").id();
            book.store().saveDraft(id, ArticleSource.write("Counts", CITATION), pdf);
            var snapshot = book.readingPdf(id, 1);
            assertFalse(snapshot.compiled());
            assertThrows(PaperPdf.PageLimitExceeded.class, () -> PaperPdf.preview(snapshot.bytes(), 0, 128));
            assertThrows(IOException.class, () -> PaperPdf.previewCompiled(pdf, 0, 4097));
            assertThrows(IOException.class, () -> PaperPdf.previewCompiled(pdf, 301, 128));
            for (long count : new long[] {0, 300, 302, (1L << 32) + 301}) {
                doc.getPages().getCOSObject().setLong(COSName.COUNT, count);
                output.reset();
                doc.save(output);
                assertThrows(IOException.class, () -> PaperPdf.validateCompiled(output.toByteArray()));
            }
        }
    }
}
