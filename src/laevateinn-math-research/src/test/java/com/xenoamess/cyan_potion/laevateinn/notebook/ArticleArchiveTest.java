package com.xenoamess.cyan_potion.laevateinn.notebook;

import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.texbuild.TexCompiler;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class ArticleArchiveTest {
    @TempDir Path home;

    private Notebook desk() throws IOException {
        return new Notebook(home, home.resolve("profile"));
    }

    @Test void manualEditsAndBuildFailuresNeverProduceAReceiptOrAReplacement() throws Exception {
        var book = desk();
        String id = book.start(book.topics().add("Paths", "How many?").id(), "").id();
        var paper = book.saveDraft(id, "Paths", "Initial notes.");
        var run = book.run(id);
        Path head = paper.directory().resolve(".git/refs/heads/master");
        byte[] original = Files.readAllBytes(head);
        assertFalse(book.articleBuildVerified(id, 1));
        assertThrows(IOException.class, () -> book.saveArticle(id, 1, "Paths", "$\\input{forbidden}$"));
        assertThrows(IOException.class, () -> book.saveArticle(id, 0, "Paths", "A stale version."));
        Thread.currentThread().interrupt();
        try {
            assertThrows(InterruptedException.class, () -> book.saveArticle(id, 1, "Paths", "Interrupted."));
        } finally {
            Thread.interrupted();
        }
        assertFalse(book.articleBuildVerified(id, 2));
        assertArrayEquals(original, Files.readAllBytes(head));
        assertEquals(paper, desk().store().open(id));
        assertEquals(run, desk().run(id));
        assertEquals("Initial notes.", desk().draft(id).orElseThrow().body());
    }

    @Test void installedCompilerProducesOneVerifiedReopenableArticle() throws Exception {
        assumeTrue(TexCompiler.available(), "Local pdfLaTeX installation required");
        var book = desk();
        var paper = book.start(book.topics().add("Finite sums", "Can we pair the terms?").id(), "");
        String id = paper.id();
        var run = book.run(id);
        var article = new Notebook.Draft("A finite sum", "# Abstract\r\nWe add the first positive integers.\r\n\r\n"
                + "# Proof\nFor $n \\in \\mathbb{N}$ we pair opposite terms.\n"
                + "\\[\\sum_{k=1}^n k = \\frac{n(n+1)}{2}.\\]\n");
        var saved = book.saveArticle(id, 0, article.title(), article.body());
        assertEquals(1, saved.versions().size());
        var reopened = desk();
        assertEquals(run, reopened.run(id));
        assertEquals(article, reopened.draft(id).orElseThrow());
        assertEquals(article, reopened.draft(id, 1).orElseThrow());
        assertTrue(reopened.articleBuildVerified(id, 1));
        assertEquals(ArticleSource.write(article.title(), article.body()), reopened.store().readVersion(id, 1));
        Path record = saved.directory().resolve("editions/v001/build.json");
        String log = Files.readString(record);
        assertTrue(log.contains("pdflatex") && log.contains("shellEscape=disabled"));
        assertFalse(log.contains(home.toString()));
        assertFalse(log.contains("opposite terms"));
        var pdf = reopened.store().readPdf(id, 1, 32 * 1024 * 1024);
        assertTrue(PaperPdf.preview(pdf, 0, 360).pageCount() > 0);
        try (var document = Loader.loadPDF(pdf)) {
            assertEquals(document.getNumberOfPages(), reopened.verifiedPageCount(id, 1).orElseThrow());
            String text = new PDFTextStripper().getText(document);
            assertTrue(text.contains("opposite terms"), text);
            assertFalse(text.contains("Plain-text preview"));
            assertFalse(text.contains("\\frac"));
        }

        // A real compilation error cannot silently produce an edition using the plain-text preview.
        assertThrows(IOException.class, () -> reopened.saveArticle(id, 1, "Broken", "Check $\\frac{1}$."));
        assertEquals(saved, reopened.store().open(id));
        reopened.saveDraft(id, 1, article.title(), article.body());
        assertFalse(reopened.articleBuildVerified(id, 2));
        assertTrue(reopened.verifiedPageCount(id, 2).isEmpty());
        assertTrue(reopened.articleBuildVerified(id, 1));
        Files.writeString(record, "{}");
        assertThrows(IOException.class, () -> reopened.articleBuildVerified(id, 1));
        assertThrows(IOException.class, () -> reopened.verifiedPageCount(id, 1));
    }
}
