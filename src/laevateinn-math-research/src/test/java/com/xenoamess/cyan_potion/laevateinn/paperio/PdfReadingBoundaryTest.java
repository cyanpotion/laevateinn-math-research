package com.xenoamess.cyan_potion.laevateinn.paperio;

import com.xenoamess.cyan_potion.laevateinn.paperio.PdfDisclosure.Risk;
import org.apache.pdfbox.cos.COSArray;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.documentinterchange.logicalstructure.PDObjectReference;
import org.apache.pdfbox.pdmodel.documentinterchange.logicalstructure.PDStructureElement;
import org.apache.pdfbox.pdmodel.documentinterchange.logicalstructure.PDStructureTreeRoot;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationFreeText;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAppearanceDictionary;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAppearanceStream;
import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class PdfReadingBoundaryTest {
    @Test void previewShowsOnlyPageContentAndStillReportsPrivateMarkup() throws IOException {
        try (var document = new PDDocument()) {
            var page = new PDPage(new PDRectangle(100, 100));
            document.addPage(page);
            try (var content = new PDPageContentStream(document, page)) {
                content.addRect(0, 0, 50, 100);
                content.fill();
            }
            var note = new PDAnnotationFreeText();
            note.setContents("Private review");
            note.setRectangle(page.getMediaBox());
            var stamp = new PDAppearanceStream(document);
            stamp.setBBox(page.getMediaBox());
            try (var appearance = new PDPageContentStream(document, stamp)) {
                appearance.setNonStrokingColor(Color.RED);
                appearance.addRect(0, 0, 100, 100);
                appearance.fill();
            }
            var appearances = new PDAppearanceDictionary();
            appearances.setNormalAppearance(stamp);
            note.setAppearance(appearances);
            page.getAnnotations().add(note);
            byte[] bytes = save(document);
            var image = PaperPdf.preview(bytes, 0, 100).image();
            assertEquals(Color.BLACK.getRGB(), image.getRGB(25, 50));
            assertEquals(Color.WHITE.getRGB(), image.getRGB(75, 50));
            assertEquals(Set.of(Risk.ANNOTATION), inspect(bytes));
        }
    }

    @Test void reviewFindsUntypedAnnotationRetainedOutsidePageAnnotations() throws IOException {
        try (var document = new PDDocument()) {
            var page = new PDPage();
            document.addPage(page);
            var note = new PDAnnotationFreeText();
            note.setContents("private-reviewer@example.invalid");
            note.setRectangle(new PDRectangle(30, 20));
            note.getCOSObject().removeItem(COSName.TYPE);
            // A structure reference can outlive the page's annotation list.
            var tree = new PDStructureTreeRoot();
            document.getDocumentCatalog().setStructureTreeRoot(tree);
            var element = new PDStructureElement("Annot", tree);
            element.setPage(page);
            tree.appendKid(element);
            var reference = new PDObjectReference();
            reference.setReferencedObject(note);
            element.appendKid(reference);
            byte[] bytes = save(document);
            PaperPdf.validate(bytes);
            assertEquals(Set.of(Risk.ANNOTATION), inspect(bytes));
        }
    }

    @Test void pageNumberingRequiresAccurateSubtreeCountsEvenWhenTheTotalIsCorrect() throws IOException {
        byte[] valid = nestedPages(2);
        assertEquals(200, PaperPdf.preview(valid, 1, 100).image().getHeight());
        assertEquals(300, PaperPdf.preview(valid, 2, 100).image().getHeight());
        byte[] missingSecondPage = nestedPages(1);
        assertThrows(IOException.class, () -> PaperPdf.validate(missingSecondPage));
        assertThrows(IOException.class, () -> PaperPdf.readSource(missingSecondPage, PDDocument::getNumberOfPages));
        assertThrows(IOException.class, () -> PaperPdf.preview(missingSecondPage, 1, 100));
    }

    @Test void lastPageAtTheLimitIsReadableAndTheNextIndexIsRejected() throws IOException {
        try (var document = new PDDocument()) {
            for (int i = 0; i < PaperPdf.MAX_PAGES; i++) document.addPage(new PDPage());
            byte[] bytes = save(document);
            var last = PaperPdf.preview(bytes, PaperPdf.MAX_PAGES - 1, 1);
            assertEquals(PaperPdf.MAX_PAGES, last.pageCount());
            assertEquals(1, last.image().getWidth());
            assertThrows(IOException.class, () -> PaperPdf.preview(bytes, PaperPdf.MAX_PAGES, 1));
        }
    }

    @Test void oversizedDeclaredPageCountCannotWrapToASmallInteger() throws IOException {
        try (var document = new PDDocument()) {
            document.addPage(new PDPage());
            document.getPages().getCOSObject().setLong(COSName.COUNT, (1L << 32) + 1);
            byte[] bytes = save(document);
            assertThrows(IOException.class, () -> PaperPdf.validate(bytes));
        }
    }

    private static byte[] nestedPages(int branchCount) throws IOException {
        try (var document = new PDDocument()) {
            var root = document.getPages().getCOSObject();
            var branch = new COSDictionary();
            branch.setItem(COSName.TYPE, COSName.PAGES);
            branch.setItem(COSName.PARENT, root);
            branch.setInt(COSName.COUNT, branchCount);
            var firstTwo = new COSArray();
            branch.setItem(COSName.KIDS, firstTwo);
            var children = root.getCOSArray(COSName.KIDS);
            children.add(branch);
            root.setInt(COSName.COUNT, 3);
            for (int i = 1; i <= 3; i++) {
                var page = new PDPage(new PDRectangle(100, 100 * i));
                page.getCOSObject().setItem(COSName.PARENT, i < 3 ? branch : root);
                (i < 3 ? firstTwo : children).add(page);
            }
            return save(document);
        }
    }

    private static Set<Risk> inspect(byte[] bytes) throws IOException {
        return PdfDisclosure.inspect(bytes, List.of(), "", "", List.of());
    }

    private static byte[] save(PDDocument document) throws IOException {
        var out = new ByteArrayOutputStream();
        document.save(out);
        return out.toByteArray();
    }
}
