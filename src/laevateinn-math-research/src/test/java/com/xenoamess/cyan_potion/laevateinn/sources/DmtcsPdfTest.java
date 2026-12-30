package com.xenoamess.cyan_potion.laevateinn.sources;

import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.documentinterchange.markedcontent.PDPropertyList;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState;
import org.apache.pdfbox.pdmodel.graphics.state.RenderingMode;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

final class DmtcsPdfTest {
    private static final String TITLE = "Counting words: inclusion-exclusion";
    private static final String BODY = "Every tree has a unique path between any two distinct vertices.";

    @FunctionalInterface
    private interface Page {
        void draw(PDPageContentStream content) throws IOException;
    }

    private static byte[] pdf(Page... pages) throws IOException {
        try (var document = new PDDocument()) {
            // The PDF property is no substitute for a visible heading.
            document.getDocumentInformation().setTitle(TITLE);
            for (var draw : pages) {
                var page = new PDPage();
                document.addPage(page);
                try (var out = new PDPageContentStream(document, page)) {
                    draw.draw(out);
                }
            }
            var bytes = new ByteArrayOutputStream();
            document.save(bytes);
            return bytes.toByteArray();
        }
    }

    private static void line(PDPageContentStream out, int y, int size, String text) throws IOException {
        out.beginText();
        out.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), size);
        out.newLineAtOffset(55, y);
        out.showText(text);
        out.endText();
    }

    /** Single-page synthetic article, also used by the source-desk test. */
    static byte[] article(String title) throws IOException {
        return pdf(out -> {
            line(out, 740, 9, "DMTCS Proceedings");
            var font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
            int y = 670;
            for (var part : title.split("\n")) {
                String heading = "";
                for (var word : part.split(" ")) {
                    if (!heading.isEmpty() && font.getStringWidth(heading + " " + word) * 16 / 1000 > 500) {
                        line(out, y, 16, heading);
                        y -= 20;
                        heading = "";
                    }
                    heading = heading.isEmpty() ? word : heading + " " + word;
                }
                line(out, y, 16, heading);
                y -= 20;
            }
            line(out, y - 50, 11, BODY);
        });
    }

    @Test void usesTheFullVisibleHeadingAndPhysicalPageCount() throws IOException {
        byte[] bytes = pdf(out -> {
            line(out, 740, 9, "DMTCS Proceedings");
            line(out, 650, 19, "Counting words:");
            line(out, 628, 19, "inclusion-exclusion");
            line(out, 540, 11, BODY);
        }, out -> line(out, 620, 11, "References"));
        assertEquals(2, DmtcsPdf.verify("COUNTING   words: inclusion-exclusion", bytes));
        assertEquals(1, DmtcsPdf.verify("A different heading", article("A different heading")));
        for (var other : List.of("Counting words", "Counting words:", "inclusion-exclusion",
                "Counting words inclusion-exclusion", "Counting words: inclusionexclusion",
                "Counting words: inclusion exclusion", "Countingwords: inclusion-exclusion",
                "DMTCS Proceedings", BODY)) {
            assertThrows(IOException.class, () -> DmtcsPdf.verify(other, bytes));
        }
    }

    @Test void rejectsConflictingVisibleHeadingsOrACitationInPlaceOfTheTitle() throws IOException {
        for (var bytes : List.of(
                pdf(out -> {
                    line(out, 700, 20, "Another article");
                    line(out, 670, 20, TITLE);
                    line(out, 570, 11, BODY);
                }),
                pdf(out -> {
                    line(out, 700, 20, TITLE);
                    line(out, 650, 11, BODY);
                    line(out, 560, 20, "Different article");
                }),
                pdf(out -> {
                    line(out, 700, 20, "Another article");
                    line(out, 570, 11, BODY);
                    line(out, 110, 22, TITLE);
                }),
                pdf(out -> line(out, 650, 12, BODY), out -> {
                    line(out, 660, 20, TITLE);
                    line(out, 600, 11, BODY);
                }))) {
            assertThrows(IOException.class, () -> DmtcsPdf.verify(TITLE, bytes));
        }
    }

    @Test void visibleTextMustExtendBeyondTheHeading() throws IOException {
        assertThrows(IOException.class, () -> DmtcsPdf.verify(TITLE, pdf(out -> {
            line(out, 740, 9, "DMTCS Proceedings");
            line(out, 660, 20, TITLE);
            line(out, 90, 10, "Page 1");
        })));
        assertThrows(IOException.class, () -> DmtcsPdf.verify(TITLE, pdf(out -> {
            line(out, 660, 20, TITLE);
            out.setRenderingMode(RenderingMode.NEITHER);
            line(out, 570, 11, BODY);
        })));
    }

    @Test void invisibleAndReplacementTextCannotEstablishTheHeading() throws IOException {
        for (var hide : List.<Page>of(out -> out.setRenderingMode(RenderingMode.NEITHER), out -> {
            var state = new PDExtendedGraphicsState();
            state.setNonStrokingAlphaConstant(0f);
            out.setGraphicsStateParameters(state);
        }, out -> {
            out.addRect(0, 0, 10, 10);
            out.clip();
        })) {
            byte[] bytes = pdf(out -> {
                out.saveGraphicsState();
                hide.draw(out);
                line(out, 660, 22, TITLE);
                out.restoreGraphicsState();
                line(out, 570, 11, BODY);
            });
            assertThrows(IOException.class, () -> DmtcsPdf.verify(TITLE, bytes));
        }
        byte[] replaced = pdf(out -> {
            var properties = new COSDictionary();
            properties.setString(COSName.ACTUAL_TEXT, TITLE);
            out.beginMarkedContent(COSName.getPDFName("Span"), PDPropertyList.create(properties));
            line(out, 660, 22, "Other visible text");
            out.endMarkedContent();
            line(out, 570, 11, BODY);
        });
        assertThrows(IOException.class, () -> DmtcsPdf.verify(TITLE, replaced));
    }

    @Test void rejectsMalformedAndCancelledInputsWithoutLeakingText() throws IOException {
        var bytes = article(TITLE);
        assertThrows(IOException.class, () -> DmtcsPdf.verify(null, bytes));
        assertThrows(IOException.class, () -> DmtcsPdf.verify("", bytes));
        assertThrows(IOException.class, () -> DmtcsPdf.verify(TITLE, new byte[0]));
        var failure = assertThrows(IOException.class, () -> DmtcsPdf.verify("Other", bytes));
        assertFalse(failure.getMessage().contains(TITLE));
        assertNull(failure.getCause());
        Thread.currentThread().interrupt();
        try {
            assertThrows(InterruptedIOException.class, () -> DmtcsPdf.verify(TITLE, bytes));
        } finally {
            Thread.interrupted();
        }
    }
}
