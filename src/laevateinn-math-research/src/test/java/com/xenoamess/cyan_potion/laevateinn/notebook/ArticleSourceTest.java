package com.xenoamess.cyan_potion.laevateinn.notebook;

import com.xenoamess.cyan_potion.laevateinn.texcheck.TexPreflight;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.Base64;
import java.util.List;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class ArticleSourceTest {
    @Test void formulaDiagnosticsReferToOriginalLinesAndCarryNoSource() {
        var title = assertThrows(ArticleSource.LineError.class, () -> ArticleSource.write("Private $x", "Text"));
        assertEquals(1, title.editorLine());
        for (String broken : List.of("private $x", "private \\alpha", "private $x}$", "private $\\bad$",
                "private $\\frac{1$")) {
            var body = assertThrows(ArticleSource.LineError.class,
                    () -> ArticleSource.write("Title", "# Proof\r\n\r" + broken));
            assertEquals(4, body.editorLine());
            assertFalse(body.toString().contains("private"));
        }
        var multiline = assertThrows(ArticleSource.LineError.class,
                () -> ArticleSource.write("Title", "Display:\n\\[\n\\bad\n\\]"));
        assertEquals(4, multiline.editorLine());
        assertEquals(1, multiline.column());
        assertEquals(9, title.column());
        var embedded = assertThrows(ArticleSource.LineError.class, () ->
                ArticleSource.write("Title", "Before\r\n\r\n𝑛 is $n+\\privateMacro$."));
        assertEquals(4, embedded.editorLine());
        assertEquals(9, embedded.column());
        assertFalse(embedded.toString().contains("privateMacro"));
    }

    @Test void compilerLinesSkipTheTemplateAcknowledgmentsAndEncodedTrailer() throws IOException {
        for (String middle : List.of("", "See https://example.org/long_path.")) {
            String source = ArticleSource.write("Title", "# Proof\r\n" + middle + "\rLast line.");
            var lines = source.lines().toList();
            int last = lines.indexOf("Last line.") + 1;
            assertTrue(last > 0);
            assertEquals("\\section*{Acknowledgments}", lines.get(last));
            assertTrue(lines.get(last + 1).startsWith("The author thanks Dr.~Lævateinn for "));
            assertEquals("\\end{document}", lines.get(last + 2));
            assertFalse(lines.contains("\\section*{AI Use}"));
            assertEquals(2, ArticleSource.compilerError(source, last - 2).orElseThrow().editorLine());
            assertEquals(3, ArticleSource.compilerError(source, last - 1).orElseThrow().editorLine());
            assertEquals(4, ArticleSource.compilerError(source, last).orElseThrow().editorLine());
            assertEquals(1, ArticleSource.compilerError(source, lines.indexOf("\\maketitle") + 1)
                    .orElseThrow().editorLine());
            for (int outside = last + 1; outside <= lines.size() + 1; outside++) {
                assertTrue(ArticleSource.compilerError(source, outside).isEmpty(), "TeX " + outside);
            }
            for (int outside : List.of(0, 2, Integer.MAX_VALUE)) {
                assertTrue(ArticleSource.compilerError(source, outside).isEmpty());
            }
            assertTrue(ArticleSource.compilerError(source.replace("\\author{}", "\\author{Test}"), last).isEmpty());
        }
    }

    @Test void anAuthorsOwnAcknowledgmentsRemainPartOfTheDraftAndLineMap() throws IOException {
        String body = "# Acknowledgments\r\nThanks to my colleagues.";
        String tex = ArticleSource.write("Title", body);
        var lines = tex.lines().toList();
        String section = "\\section*{Acknowledgments}";
        int own = lines.indexOf(section) + 1;
        int fixed = lines.lastIndexOf(section) + 1;
        assertEquals(2, lines.stream().filter(section::equals).count());
        assertEquals(own + 2, fixed);
        assertEquals(2, ArticleSource.compilerError(tex, own).orElseThrow().editorLine());
        assertEquals(3, ArticleSource.compilerError(tex, own + 1).orElseThrow().editorLine());
        assertTrue(ArticleSource.compilerError(tex, fixed).isEmpty());
        assertEquals(body, DraftSource.read(tex).orElseThrow().body());
    }

    @Test void noteRoundTripsWithHeadingsUnicodeAndBothMathStyles() throws IOException {
        var draft = new Notebook.Draft("Bounds for $x_n$ & $y_n$",
                "Abstract: We bound α by 50%.\r\n\r\n# Proof for \\(n\\)\n"
                        + "## The finite case\nLet $x \\in \\mathbb{R}$ and $y ≤ x$.\n"
                        + "$$\n\\sum_{k=1}^n k = \\frac{n(n+1)}{2}.\n$$\r"
                        + "### Conclusion\n\\[\\left(0,1\\right] \\subseteq ℝ.\\]\n"
                        + "Literal #1 and ~, ^^, _, {}, \\$.\n");
        String tex = ArticleSource.write(draft.title(), draft.body());
        assertTrue(tex.contains("\\section*{Proof for \\(n\\)}"));
        assertTrue(tex.contains("\\subsection*{The finite case}"));
        assertTrue(tex.contains("\\subsubsection*{Conclusion}"));
        assertTrue(tex.contains("\\frac{n(n+1)}{2}"));
        assertTrue(tex.contains("50\\%"));
        assertFalse(tex.contains("^^"));
        var preflight = TexPreflight.inspect(tex);
        assertTrue(preflight.issues().isEmpty(), preflight::summary);
        assertEquals(draft, ArticleSource.read(tex).orElseThrow());
        assertEquals(draft, DraftSource.read(tex).orElseThrow());
        assertTrue(ArticleSource.read(tex.replace("We bound", "We hide")).isEmpty());
        assertTrue(ArticleSource.read(tex + "\n%!AAAA").isEmpty());
        assertTrue(ArticleSource.read(tex.substring(0, tex.indexOf("%!"))).isEmpty());
        String manual = DraftSource.write(draft);
        assertTrue(ArticleSource.read(manual).isEmpty());
        assertEquals(draft, DraftSource.read(manual).orElseThrow());
    }

    @Test void longTitlesBodiesAndGeneratedSourcesRemainEditableToTheLastLine() throws IOException {
        String title = "A result about ".repeat(300) + "sequences";
        String body = "A complete proof.\r\n".repeat(100_000) + "The last claim is $x = 1$.";
        String source = ArticleSource.write(title, body);
        assertTrue(source.length() > 4 * 1024 * 1024);
        assertEquals(new Notebook.Draft(title, body), ArticleSource.read(source).orElseThrow());
        assertTrue(ArticleSource.read(source.replace("last claim", "lost claim")).isEmpty());
        var failure = assertThrows(ArticleSource.LineError.class,
                () -> ArticleSource.write(title, body + "\n$\\input{private}$"));
        assertEquals(100_003, failure.editorLine());
    }

    @Test void archivedTrailerKeepsTheOriginalBytesAtLineAndEncoderBoundaries() throws IOException {
        String prefix = """
                % Mathematical Days article v1
                \\documentclass[11pt]{article}
                \\usepackage{amsmath,amssymb}
                \\title{Title}
                \\author{}
                \\date{}
                \\begin{document}
                \\maketitle
                """;
        for (int bytes : List.of(55, 56, 57, 58, 59, 114, 115, 8191, 8192, 8193)) {
            String body = "x".repeat(bytes - "Title\n".length());
            String raw = Base64.getEncoder().encodeToString(("Title\n" + body).getBytes(UTF_8));
            var archived = new StringBuilder(prefix).append(body).append("\n\\end{document}\n");
            for (int i = 0; i < raw.length(); i += 76) {
                archived.append("%!").append(raw, i, Math.min(i + 76, raw.length())).append('\n');
            }
            assertEquals(archived.toString(), ArticleSource.regenerate("Title", body, archived.toString()));
            assertEquals(new Notebook.Draft("Title", body), ArticleSource.read(archived.toString()).orElseThrow());
            String current = ArticleSource.write("Title", body);
            assertTrue(current.startsWith("% Mathematical Days article v5\n"));
            assertEquals(archived.substring(archived.indexOf("%!")), current.substring(current.indexOf("%!")));
            assertEquals(new Notebook.Draft("Title", body), ArticleSource.read(current).orElseThrow());
        }
    }

    @Test void deeplyNestedFormulasStillCheckBalanceAndCommandSafety() throws IOException {
        String open = "$" + "{".repeat(10_000);
        String close = "}".repeat(10_000) + "$";
        String body = open + "\\frac{1}{2}" + close;
        String source = ArticleSource.write("Title", body);
        assertEquals(body, ArticleSource.read(source).orElseThrow().body());
        for (var invalid : List.of(open + "x" + close.substring(1), open + "x}" + close,
                open + "\\input{private}" + close, open + "x^^y" + close)) {
            assertThrows(ArticleSource.LineError.class, () -> ArticleSource.write("Title", invalid));
        }
    }

    @Test void malformedInputAndExecutableTeXCannotBecomeArticleSource() {
        for (String body : List.of("", "\\input{private}", "\\end{document}", "x\u202ey", "x\uD801",
                "$\\write18{private}$", "$\\csname private\\endcsname$", "$\\def\\a{b}$",
                "$\\input{private}$", "$\\special{private}$", "$^^5cinput{private}$",
                "$\\frac{1}{2$", "$x}$", "$x%$", "$x#", "$x\nx$", "\\[x", "# $$x$$")) {
            var failure = assertThrows(IOException.class, () -> ArticleSource.write("Title", body));
            assertFalse(failure.getMessage().contains("private"));
        }
        for (String title : List.of("", " ", "A\nB", "A\rB", "A\u2028B", "A\uD801")) {
            assertThrows(IOException.class, () -> ArticleSource.write(title, "Text."));
        }
    }
}
