package com.xenoamess.cyan_potion.laevateinn.sources;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.util.Matrix;
import org.junit.jupiter.api.Test;

import java.io.IOException;

import static org.junit.jupiter.api.Assertions.*;

class SourceRotatedTextTest {
    @Test void marginStampAndBodyKeepSeparateReadingOrdersOnOnePage() throws IOException {
        try (var pdf = new PDDocument()) {
            var page = new PDPage();
            pdf.addPage(page);
            try (var stream = new PDPageContentStream(pdf, page)) {
                var font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
                stream.beginText();
                stream.setFont(font, 12);
                // The bottom of the left column precedes the top of the right column.
                stream.newLineAtOffset(75, 90);
                stream.showText("The arXiv copy");
                stream.setTextMatrix(Matrix.getTranslateInstance(330, 710));
                stream.showText("contains proofs.");
                stream.setFont(font, 18);
                stream.setTextMatrix(Matrix.getRotateInstance(Math.PI / 2, 25, 200));
                stream.showText("arXiv:2311.04578v1  [cs.IT]  8 Nov 2023");
                stream.endText();
            }
            assertAll(
                    () -> check(pdf, "arXiv:2311.04578v1 [cs.IT] 8 Nov 2023", true),
                    () -> check(pdf, "The arXiv copy contains proofs.", true),
                    () -> check(pdf, "arXiv", true),
                    () -> check(pdf, "proofs. arXiv:2311.04578v1", false),
                    () -> check(pdf, "8 Nov 2023 The", false));
        }
    }

    private static void check(PDDocument pdf, String text, boolean found) throws IOException {
        var pages = new SourcePages.Ranges();
        pages.add(1, 1);
        var search = SourcePages.inspect(pdf, 1, pages, text, 0);
        String location = SourcePages.locate(pdf, 1, 1, 1, SourcePages.fold(text));
        assertAll(text,
                () -> assertTrue(search.searchable()),
                () -> assertEquals(found ? 1 : 0, search.matchedPage()),
                () -> assertTrue(location.startsWith(found ? "文字匹配 PDF 第 1 页。" : "在可读取的文字中没有匹配。"), location));
    }
}
