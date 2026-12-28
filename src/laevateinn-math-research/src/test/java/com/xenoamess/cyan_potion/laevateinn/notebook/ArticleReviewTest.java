package com.xenoamess.cyan_potion.laevateinn.notebook;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.xenoamess.cyan_potion.laevateinn.orchestration.OutboundMaterial;
import com.xenoamess.cyan_potion.laevateinn.texbuild.TexCompiler;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class ArticleReviewTest {
    private static final JsonMapper JSON = new JsonMapper();
    private static final String TITLE = "Paths and cycles";
    private static final String BODY = "# Abstract\r\n" + "We count paths. ".repeat(96)
            + "\r\n\r\nA second paragraph.\r\n# Proof\nThere are $n-1$ edges.\n";
    @TempDir Path home;
    private Notebook book;
    private String id;

    @BeforeEach void init() throws IOException {
        book = new Notebook(home, home.resolve("profile"));
        id = book.start(book.topics().add("Private topic", "How many paths?").id(), "").id();
    }

    private static byte[] pdf(boolean signed) throws IOException {
        try (var document = new PDDocument(); var output = new ByteArrayOutputStream()) {
            if (signed) document.getDocumentInformation().setAuthor("Private byline");
            var font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
            for (String text : List.of("First page", "", "Third page", "")) {
                var page = new PDPage();
                document.addPage(page);
                if (text.isEmpty()) continue;
                try (var stream = new PDPageContentStream(document, page)) {
                    stream.beginText();
                    stream.setFont(font, 12);
                    stream.newLineAtOffset(60, 600);
                    stream.showText(text);
                    stream.endText();
                }
            }
            document.save(output);
            return output.toByteArray();
        }
    }

    private void archive(byte[] pdf, int receiptEdition, String extra) throws IOException {
        String source = ArticleSource.write(TITLE, BODY);
        String texHash = ArticleBuild.digest(source.getBytes(UTF_8));
        String pdfHash = ArticleBuild.digest(pdf);
        String log = "engine=TeX-Live-pdflatex\nshellEscape=disabled\nsourceSha256=" + texHash
                + "\npdfSha256=" + pdfHash + "\npages=4\nexitCode=0\npasses=1\n" + extra;
        var receipt = new ArticleBuild(1, id, receiptEdition, texHash, pdfHash, log);
        book.store().saveDraft(id, 0, source, pdf, JSON.writeValueAsBytes(receipt));
    }

    @Test void fullTextAndPhysicalPageNumbersUseOnlyOneArchivedEdition() throws IOException {
        byte[] pdf = pdf(false);
        archive(pdf, 1, "");
        var docs = book.reviewDocuments(id, 1);
        assertEquals(Set.of("article.txt", "pages.txt", "build.json"), docs.keySet());
        assertThrows(UnsupportedOperationException.class, docs::clear);
        String article = docs.get("article.txt");
        assertEquals(TITLE + "\n" + BODY, article);
        String pages = docs.get("pages.txt");
        assertTrue(pages.contains("文字层"));
        assertTrue(pages.contains("[PDF page 1]\nFirst page"));
        assertTrue(pages.contains("[PDF page 2]\n[未提取到文字]"));
        assertTrue(pages.contains("[PDF page 3]\nThird page"));
        assertTrue(pages.contains("[PDF page 4]\n[未提取到文字]"));
        var build = JSON.readTree(docs.get("build.json"));
        assertEquals(Set.of("edition", "engine", "shellEscape", "passes", "exitCode", "pages",
                "sourceSha256", "pdfSha256", "articleSha256", "pagesTextSha256"), build.propertyStream()
                .map(Map.Entry::getKey).collect(java.util.stream.Collectors.toSet()));
        assertEquals(1, build.get("edition").intValue());
        assertEquals(4, build.get("pages").intValue());
        assertEquals("TeX-Live-pdflatex", build.get("engine").textValue());
        assertEquals("disabled", build.get("shellEscape").textValue());
        assertEquals(ArticleBuild.digest(ArticleSource.write(TITLE, BODY).getBytes(UTF_8)), build.get("sourceSha256").textValue());
        assertEquals(ArticleBuild.digest(pdf), build.get("pdfSha256").textValue());
        assertEquals(ArticleBuild.digest(article.getBytes(UTF_8)), build.get("articleSha256").textValue());
        assertEquals(ArticleBuild.digest(pages.getBytes(UTF_8)), build.get("pagesTextSha256").textValue());
        for (String text : docs.values()) {
            assertFalse(text.contains(id) || text.contains(home.toString()) || text.contains("Private topic"));
            OutboundMaterial.check(text, true);
        }
        book.saveDraft(id, 1, "New notes", "Later text");
        assertEquals(docs, book.reviewDocuments(id, 1));
        for (int edition : List.of(0, 2, 3)) assertTrue(book.reviewDocuments(id, edition).isEmpty());
    }

    @Test void modifiedSourcePdfOrReceiptNeverReturnPartialEvidence() throws IOException {
        archive(pdf(false), 1, "");
        Path edition = book.store().open(id).directory().resolve("editions/v001");
        for (String file : List.of("main.tex", "main.pdf", "build.json")) {
            Path path = edition.resolve(file);
            byte[] original = Files.readAllBytes(path);
            Files.writeString(path, "Private change");
            assertWithheld();
            Files.write(path, original);
        }
        assertEquals(3, book.reviewDocuments(id, 1).size());
    }

    @Test void wrongEditionHasNoReviewDocuments() throws IOException {
        archive(pdf(false), 2, "");
        assertTrue(book.reviewDocuments(id, 1).isEmpty());
    }

    @Test void unexpectedLogFieldsAndSignedPdfMetadataCannotEscape() throws IOException {
        archive(pdf(false), 1, "runtime=Private data\n");
        assertWithheld();
        id = book.start(book.topics().add("Another topic", "How many cycles?").id(), "").id();
        archive(pdf(true), 1, "");
        assertTrue(book.articleBuildVerified(id, 1));
        assertWithheld();
    }

    private void assertWithheld() {
        var error = assertThrows(IOException.class, () -> book.reviewDocuments(id, 1));
        assertFalse(error.getMessage().contains(home.toString()) || error.getMessage().contains("Private"));
        assertNull(error.getCause());
    }

    @Test void localCompilerProvidesAReadableArticleAndMatchingPages() throws Exception {
        assumeTrue(TexCompiler.available(), "Local pdfLaTeX installation required");
        String body = "# Abstract\nWe count the edges.\n# Proof\n"
                + "For a path on $n$ vertices there are $n-1$ edges.\n\n".repeat(90) + "End of argument.";
        book.saveArticle(id, 0, TITLE, body);
        var docs = book.reviewDocuments(id, 1);
        assertEquals(TITLE + "\n" + body, docs.get("article.txt"));
        int count = JSON.readTree(docs.get("build.json")).get("pages").intValue();
        assertTrue(count > 1);
        assertTrue(docs.get("pages.txt").contains("[PDF page " + count + "]"));
        assertTrue(docs.get("pages.txt").contains("End of argument."));
        for (String text : docs.values()) OutboundMaterial.check(text, true);
    }
}
