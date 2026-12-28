package com.xenoamess.cyan_potion.laevateinn.notebook;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.xenoamess.cyan_potion.laevateinn.reproduce.LocalReproduction;
import com.xenoamess.cyan_potion.laevateinn.texbuild.TexCompiler;
import com.xenoamess.cyan_potion.laevateinn.texcheck.TexPreflight;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.zip.ZipFile;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

final class ArticleLayoutTest {
    private static final String TITLE = "Examples";
    private static final String TUPLES =
            "(0,0,3),(0,1,2),(0,2,1),(0,3,0),(1,0,2),(1,1,1),(1,2,0),(2,0,1),(2,1,0),(3,0,0)";
    private static final String URL = "https://example.org/~a/b_c.pdf";
    private static final String BODY = "See " + URL;
    private static final String V1 = """
            % Mathematical Days article v1
            \\documentclass[11pt]{article}
            \\usepackage{amsmath,amssymb}
            \\title{Examples}
            \\author{}
            \\date{}
            \\begin{document}
            \\maketitle
            See https://example.org/\\textasciitilde{}a/b\\_c.pdf
            \\end{document}
            %!""" + Base64.getEncoder().encodeToString((TITLE + "\n" + BODY).getBytes(UTF_8)) + "\n";

    @Test void layoutCommandsAreGeneratedOnlyAndNeitherTemplateCanBeSpliced() throws Exception {
        var draft = new Notebook.Draft(TITLE, BODY);
        String current = ArticleSource.write(TITLE, BODY);
        assertNotEquals(V1, current);
        for (String tex : List.of(V1, current)) {
            assertEquals(draft, DraftSource.read(tex).orElseThrow());
            assertEquals(tex, ArticleSource.regenerate(TITLE, BODY, tex));
            assertTrue(TexPreflight.inspect(tex).issues().isEmpty());
        }
        for (String tex : List.of(current.replace("article v2", "article v1"),
                V1.replace("article v1", "article v2"), V1.replace("See", "\\input{other}"),
                current.replace("\\char95", "\\char97"), current + "% added")) {
            assertTrue(ArticleSource.read(tex).isEmpty());
            assertThrows(IOException.class, () -> TexCompiler.compile(TITLE, BODY, tex));
        }
        for (String command : List.of("\\char95", "\\hfil", "\\penalty0", "\\allowbreak",
                "\\pdfglyphtounicode{x}{0078}", "\\input{other}", "\\write18{foreign}")) {
            assertThrows(IOException.class, () -> ArticleSource.write(TITLE, URL + command));
            assertThrows(IOException.class, () -> ArticleSource.write(TITLE, "$x" + command + "$"));
        }
        String grouped = "\\text{(x),(y)}";
        String display = "(a),(b)";
        String tex = ArticleSource.write(TITLE, "$" + grouped + "$ and $$" + display + "$$");
        assertTrue(tex.contains("\\(" + grouped + "\\) and \\[" + display + "\\]"));
    }

    @Test void numberedReferencesPreserveEditorLinesAndReplayArchivedLayouts() throws Exception {
        for (String suffix : List.of("", " " + URL)) {
            String body = "# References\r\n[1] First." + suffix + "\r\n[2] Second.";
            String source = ArticleSource.write(TITLE, body);
            assertTrue(source.startsWith("% Mathematical Days article v3\n"));
            assertTrue(source.contains("\\par\\noindent\n[2] Second."));
            assertEquals(body, ArticleSource.read(source).orElseThrow().body());
            int line = source.lines().toList().indexOf("[2] Second.") + 1;
            assertEquals(4, ArticleSource.compilerError(source, line).orElseThrow().editorLine());
            assertTrue(TexPreflight.inspect(source).issues().isEmpty());

            String spliced = source.replace("\\par\\noindent", "");
            assertTrue(ArticleSource.read(spliced).isEmpty());
            String previous = suffix.isEmpty()
                    ? V1.substring(0, V1.indexOf("See ")) + spliced.substring(spliced.indexOf("\\section*"))
                    : spliced.replace("article v3", "article v2");
            assertEquals(body, ArticleSource.read(previous).orElseThrow().body());
            assertEquals(previous, ArticleSource.regenerate(TITLE, body, previous));
        }
    }

    @Test void ordinaryBreaksBlankLinesAndMathStayOutsideTheReferenceLayout() throws Exception {
        String body = """
                [1] A line in the introduction
                [2] and its continuation.
                # References
                [1] Already separate.

                [2] Another entry.
                $$
                [1] x
                [2] y
                $$
                # Appendix
                [1] A
                [2] B
                """;
        String source = ArticleSource.write(TITLE, body);
        assertTrue(source.startsWith("% Mathematical Days article v1\n"));
        assertFalse(source.contains("\\par"));
        assertThrows(IOException.class, () -> ArticleSource.write(TITLE, "[1] A\\par\\noindent\n[2] B"));
    }

    @Test void adjacentBibliographyEntriesStartOnSeparateLinesInThePdf() throws Exception {
        assumeTrue(TexCompiler.available(), "Local pdfLaTeX required");
        String first = "[1] A. Smith. Book. https://example.org/a";
        String second = "[2] B. Jones. Article. https://example.org/b";
        String body = "See [1][2].\n# References\n" + first + "\n" + second;
        String source = ArticleSource.write(TITLE, body);
        try (var document = Loader.loadPDF(TexCompiler.compile(TITLE, body, source).pdf())) {
            var rows = new PDFTextStripper().getText(document).lines().toList();
            assertTrue(rows.contains("See [1][2]."));
            assertEquals(List.of(first, second), rows.stream().filter(row -> row.startsWith("[")).toList());
        }
    }

    @Test void tuplesAndCopyableUrlsStayInsideTheTextColumn() throws Exception {
        assumeTrue(TexCompiler.available(), "Local pdfLaTeX required");
        String path = "https://www.example.org/~reader/group/subgroup/something-very-long-reference.pdf";
        String file = "https://assets.example.org/11111111/53337/excerpt/1111111111111_excerpt.pdf";
        String query = "https://example.org/~a_b?file=part_4%20time&mark='4'#figure";
        String longPath = "https://example.org/" + "abc".repeat(60) + "/path";
        String body = """
                # Example
                All ten are listed in this sentence: $%s$.

                The shorter list of triples also starts here: \\((0,0,2),(0,1,1),(0,2,0),(1,0,1),(1,1,0),(2,0,0)\\).

                # References
                [1] B. Example, A test in parsing and reading (2025). %s

                [2] J. Doe. %s

                [3] Example. %s.

                %s
                """.formatted(TUPLES, path, file, query.replace("_", "\\_").replace("&", "\\&"), longPath);
        String source = ArticleSource.write(TITLE, body);
        assertEquals(body, ArticleSource.read(source).orElseThrow().body());
        var built = TexCompiler.compile(TITLE, body, source);
        try (var document = Loader.loadPDF(built.pdf())) {
            assertEquals(1, document.getNumberOfPages());
            var page = document.getPage(0);
            assertTrue(page.getAnnotations().isEmpty());
            var reader = new PDFTextStripper() {
                float left = Float.MAX_VALUE;
                float right = Float.MIN_VALUE;
                @Override protected void processTextPosition(TextPosition position) {
                    left = Math.min(left, position.getXDirAdj());
                    right = Math.max(right, position.getXDirAdj() + position.getWidthDirAdj());
                    super.processTextPosition(position);
                }
            };
            String copied = reader.getText(document).replace("\r", "").replace("\n", "");
            // article at 11pt has a 360 TeX point column, i.e. about 358.66 PDF points.
            assertTrue(reader.left > 0 && reader.right < page.getCropBox().getWidth());
            assertTrue(reader.right - reader.left <= 359.5f, () -> reader.left + " to " + reader.right);
            assertTrue(copied.replace(" ", "").contains(TUPLES));
            for (String url : List.of(path, file, query, longPath)) assertTrue(copied.contains(url), url);
        }
    }

    @Test void archivedV1ReceiptAndAnonymousPackageReplayTheOriginalBytes(@TempDir Path temp) throws Exception {
        assumeTrue(TexCompiler.available(), "Local pdfLaTeX required");
        var home = Path.of(".");
        var book = new Notebook(home, temp.resolve("profile"), temp.resolve("collection"));
        String id = book.start(book.topics().add("Paths", "How many paths?").id(), "stable").id();
        var original = TexCompiler.compile(TITLE, BODY, V1);
        var record = ArticleBuild.checked(id, 1, V1, original.pdf(), original.log());
        book.store().saveDraft(id, 0, V1, original.pdf(), new JsonMapper().writeValueAsBytes(record));
        assertTrue(book.articleBuildVerified(id, 1));
        var approved = LocalReproduction.preview(book, id, 1, home);
        assertTrue(approved.compiled());
        assertEquals(record.sourceSha256(), approved.sourceSha256());
        var target = temp.resolve("original.zip");
        LocalReproduction.export(book, id, home, approved, target);
        try (var zip = new ZipFile(target.toFile(), UTF_8)) {
            assertArrayEquals(V1.getBytes(UTF_8), zip.getInputStream(zip.getEntry("paper/main.tex")).readAllBytes());
        }
        assertTrue(LocalReproduction.verify(home, target, LocalReproduction.archiveDigest(target)).contains("渲染一致"));
    }
}
