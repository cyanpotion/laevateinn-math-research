package com.xenoamess.cyan_potion.laevateinn.sources;

import com.xenoamess.cyan_potion.laevateinn.texbuild.TexCompiler;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.multipdf.PDFMergerUtility;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class SourceMathFontTest {
    @Test void superscriptDigitsRemainPartOfTheQuotedExpression() throws Exception {
        try (var pdf = new PDDocument()) {
            var page = new PDPage();
            pdf.addPage(page);
            try (var out = new PDPageContentStream(pdf, page)) {
                out.beginText();
                out.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                out.newLineAtOffset(72, 720);
                out.showText("Use a+x²³. Next b+x²y.");
                out.endText();
            }
            var pages = new SourcePages.Ranges();
            pages.add(1, 1);
            for (String clipped : new String[]{"a+x", "a+x²", "³. Next", "b+x²", "y."}) {
                var result = SourcePages.inspect(pdf, 1, pages, clipped, 1, clipped);
                assertEquals(0, result.matchedPage(), clipped);
                assertTrue(result.clipped(), clipped);
                var local = SourcePages.inspect(pdf, 1, pages, clipped, 1);
                assertEquals(0, local.matchedPage(), clipped);
                assertFalse(local.clipped(), clipped);
            }
            assertEquals(1, SourcePages.inspect(pdf, 1, pages, "a+x²³", 1).matchedPage());
            assertEquals(1, SourcePages.inspect(pdf, 1, pages, "b+x²y", 1).matchedPage());
        }
    }

    // Fixed test input only. Use the installed compiler's isolated, offline build and cleanup.
    private static byte[] sample(int unicode, String body) throws Exception {
        assumeTrue(TexCompiler.available(), "Requires locally provisioned pdfLaTeX");
        var compile = TexCompiler.class.getDeclaredMethod("compileValidated", String.class);
        assertTrue(compile.trySetAccessible());
        var result = (TexCompiler.Result) compile.invoke(null, """
                \\documentclass{article}
                \\usepackage{amssymb}
                \\begin{document}
                \\pdfgentounicode=%d
                \\pagestyle{empty}
                %s
                \\end{document}
                """.formatted(unicode, body));
        return result.pdf();
    }

    @Test void slantedRelationsAndOrdinaryCharactersStayOnTheirOwnPages() throws Exception {
        try (var pdf = Loader.loadPDF(sample(0, """
                Relations $x \\leqslant y \\geqslant z$.
                \\newpage
                Numbers $6 > 4$.
                """))) {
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

    @Test void adjacentLigaturesKeepTheCorrectRelationAcrossIndependentFontSubsets() throws Exception {
        try (var pdf = new PDDocument()) {
            var merger = new PDFMergerUtility();
            var subsets = new HashSet<String>();
            var samples = List.of("office$\\leqslant$y.", "$\\geqslant$affix.",
                    "office$\\leqslant$y. $\\geqslant$affix.\\newpage office$6$y. $>$affix.");
            for (int i = 0; i < samples.size(); i++) {
                boolean mapped = i == 2;
                try (var source = Loader.loadPDF(sample(mapped ? 1 : 0, samples.get(i)))) {
                    var resources = source.getPage(0).getResources();
                    for (var key : resources.getFontNames()) {
                        var font = resources.getFont(key);
                        if (!font.getName().endsWith("MSAM10")) continue;
                        assertTrue(font.isEmbedded());
                        assertEquals(mapped, font.getCOSObject().containsKey("ToUnicode"));
                        subsets.add(font.getName());
                    }
                    merger.appendDocument(pdf, source);
                }
            }
            assertEquals(3, subsets.size());
            var pages = new SourcePages.Ranges();
            pages.add(1, 4);
            assertEquals(1, SourcePages.inspect(pdf, 4, pages, "office⩽y", 1).matchedPage());
            assertEquals(2, SourcePages.inspect(pdf, 4, pages, "⩾affix", 2).matchedPage());
            for (String text : List.of("office⩽y", "⩾affix")) {
                assertEquals(3, SourcePages.inspect(pdf, 4, pages, text, 3).matchedPage());
                assertEquals(-1, SourcePages.inspect(pdf, 4, pages, text, 0).matchedPage());
            }
            for (String text : List.of("office6y", ">affix")) {
                assertEquals(4, SourcePages.inspect(pdf, 4, pages, text, 0).matchedPage());
                assertTrue(SourcePages.locate(pdf, 4, 1, 4, text).startsWith("文字匹配 PDF 第 4 页。"), text);
            }
        }
    }

    @Test void anExtraUnicodeSpaceBeforeThePeriodOnlyGivesPublicResubmissionAdvice() throws Exception {
        try (var pdf = Loader.loadPDF(sample(0, "C2. Given $y_n = x_n$."))) {
            var pages = new SourcePages.Ranges();
            pages.add(1, 1);
            String formula = "Given yn = xn";
            for (String gap : List.of("\u00a0", "\u2007", "\u2009", "\u202f", "\u3000")) {
                String quote = formula + gap + ".";
                var normalized = SourcePages.normalize(quote);
                var check = SourcePages.inspect(pdf, 1, pages, normalized, 1, quote);
                assertEquals(0, check.matchedPage());
                assertEquals(List.of(-13), check.spaces());
                var manual = SourcePages.inspect(pdf, 1, pages, normalized, 1);
                assertEquals(0, manual.matchedPage());
                assertTrue(manual.spaces().isEmpty());
            }
            for (String gap : List.of("\u200b", "\u2060", "\u00a0\u2009")) {
                String quote = formula + gap + ".";
                var check = SourcePages.inspect(pdf, 1, pages, SourcePages.normalize(quote), 1, quote);
                assertEquals(0, check.matchedPage());
                assertTrue(check.spaces().isEmpty());
            }
            assertEquals(1, SourcePages.inspect(pdf, 1, pages, formula + ".", 1).matchedPage());
        }
    }
}
