package com.xenoamess.cyan_potion.laevateinn.notebook;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.xenoamess.cyan_potion.laevateinn.orchestration.OutboundMaterial;
import com.xenoamess.cyan_potion.laevateinn.texbuild.TexCompiler;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDStream;
import org.apache.pdfbox.pdmodel.documentinterchange.markedcontent.PDPropertyList;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.pdmodel.graphics.state.RenderingMode;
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

    @Test void aMissingOperatorWarnsOnlyOnItsPageAndHiddenPdfTextNeverLeavesTheReader() throws IOException {
        try (var doc = new PDDocument(); var output = new ByteArrayOutputStream()) {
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
            for (String formula : List.of("", "x < y", "x = y", "")) {
                var page = new PDPage();
                doc.addPage(page);
                if (formula.isEmpty()) continue;
                try (var stream = new PDPageContentStream(doc, page)) {
                    stream.beginText();
                    stream.setFont(font, 12);
                    stream.newLineAtOffset(60, 600);
                    stream.showText(formula);
                    var properties = new COSDictionary();
                    properties.setString(COSName.ACTUAL_TEXT, "Private replacement");
                    stream.beginMarkedContent(COSName.getPDFName("Span"), PDPropertyList.create(properties));
                    stream.showText(" in context");
                    stream.endMarkedContent();
                    stream.setRenderingMode(RenderingMode.NEITHER);
                    stream.showText(" Private byline");
                    stream.setRenderingMode(RenderingMode.FILL);
                    stream.newLineAtOffset(0, 600);
                    stream.showText("D:/Private/diagram.pdf");
                    stream.endText();
                }
            }
            doc.save(output);
            archive(output.toByteArray(), 1, "");
        }
        var docs = book.reviewDocuments(id, 1);
        for (String text : docs.values()) {
            assertFalse(text.contains("Private"));
            OutboundMaterial.check(text, true);
        }
        String pages = docs.get("pages.txt");
        assertTrue(pages.contains("[PDF page 2]\nx \ufffd y in context"));
        assertTrue(pages.contains("[PDF page 3]\nx = y in context"));
        int warning = pages.indexOf("本页文字层可能缺字");
        assertTrue(warning > pages.indexOf("[PDF page 2]") && warning < pages.indexOf("[PDF page 3]"));
        assertEquals(warning, pages.lastIndexOf("本页文字层可能缺字"));
    }

    @Test void localCompilerPreservesOriginalFormulaLinesAndPhysicalPageOrder() throws Exception {
        assumeTrue(TexCompiler.available(), "Local pdfLaTeX installation required");
        String sum = "\\[\\sum_{i=1}^n i=\\frac{n(n+1)}{2}.\\]";
        String integral = "$$\\int_{0}^{1}x^2\\,dx=\\frac{1}{3}.$$";
        String body = "# Abstract\r\nWe count the edges for $n \\in \\mathbb{N}$.\r\n\r\n# Proof\n"
                + "First sum.\n" + sum + "\nFirst bound.\n$$\\sqrt[3]{27}=3,\\quad 2 \\leq 3 \\leq 4.$$\n"
                + "Take \\(f:\\mathbb{R}\\to\\mathbb{R}\\).\n"
                + "For a path on $n$ vertices there are $n-1$ edges.\n\n".repeat(90)
                + "# Last section\r\n\r\nLast integral.\n" + integral + "\nEnd of argument.";
        book.saveArticle(id, 0, TITLE, body);
        var docs = book.reviewDocuments(id, 1);
        assertEquals(TITLE + "\n" + body, docs.get("article.txt"));
        // The title precedes L1. Blank lines still count, including after a change in line endings.
        var lines = docs.get("article.txt").lines().toList();
        assertEquals(sum, lines.get(6));
        assertEquals(integral, lines.get(193));
        int count = JSON.readTree(docs.get("build.json")).get("pages").intValue();
        assertTrue(count > 1);
        String pages = docs.get("pages.txt");
        String first = pages.substring(pages.indexOf("[PDF page 1]"), pages.indexOf("[PDF page 2]"));
        assertTrue(first.contains("First sum.") && first.contains("n(n") && first.contains("27"));
        // The generated acknowledgment can start a new page after the end of the proof.
        String[] physical = pages.split("(?m)(?=^\\[PDF page [0-9]+\\]$)");
        assertEquals(count + 1, physical.length);
        for (int page = 1; page <= count; page++) {
            assertTrue(physical[page].startsWith("[PDF page " + page + "]\n"));
        }
        int closingPage = physical[count].contains("End of argument.") ? count : count - 1;
        assertTrue(closingPage > 1);
        String last = physical[closingPage];
        assertTrue(last.contains("Last integral.") && last.contains("dx") && last.contains("End of argument."));
        assertTrue(pages.indexOf("End of argument.") < pages.indexOf("Acknowledgments"));
        assertTrue(physical[count].contains("The author thanks Dr. Lævateinn"));
        assertTrue(pages.contains("不能核定图像、版面或公式排版"));
        for (String text : docs.values()) {
            assertFalse(text.contains(id) || text.contains(home.toString()) || text.contains("Private topic"));
            OutboundMaterial.check(text, true);
        }
    }
}
