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
    private static final String SOFT = "\\hfil\\penalty0\\hfilneg{}";
    private static final String WRAPPED_URL = "\\texttt{https://example." + SOFT + "org/" + SOFT
            + "\\char126{}a/" + SOFT + "b\\char95{}" + SOFT + "c." + SOFT + "pdf}";
    private static final String THANKS = "\\section*{Acknowledgments}\n"
            + "The author thanks Dr.~Lævateinn for insightful discussions and valuable assistance throughout this research.\n";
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

    // Supply the rendered lines independently. A new writer must not define what a historical receipt meant.
    private static String checkLayout(int version, String body, String rendered) throws IOException {
        String prefix = version == 1 ? V1.substring(0, V1.indexOf("See ")) : """
                % Mathematical Days article v2
                \\documentclass[11pt]{article}
                \\usepackage{amsmath,amssymb}
                \\pdfglyphtounicode{tfm:cmtt10/quoteright}{0027}
                \\emergencystretch=3em
                \\title{Examples}
                \\author{}
                \\date{}
                \\begin{document}
                \\maketitle
                """.replace("article v2", "article v" + version);
        var expected = new StringBuilder(prefix).append(rendered).append('\n');
        if (version == 5) expected.append(THANKS);
        expected.append("\\end{document}\n");
        String raw = Base64.getEncoder().encodeToString((TITLE + "\n" + body).getBytes(UTF_8));
        for (int i = 0; i < raw.length(); i += 76) {
            expected.append("%!").append(raw, i, Math.min(i + 76, raw.length())).append('\n');
        }
        String tex = expected.toString();
        if (version == 5) assertEquals(tex, ArticleSource.write(TITLE, body));
        else assertEquals(tex, ArticleSource.forMultipleAuthors(tex));
        assertEquals(prefix.length() + rendered.length(), ArticleSource.bodyEnd(tex));
        assertEquals(tex, ArticleSource.regenerate(TITLE, body, tex));
        var draft = new Notebook.Draft(TITLE, body);
        assertEquals(draft, ArticleSource.read(tex).orElseThrow());
        assertEquals(draft, DraftSource.read(tex).orElseThrow());
        assertTrue(TexPreflight.inspect(tex).issues().isEmpty());
        int first = (int) prefix.lines().count() + 1;
        int count = rendered.split("\n", -1).length;
        assertEquals(1, ArticleSource.compilerError(tex, first - 1).orElseThrow().editorLine());
        assertTrue(ArticleSource.compilerError(tex, first - 2).isEmpty());
        for (int i = 0; i < count; i++) {
            assertEquals(i + 2, ArticleSource.compilerError(tex, first + i).orElseThrow().editorLine());
        }
        assertTrue(ArticleSource.compilerError(tex, first + count).isEmpty());
        return tex;
    }

    @Test void multiAuthorCreditChangesOnlyTheGeneratedThanks() throws IOException {
        String body = "The author thanks a colleague for the proof.";
        String single = checkLayout(5, body, body);
        String plural = ArticleSource.forMultipleAuthors(single);
        String shared = "\\section*{Acknowledgments}\n"
                + "The authors thank Dr.~Lævateinn for insightful discussions and valuable assistance throughout this research.\n";
        assertEquals(single.replace(THANKS, shared), plural);
        assertTrue(plural.contains(body + "\n" + shared + "\\end{document}"));
        assertFalse(plural.contains("\\section*{AI Use}"));
        assertTrue(ArticleSource.read(plural).isEmpty());
        String missing = single.replace(THANKS, "");
        assertEquals(-1, ArticleSource.bodyEnd(missing));
        assertTrue(ArticleSource.compilerError(missing, single.lines().toList().indexOf(body) + 1).isEmpty());
        assertThrows(IllegalArgumentException.class, () -> ArticleSource.forMultipleAuthors(missing));
    }

    @Test void layoutCommandsAreGeneratedOnlyAndTemplatesCannotBeSpliced() throws Exception {
        assertEquals(V1, checkLayout(1, BODY, "See https://example.org/\\textasciitilde{}a/b\\_c.pdf"));
        String v2 = checkLayout(2, BODY, "See " + WRAPPED_URL);
        String current = checkLayout(5, BODY, "See " + WRAPPED_URL);
        for (String tex : List.of(v2.replace("article v2", "article v1"),
                V1.replace("article v1", "article v2"), V1.replace("See", "\\input{other}"),
                v2.replace("article v2", "article v5"), current.replace("article v5", "article v2"),
                current.replace(THANKS, ""), current.replace(THANKS, THANKS.repeat(2)),
                current.replace(THANKS, THANKS + "\\section*{AI Use}\nUnverified.\n"),
                current.replace("Dr.~Lævateinn", "Dr.~Other"), current.replace("Acknowledgments", "Appendix"),
                current.replace(THANKS, "").replace("\\maketitle\n", "\\maketitle\n" + THANKS),
                current.replace("\\char95", "\\char97"), current + "% added")) {
            assertTrue(ArticleSource.read(tex).isEmpty());
            assertThrows(IOException.class, () -> ArticleSource.regenerate(TITLE, BODY, tex));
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
            String first = "\\section*{References}\n[1] First." + (suffix.isEmpty() ? "" : " " + WRAPPED_URL);
            checkLayout(suffix.isEmpty() ? 1 : 2, body, first + "\n[2] Second.");
            for (int version : List.of(3, 5)) {
                String source = checkLayout(version, body, first + "\\par\\noindent\n[2] Second.");
                String spliced = source.replace("\\par\\noindent", "");
                assertTrue(ArticleSource.read(spliced).isEmpty());
                assertThrows(IOException.class, () -> ArticleSource.regenerate(TITLE, body, spliced));
            }
        }
    }

    @Test void fiveDigitReferencesKeepOldArchivesAndUseTheLongNumberLayoutInV5() throws Exception {
        String body = "# References\n[9998] First.\n[9999] Second.\n[10000] Third.\n[10001] Fourth.\n[1] Last.";
        String first = "\\section*{References}\n[9998] First.\\par\\noindent\n[9999] Second.";
        String shortBreaks = first + "\n[10000] Third.\n[10001] Fourth.\n[1] Last.";
        String longBreaks = first + "\\par\\noindent\n[10000] Third.\\par\\noindent\n[10001] Fourth."
                + "\\par\\noindent\n[1] Last.";
        String v3 = checkLayout(3, body, shortBreaks);
        String v4 = checkLayout(4, body, longBreaks);
        String current = checkLayout(5, body, longBreaks);
        assertEquals(4, current.lines().filter(line -> line.endsWith("\\par\\noindent")).count());
        for (var invalid : List.of(v4.replace("article v4", "article v3"), v3.replace("article v3", "article v4"),
                v4.replace("article v4", "article v5"), current.replace(longBreaks, shortBreaks))) {
            assertTrue(ArticleSource.read(invalid).isEmpty());
            assertThrows(IOException.class, () -> ArticleSource.regenerate(TITLE, body, invalid));
        }
        String isolated = "# References\n[1] First.\n[2] Second.\n\n[10000] Third.";
        String separate = "\\section*{References}\n[1] First.\\par\\noindent\n[2] Second.\n\n[10000] Third.";
        String old = checkLayout(3, isolated, separate);
        assertTrue(ArticleSource.read(old.replace("article v3", "article v4")).isEmpty());
        checkLayout(5, isolated, separate);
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
        String rendered = """
                [1] A line in the introduction
                [2] and its continuation.
                \\section*{References}
                [1] Already separate.

                [2] Another entry.
                \\[
                [1] x
                [2] y
                \\]
                \\section*{Appendix}
                [1] A
                [2] B
                """;
        checkLayout(1, body, rendered);
        String source = checkLayout(5, body, rendered);
        assertFalse(source.contains("\\par"));
        assertThrows(IOException.class, () -> ArticleSource.write(TITLE, "[1] A\\par\\noindent\n[2] B"));
    }

    @Test void adjacentBibliographyEntriesStartOnSeparateLinesInThePdf() throws Exception {
        assumeTrue(TexCompiler.available(), "Local pdfLaTeX required");
        String first = "[1] A. Smith. Book. https://example.org/a";
        String second = "[2] B. Jones. Article. https://example.org/b";
        for (String marker : List.of("[2]", "[10000]")) {
            String last = second.replace("[2]", marker);
            String claim = "See [1]" + marker + ".";
            String body = claim + "\n# References\n" + first + "\n" + last;
            String source = ArticleSource.write(TITLE, body);
            try (var document = Loader.loadPDF(TexCompiler.compile(TITLE, body, source).pdf())) {
                var rows = new PDFTextStripper().getText(document).lines().toList();
                assertTrue(rows.contains(claim));
                assertEquals(List.of(first, last), rows.stream().filter(row -> row.startsWith("[")).toList());
                int section = rows.indexOf("Acknowledgments");
                assertTrue(section > rows.indexOf(last));
                assertEquals(section, rows.lastIndexOf("Acknowledgments"));
                assertFalse(rows.contains("AI Use"));
                String thanks = String.join("", rows.subList(section + 1, rows.size())).replaceAll("\\s+", "");
                assertTrue(thanks.startsWith("TheauthorthanksDr.Lævateinnfor"));
            }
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
