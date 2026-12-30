package com.xenoamess.cyan_potion.laevateinn.texbuild;

import com.xenoamess.cyan_potion.laevateinn.notebook.ArticleSource;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.texcheck.TexPreflight;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class TexFormulaVocabularyTest {
    private static final String TITLE = "Maps and relations";
    private static final String BODY = """
            # Notation
            \\[f\\colon A\\to B,\\qquad a\\longmapsto f(a)\\]
            \\[A\\longleftrightarrow B,\\qquad B\\hookleftarrow A,\\qquad x\\gets y\\]
            \\[A\\xrightarrow[i]{f}B\\xleftarrow{g}C\\]
            \\[A\\uplus B,\\qquad \\biguplus_{i=1}^n A_i\\]
            \\[\\bigvee_i p_i,\\qquad \\bigwedge_i p_i,\\qquad a\\odot b,\\qquad a\\ominus b\\]
            \\[A\\twoheadrightarrow B,\\qquad x\\rightsquigarrow y\\]
            \\[x\\triangleq y,\\qquad x\\nleq y,\\qquad x\\ngeq y\\]
            """;

    @Test void formulasSurviveTheArticleTemplateAndReopenVerbatim() throws IOException {
        var source = ArticleSource.write(TITLE, BODY);
        for (String formula : BODY.lines().skip(1).toList()) assertTrue(source.contains(formula), formula);
        var report = TexPreflight.inspect(source);
        assertTrue(report.issues().isEmpty(), report::summary);
        assertEquals(new Notebook.Draft(TITLE, BODY), ArticleSource.read(source).orElseThrow());
    }

    @Test void arrowLabelsStillRejectFileCommandsMacrosAndEnvironments() {
        for (String formula : List.of("A\\xrightarrow{\\input{other}}B", "A\\xleftarrow[\\write18{test}]{f}B",
                "A\\xrightarrow{\\def\\f{x}}B", "A\\xleftarrow{\\begin{matrix}x\\end{matrix}}B")) {
            assertThrows(ArticleSource.LineError.class, () -> ArticleSource.write(TITLE, "$" + formula + "$"), formula);
        }
    }

    @Test void installedPdfLatexTypesetsTheUnmodifiedArticle() throws Exception {
        assumeTrue(TexCompiler.available(), "Requires locally provisioned pdfLaTeX");
        var result = TexCompiler.compile(TITLE, BODY, ArticleSource.write(TITLE, BODY));
        assertTrue(result.log().contains("shellEscape=disabled"));
        try (var pdf = Loader.loadPDF(result.pdf())) {
            assertEquals(1, pdf.getNumberOfPages());
            assertTrue(new PDFTextStripper().getText(pdf).contains(TITLE));
        }
    }
}
