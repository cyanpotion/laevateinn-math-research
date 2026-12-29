package com.xenoamess.cyan_potion.laevateinn.sources;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SourceSignedNumberTest {
    private static void page(PDDocument pdf, String text) throws IOException {
        var page = new PDPage();
        pdf.addPage(page);
        try (var stream = new PDPageContentStream(pdf, page)) {
            var normal = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
            stream.beginText();
            stream.newLineAtOffset(60, 740);
            stream.setFont(normal, 12);
            int minus = text.indexOf('−');
            if (minus >= 0) {
                stream.showText(text.substring(0, minus));
                stream.setFont(new PDType1Font(Standard14Fonts.FontName.SYMBOL), 12);
                stream.showText("−");
                stream.setFont(normal, 12);
            }
            stream.showText(text.substring(minus + 1));
            stream.endText();
        }
    }

    @Test void omittingTheSignCannotMatchTheWrongPageOrTriggerSpacingAdvice() throws IOException {
        try (var pdf = new PDDocument()) {
            page(pdf, "−16.5 = x");
            page(pdf, "16.5 = x");
            page(pdf, "- 16.5 = x");
            var pages = new SourcePages.Ranges();
            pages.add(1, 3);
            String quote = "16.5 = x";
            assertEquals(1, SourcePages.inspect(pdf, 3, pages, "−16.5 = x", 0).matchedPage());
            assertEquals(2, SourcePages.inspect(pdf, 3, pages, quote, 0).matchedPage());
            assertEquals(3, SourcePages.inspect(pdf, 3, pages, "- 16.5 = x", 0).matchedPage());
            for (int page : List.of(1, 3)) {
                var result = SourcePages.inspect(pdf, 3, pages, quote, page, quote);
                assertEquals(0, result.matchedPage());
                assertTrue(result.clipped());
                assertFalse(SourcePages.inspect(pdf, 3, pages, quote, page).clipped());
                assertTrue(SourcePages.inspect(pdf, 3, pages, "16.5=x", page, "16.5=x").spaces().isEmpty());
            }
            for (String changed : List.of("-16.5 = x", "−16.6 = x", "−1G.5 = x"))
                assertEquals(0, SourcePages.inspect(pdf, 3, pages, changed, 1).matchedPage());
            assertEquals(List.of(5, 6), SourcePages.inspect(pdf, 3, pages, "−16.5=x", 1, "−16.5=x").spaces());
        }
    }

    @Test void decimalCommaNeedsBothSidesAndTheSecondOverlappingMatchStillCounts() throws IOException {
        try (var pdf = new PDDocument()) {
            page(pdf, "x = −16,5 = y");
            page(pdf, "-1 = 1 = 1");
            var pages = new SourcePages.Ranges();
            pages.add(1, 2);
            for (String part : List.of("x = −16", "x = −16,", "5 = y", ",5 = y")) {
                var result = SourcePages.inspect(pdf, 2, pages, part, 1, part);
                assertEquals(0, result.matchedPage(), part);
                assertTrue(result.clipped(), part);
            }
            assertEquals(1, SourcePages.inspect(pdf, 2, pages, "x = −16,5", 1).matchedPage());
            assertEquals(2, SourcePages.inspect(pdf, 2, pages, "1 = 1", 2).matchedPage());
        }
    }
}
