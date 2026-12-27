package com.xenoamess.cyan_potion.laevateinn.notebook;

import com.xenoamess.cyan_potion.laevateinn.texbuild.TexCompiler;
import com.xenoamess.cyan_potion.laevateinn.texcheck.TexPreflight;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class ManuscriptFidelityTest {
    @Test void explicitAbstractCanStartWithMathematicalProse() {
        String text = "Proof techniques for paths are compared.";
        for (String body : List.of("Abstract: " + text + "\r\nProof. Private.",
                "\\begin{abstract}" + text + "\\end{abstract}\nPrivate.",
                "**Abstract:** " + text + "\n1. Introduction\nPrivate.")) {
            assertEquals(text, DraftSource.abstractText(body));
        }
        assertEquals("We compare 2 methods.", DraftSource.abstractText(
                "# Abstract\nWe compare\n2 methods.\n2 Results\nPrivate."));
        assertEquals("We count.", DraftSource.abstractText("Abstract: We count.\n1. introduction\nPrivate."));
        assertEquals("", DraftSource.abstractText("# Abstract\nProof\nPrivate."));
        assertEquals("", DraftSource.abstractText("Abstract: Keywords: graphs"));
    }

    @Test void compiledFormulaPreservesLiteralCurrencyAndTheLastLine() throws Exception {
        assumeTrue(TexCompiler.available(), "Local pdfLaTeX required");
        String title = "Costs";
        String body = "Let $x=\\text{\\$5}$.\n$$y=\\text{\\$10}$$\nEnd of proof.";
        var result = TexCompiler.compile(title, body, ArticleSource.write(title, body));
        try (var document = Loader.loadPDF(result.pdf())) {
            String text = new PDFTextStripper().getText(document);
            assertTrue(text.contains("$5") && text.contains("$10") && text.contains("End of proof."));
        }
    }

    @Test void escapedDollarsInsideAnExpressionCannotEndItOrDropFollowingProse() throws IOException {
        String inline = "x=\\text{\\$5}";
        String display = "y=\\text{\\$10}";
        var draft = new Notebook.Draft("Costs", "Let $" + inline + "$.\r\n$$" + display + "$$\nEnd of proof.");
        String source = ArticleSource.write(draft.title(), draft.body());
        assertTrue(source.contains("Let \\(" + inline + "\\).\n\\[" + display + "\\]\nEnd of proof."));
        assertTrue(TexPreflight.inspect(source).issues().isEmpty());
        assertEquals(draft, ArticleSource.read(source).orElseThrow());
        assertEquals(draft, DraftSource.read(DraftSource.write(draft)).orElseThrow());
        for (String bad : List.of("$x=\\$", "$$x=\\$$", "$\\text{\\$5}\\input{private}$")) {
            assertThrows(IOException.class, () -> ArticleSource.write("Costs", bad));
        }
    }
}
