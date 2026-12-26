package com.xenoamess.cyan_potion.laevateinn.notebook;

import com.xenoamess.cyan_potion.laevateinn.texcheck.TexPreflight;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ArticleSourceTest {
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

    @Test void malformedInputAndExecutableTeXCannotBecomeArticleSource() {
        for (String body : List.of("", "\\input{private}", "\\end{document}", "x\u202ey", "x\uD801",
                "$\\write18{private}$", "$\\csname private\\endcsname$", "$\\def\\a{b}$",
                "$\\input{private}$", "$\\special{private}$", "$^^5cinput{private}$",
                "$\\frac{1}{2$", "$x}$", "$x%$", "$x#", "$x\nx$", "\\[x", "# $$x$$",
                "$" + "{".repeat(70) + "x" + "}".repeat(70) + "$")) {
            var failure = assertThrows(IOException.class, () -> ArticleSource.write("Title", body));
            assertFalse(failure.getMessage().contains("private"));
        }
        assertThrows(IOException.class, () -> ArticleSource.write("A\nB", "Text."));
        assertThrows(IOException.class, () -> ArticleSource.write("A", "X".repeat(1_000_001)));
    }
}
