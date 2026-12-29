package com.xenoamess.cyan_potion.laevateinn.sources;

import com.xenoamess.cyan_potion.laevateinn.texbuild.TexCompiler;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class SourceMathFontTest {
    // Fixed test input only. Use the installed compiler's isolated, offline build and cleanup.
    private static byte[] sample() throws Exception {
        assumeTrue(TexCompiler.available(), "Requires locally provisioned pdfLaTeX");
        var compile = TexCompiler.class.getDeclaredMethod("compileValidated", String.class);
        assertTrue(compile.trySetAccessible());
        var result = (TexCompiler.Result) compile.invoke(null, """
                \\documentclass{article}
                \\usepackage{amssymb}
                \\begin{document}
                \\pdfgentounicode=0
                \\pagestyle{empty}
                Relations $x \\leqslant y \\geqslant z$.
                \\newpage
                Numbers $6 > 4$.
                \\end{document}
                """);
        return result.pdf();
    }

    @Test void slantedRelationsAndOrdinaryCharactersStayOnTheirOwnPages() throws Exception {
        try (var pdf = Loader.loadPDF(sample())) {
            assertEquals(2, pdf.getNumberOfPages());
            var resources = pdf.getPage(0).getResources();
            boolean found = false;
            for (var key : resources.getFontNames()) {
                if (!(resources.getFont(key) instanceof PDType1Font font) || !font.getName().endsWith("MSAM10")) continue;
                assertTrue(font.isEmbedded());
                assertFalse(font.getCOSObject().containsKey("ToUnicode"));
                assertEquals("lessorequalslant", font.getType1Font().getEncoding().getName(0x36));
                assertEquals("greaterorequalslant", font.getType1Font().getEncoding().getName(0x3e));
                found = true;
            }
            assertTrue(found);
            var pages = new SourcePages.Ranges();
            pages.add(1, 2);
            String raw = SourcePages.normalize(new PDFTextStripper().getText(pdf));
            assertEquals(1, SourcePages.inspect(pdf, 2, pages, "x ⩽ y ⩾ z", 0).matchedPage(), raw);
            assertEquals(0, SourcePages.inspect(pdf, 2, pages, "x 6 y > z", 0).matchedPage(), raw);
            assertEquals(2, SourcePages.inspect(pdf, 2, pages, "6 > 4", 0).matchedPage(), raw);
            assertEquals(0, SourcePages.inspect(pdf, 2, pages, "⩽ ⩾ 4", 0).matchedPage(), raw);
            for (String symbol : new String[]{"⩽", "⩾"})
                assertTrue(SourcePages.locate(pdf, 2, 1, 2, symbol).startsWith("文字匹配 PDF 第 1 页。"), symbol);
            for (String symbol : new String[]{"6", ">"})
                assertTrue(SourcePages.locate(pdf, 2, 1, 2, symbol).startsWith("文字匹配 PDF 第 2 页。"), symbol);
        }
    }
}
