package com.xenoamess.cyan_potion.laevateinn.paperio;

import com.xenoamess.cyan_potion.laevateinn.paperio.PdfDisclosure.Risk;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSArray;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.pdmodel.graphics.form.PDFormXObject;
import org.apache.pdfbox.pdmodel.common.PDMetadata;
import org.apache.pdfbox.pdmodel.common.filespecification.PDComplexFileSpecification;
import org.apache.pdfbox.pdmodel.common.filespecification.PDEmbeddedFile;
import org.apache.pdfbox.pdmodel.interactive.action.PDActionURI;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationText;
import org.apache.pdfbox.pdmodel.interactive.form.PDAcroForm;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class PdfDisclosureTest {
    private static final String PRIVATE = "private-reviewer@example.invalid";

    @Test void allowsApprovedPropertiesAndDoesNotScanVisibleTextAsPdfObjects() throws IOException {
        byte[] draft = PaperPdf.draft("Trees", "PDF syntax: /Author /Annots /EmbeddedFiles /Metadata /URI");
        byte[] original = draft.clone();
        assertTrue(inspect(draft).isEmpty());
        assertArrayEquals(original, draft);
        try (var doc = new PDDocument()) {
            doc.addPage(new PDPage());
            var info = doc.getDocumentInformation();
            info.setTitle("Trees");
            info.setSubject("A study.");
            info.setAuthor("Example, Alice; Sample, Bob");
            info.setKeywords("trees, graphs");
            assertTrue(inspect(save(doc)).isEmpty());
        }
    }

    @Test void flagsUnapprovedNamesAndCustomPropertiesWithoutEchoingThem() throws IOException {
        try (var doc = new PDDocument()) {
            doc.addPage(new PDPage());
            var info = doc.getDocumentInformation();
            info.setAuthor("Example, Alice; " + PRIVATE);
            info.setCustomMetadataValue("Reviewer", PRIVATE);
            var risks = inspect(save(doc));
            assertEquals(Set.of(Risk.AUTHOR, Risk.PROPERTIES), risks);
            assertFalse(risks.toString().contains(PRIVATE));
            assertThrows(UnsupportedOperationException.class, risks::clear);
        }
    }

    @Test void pageMetadataAndAssociatedFilesAreCheckedOutsideTheCatalogNameTree() throws IOException {
        try (var doc = new PDDocument()) {
            var page = new PDPage();
            doc.addPage(page);
            var metadata = new PDMetadata(doc);
            metadata.importXMPMetadata(("<xmp>" + PRIVATE + "</xmp>").getBytes(StandardCharsets.UTF_8));
            page.setMetadata(metadata);
            var file = new PDComplexFileSpecification();
            file.setFile("private-notes.txt");
            file.setEmbeddedFile(new PDEmbeddedFile(doc, new ByteArrayInputStream(PRIVATE.getBytes(StandardCharsets.UTF_8))));
            var files = new COSArray();
            files.add(file);
            page.getCOSObject().setItem(COSName.AF, files);
            assertEquals(Set.of(Risk.ATTACHMENT, Risk.XMP), inspect(save(doc)));
        }
    }

    @Test void detectsLocalSourcePathsInIncludedTexDiagramsWithoutReadingOrDisplayingThem() throws IOException {
        for (String path : List.of("D:\\Users\\PrivateAuthor\\diagram.pdf", "/home/PrivateAuthor/diagram.pdf",
                "figures/plot.pdf", "../PrivateAuthor/diagram.pdf")) {
            try (var doc = new PDDocument()) {
                var page = new PDPage();
                doc.addPage(page);
                var resources = new PDResources();
                page.setResources(resources);
                var figure = new PDFormXObject(doc);
                figure.setBBox(page.getMediaBox());
                figure.getCOSObject().setString(COSName.getPDFName("PTEX.FileName"), path);
                resources.add(figure);
                byte[] pdf = save(doc);
                PaperPdf.validate(pdf);
                var risks = inspect(pdf);
                assertEquals(!path.equals("figures/plot.pdf"), risks.contains(Risk.PROPERTIES));
                assertFalse(risks.toString().contains("PrivateAuthor"));
            }
        }
    }

    @Test void detectsHiddenCommentsFormsAndExternalActionsWithoutFollowingThem() throws IOException {
        try (var doc = new PDDocument()) {
            doc.addPage(new PDPage());
            doc.addPage(new PDPage());
            var note = new PDAnnotationText();
            note.setHidden(true);
            note.setContents(PRIVATE);
            doc.getPage(1).getAnnotations().add(note);
            doc.getDocumentCatalog().setAcroForm(new PDAcroForm(doc));
            var uri = new PDActionURI();
            uri.setURI("https://example.invalid/private");
            doc.getDocumentCatalog().setOpenAction(uri);
            assertEquals(Set.of(Risk.ANNOTATION, Risk.FORM, Risk.ACTION), inspect(save(doc)));
        }
    }

    @Test void incrementalUpdatesCannotConcealPriorMetadata() throws IOException {
        byte[] initial;
        try (var doc = new PDDocument()) {
            doc.addPage(new PDPage());
            doc.getDocumentInformation().setAuthor(PRIVATE);
            initial = save(doc);
        }
        try (var updated = Loader.loadPDF(initial)) {
            updated.getDocumentInformation().setAuthor("Example, Alice");
            var output = new ByteArrayOutputStream();
            updated.saveIncremental(output);
            assertTrue(inspect(output.toByteArray()).contains(Risk.HISTORY));
        }
    }

    @Test void parserDiagnosticsDoNotExposeDocumentBytes() {
        var failure = assertThrows(IOException.class, () -> inspect(PRIVATE.getBytes(StandardCharsets.UTF_8)));
        assertFalse(failure.getMessage().contains(PRIVATE));
        assertNull(failure.getCause());
    }

    private static byte[] save(PDDocument doc) throws IOException {
        var output = new ByteArrayOutputStream();
        doc.save(output);
        return output.toByteArray();
    }

    private static Set<Risk> inspect(byte[] pdf) throws IOException {
        return PdfDisclosure.inspect(pdf, List.of("Example, Alice", "Sample, Bob"),
                "Trees", "A study.", List.of("trees", "graphs"));
    }
}
