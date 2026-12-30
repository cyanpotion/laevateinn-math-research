package com.xenoamess.cyan_potion.laevateinn.notebook;

import com.fasterxml.jackson.databind.json.JsonMapper;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class VerifiedPageCountTest {
    private static final JsonMapper JSON = new JsonMapper();
    @TempDir Path home;

    private Notebook open() throws IOException {
        return new Notebook(home, home.resolve("profile"));
    }

    private static String start(Notebook book) throws IOException {
        return book.start(book.topics().add("Paths", "How many paths?").id(), "").id();
    }

    private static byte[] pdf(int pages, PDRectangle size) throws IOException {
        try (var document = new PDDocument(); var output = new ByteArrayOutputStream()) {
            for (int i = 0; i < pages; i++) document.addPage(new PDPage(size));
            document.save(output);
            return output.toByteArray();
        }
    }

    // Register the exact fixture bytes through PaperStore. No TeX installation is needed.
    private static byte[] receipt(String id, int edition, String source, byte[] pdf, int claimed) throws IOException {
        String tex = ArticleBuild.digest(source.getBytes(UTF_8));
        String file = ArticleBuild.digest(pdf);
        String log = "engine=TeX-Live-pdflatex\nshellEscape=disabled\nsourceSha256=" + tex
                + "\npdfSha256=" + file + "\npages=" + claimed + "\nexitCode=0\npasses=1\n";
        return JSON.writeValueAsBytes(new ArticleBuild(1, id, edition, tex, file, log));
    }

    private static Path archive(Notebook book, String id, int edition, int pages) throws IOException {
        String source = ArticleSource.write("Paths", "We count paths.");
        byte[] pdf = pdf(pages, PDRectangle.A4);
        return book.store().saveDraft(id, edition - 1, source, pdf,
                receipt(id, edition, source, pdf, pages)).directory();
    }

    @Test void sameEditionRechecksArchivedBytesEvenWhenPageCountIsUnchanged() throws IOException {
        var book = open();
        String id = start(book);
        Path paper = archive(book, id, 1, 2);
        Path archived = paper.resolve("editions/v001/main.pdf");
        byte[] original = Files.readAllBytes(archived);
        byte[] longer = pdf(5, PDRectangle.A4);
        assertEquals(2, book.verifiedPageCount(id, 1).orElseThrow());
        Files.write(paper.resolve("manuscript/main.pdf"), longer);
        assertEquals(2, book.verifiedPageCount(id, 1).orElseThrow());

        for (byte[] replacement : List.of(pdf(2, PDRectangle.LETTER), longer)) {
            Files.write(archived, replacement);
            assertThrows(IOException.class, () -> book.verifiedPageCount(id, 1));
            var reopened = open();
            assertThrows(IOException.class, () -> reopened.verifiedPageCount(id, 1));
            Files.write(archived, original);
            assertEquals(2, reopened.verifiedPageCount(id, 1).orElseThrow());
        }
    }

    @Test void changingOnlyTheRecordedPassCountInvalidatesAnOtherwiseValidBuild() throws IOException {
        var book = open();
        String id = start(book);
        Path record = archive(book, id, 1, 3).resolve("editions/v001/build.json");
        String original = Files.readString(record);
        assertEquals(3, book.verifiedPageCount(id, 1).orElseThrow());
        Files.writeString(record, original.replace("passes=1", "passes=2"));
        assertThrows(IOException.class, () -> book.verifiedPageCount(id, 1));
        var reopened = open();
        assertThrows(IOException.class, () -> reopened.verifiedPageCount(id, 1));
        Files.writeString(record, original);
        assertEquals(3, reopened.verifiedPageCount(id, 1).orElseThrow());
    }

    @Test void registeredHashesCannotSubstituteForPageTreeOrEditionChecks() throws IOException {
        var book = open();
        String id = start(book);
        String source = ArticleSource.write("Paths", "We count paths.");
        byte[] pdf = pdf(3, PDRectangle.A4);
        book.store().saveDraft(id, 0, source, pdf, receipt(id, 1, source, pdf, 2));
        book.store().saveDraft(id, 1, source, pdf, receipt(id, 1, source, pdf, 3));
        book.store().saveDraft(id, 2, source, pdf, receipt("other", 3, source, pdf, 3));
        for (var reader : List.of(book, open())) {
            assertThrows(IOException.class, () -> reader.verifiedPageCount(id, 1));
            assertTrue(reader.verifiedPageCount(id, 2).isEmpty());
            assertTrue(reader.verifiedPageCount(id, 3).isEmpty());
        }
    }

    @Test void importedPdfNeverAcquiresLocalBuildProvenance() throws IOException {
        var book = open();
        String id = book.importPdf(Files.write(home.resolve("reference.pdf"), pdf(4, PDRectangle.A4))).id();
        assertThrows(IOException.class, () -> book.saveDraft(id, "Paths", "A revision."));
        // Simulate an imported collection containing a fully registered, matching article and receipt.
        archive(book, id, 2, 3);
        for (var reader : List.of(book, open())) {
            assertEquals(Notebook.Kind.IMPORTED, reader.kind(id));
            assertTrue(reader.store().readBuildRecord(id, 2, 65536).isPresent());
            assertTrue(reader.verifiedPageCount(id, 1).isEmpty());
            assertTrue(reader.verifiedPageCount(id, 2).isEmpty());
            assertFalse(reader.readingPdf(id, 2).compiled());
        }
    }

    @Test void switchingBackwardsAcrossBuildsAndNotesKeepsEachEditionsOwnCount() throws IOException {
        var book = open();
        String id = start(book);
        archive(book, id, 1, 2);
        archive(book, id, 2, 5);
        book.saveDraft(id, 2, "Paths", "Notes for the next edition.");
        for (var reader : List.of(book, open())) {
            assertTrue(reader.verifiedPageCount(id, 3).isEmpty());
            assertEquals(5, reader.verifiedPageCount(id, 2).orElseThrow());
            assertEquals(2, reader.verifiedPageCount(id, 1).orElseThrow());
            assertEquals(5, reader.verifiedPageCount(id, 2).orElseThrow());
            assertTrue(reader.verifiedPageCount(id, 0).isEmpty());
            assertTrue(reader.verifiedPageCount(id, 4).isEmpty());
        }
    }
}
