package com.xenoamess.cyan_potion.laevateinn.reproduce;

import com.xenoamess.cyan_potion.laevateinn.notebook.ArticleSource;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.texbuild.TexCompiler;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.common.PDStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

@Timeout(360)
final class LongReproductionTest {
    private static final Path HOME = Path.of(".");
    private static final String TITLE = "Counting edges";
    @TempDir Path temp;

    @Test void theLastPageOfALongCompiledEditionIsComparedEvenWithoutTheOriginalShelf() throws Exception {
        assumeTrue(TexCompiler.available());
        var collection = temp.resolve("papers");
        var book = new Notebook(HOME, temp.resolve("profile"), collection);
        String id = book.start(book.topics().add("Paths", "How many edges?").id(), "stable").id();
        String body = "Each step adds one edge.\n\n".repeat(13_000) + "Final count: ten.";
        book.saveArticle(id, 0, TITLE, body);
        byte[] pdf = book.store().readPdf(id, 1);
        int pages = PaperPdf.validateCompiled(pdf);
        assertTrue(pages > 300);
        assertThrows(PaperPdf.PageLimitExceeded.class, () -> PaperPdf.validate(pdf));
        var preview = LocalReproduction.preview(book, id, 1, HOME);
        assertTrue(preview.compiled());
        Path file = temp.resolve("portable.zip");
        String report = LocalReproduction.export(book, id, HOME, preview, file);
        assertTrue(report.contains("已与存档 PDF 逐页比对"));
        assertTrue(report.contains(pages + " 页在 96 DPI 下渲染一致"));
        assertArrayEquals(pdf, book.store().readPdf(id, 1));
        Files.move(collection, temp.resolve("offline"));
        String digest = LocalReproduction.archiveDigest(file);
        assertTrue(LocalReproduction.verify(HOME, file, digest).contains(pages + " 页在 96 DPI 下渲染一致"));

        var changed = new Notebook.Draft(TITLE, body.replace("ten.", "six."));
        Path mismatch = temp.resolve("mismatch.zip");
        new RebuiltZip(1, preview.rulesSha256(), "MiKTeX-pdflatex", changed, pdf).write(Files.newOutputStream(mismatch));
        String hash = LocalReproduction.archiveDigest(mismatch);
        var failure = assertThrows(LocalReproduction.Notice.class, () -> LocalReproduction.verify(HOME, mismatch, hash));
        assertTrue(failure.getMessage().contains("第 " + pages + " 页"), failure.getMessage());
    }

    @Test void independentRebuildChecksLargeStoredSourceAndPdfWithoutUsingSnapshotLimits() throws Exception {
        assumeTrue(TexCompiler.available());
        String body = ("A" + " ".repeat(1900) + "path.\n").repeat(960) + "A final edge.";
        String source = ArticleSource.write(TITLE, body);
        assertTrue(source.getBytes(UTF_8).length > (4 << 20));
        byte[] compiled = TexCompiler.compile(TITLE, body, source).pdf();
        // An uncompressed whitespace stream changes the PDF's size but not its rendered pages.
        Path padded = temp.resolve("padded.pdf");
        try (var document = Loader.loadPDF(compiled)) {
            var page = document.getPage(0);
            var streams = new ArrayList<PDStream>();
            page.getContentStreams().forEachRemaining(streams::add);
            var padding = new PDStream(document);
            try (var output = padding.createOutputStream()) {
                byte[] spaces = " ".repeat(8192).getBytes(UTF_8);
                for (int i = 0; i < 4096; i++) output.write(spaces);
            }
            streams.add(padding);
            page.setContents(streams);
            document.save(padded.toFile());
        }
        assertTrue(Files.size(padded) > (32 << 20));
        Path file = temp.resolve("large.zip");
        new RebuiltZip(1, "a".repeat(64), "MiKTeX-pdflatex", new Notebook.Draft(TITLE, body),
                Files.readAllBytes(padded)).write(Files.newOutputStream(file));
        assertTrue(Files.size(file) > (36 << 20) + (48 << 10));
        String hash = LocalReproduction.archiveDigest(file);
        assertTrue(LocalReproduction.verify(HOME, file, hash).contains("96 DPI 下渲染一致"));
        assertEquals(hash, LocalReproduction.archiveDigest(file));
        assertFalse(Files.exists(temp.resolve("paper")));
    }

    @Test void theDigestAndReaderRejectAnArchiveThatAcquiredAnotherLinkAfterApproval() throws IOException {
        Path file = temp.resolve("original.zip");
        new RebuiltZip(1, "a".repeat(64), "MiKTeX-pdflatex", new Notebook.Draft(TITLE, "A path."),
                "%PDF-1.4".getBytes(UTF_8)).write(Files.newOutputStream(file));
        String hash = RebuiltZip.fileDigest(file);
        Path alias = Files.createLink(temp.resolve("alias.zip"), file);
        assertThrows(IOException.class, () -> RebuiltZip.fileDigest(alias));
        assertThrows(IOException.class, () -> RebuiltZip.read(file, hash));
        assertEquals(-1, Files.mismatch(file, alias));
    }

    @Test void compressionAndImpossibleDeclaredSizesAreRejectedBeforeAllocatingThePayload() throws IOException {
        Path file = temp.resolve("invalid.zip");
        for (boolean compressed : new boolean[]{true, false}) {
            try (var zip = new ZipOutputStream(Files.newOutputStream(file))) {
                SnapshotZip.put(zip, "manifest.json", "{}".getBytes(UTF_8));
                SnapshotZip.put(zip, "README.md", "Notes".getBytes(UTF_8));
                if (compressed) {
                    zip.putNextEntry(new ZipEntry("paper/main.tex"));
                    zip.write(" ".repeat(8192).getBytes(UTF_8));
                } else {
                    SnapshotZip.put(zip, "paper/main.tex", "Notes".getBytes(UTF_8));
                }
            }
            if (!compressed) {
                byte[] bytes = Files.readAllBytes(file);
                int path = new String(bytes, java.nio.charset.StandardCharsets.ISO_8859_1).indexOf("paper/main.tex");
                assertTrue(path > 30);
                var header = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
                header.putInt(path - 12, Integer.MAX_VALUE);
                header.putInt(path - 8, Integer.MAX_VALUE);
                Files.write(file, bytes);
            }
            String hash = RebuiltZip.fileDigest(file);
            assertThrows(IOException.class, () -> RebuiltZip.read(file, hash));
            assertFalse(Files.exists(temp.resolve("paper")));
        }
    }
}
