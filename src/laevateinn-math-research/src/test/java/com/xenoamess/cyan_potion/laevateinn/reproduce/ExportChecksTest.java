package com.xenoamess.cyan_potion.laevateinn.reproduce;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.reproduce.ReproductionBundle.Approval;
import com.xenoamess.cyan_potion.laevateinn.reproduce.ReproductionBundle.Material;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.pdmodel.graphics.state.RenderingMode;
import org.apache.pdfbox.util.Matrix;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class ExportChecksTest {
    @TempDir Path root;

    private PaperStore archive(String source, byte[] pdf) throws IOException {
        var store = new PaperStore(root.resolve("library"));
        store.create("p", "A synthetic paper");
        store.saveDraft("p", source, pdf);
        return store;
    }

    private record Line(float x, String text, int pageRotation, double angle, boolean hidden) {
        Line(float x, String text) { this(x, text, 0, 0, false); }
    }

    private static byte[] pages(Line... lines) throws IOException {
        try (var doc = new PDDocument(); var buffer = new ByteArrayOutputStream()) {
            var font = new PDType1Font(Standard14Fonts.FontName.COURIER);
            for (var line : lines) {
                var page = new PDPage();
                page.setCropBox(new PDRectangle(40, 30, 300, 180));
                page.setRotation(line.pageRotation());
                doc.addPage(page);
                try (var stream = new PDPageContentStream(doc, page)) {
                    stream.beginText();
                    stream.setFont(font, 10);
                    if (line.hidden()) stream.setRenderingMode(RenderingMode.NEITHER);
                    stream.setTextMatrix(Matrix.getRotateInstance(line.angle(), line.x(), 120));
                    stream.showText(line.text());
                    stream.endText();
                }
            }
            doc.save(buffer);
            return buffer.toByteArray();
        }
    }

    @Test void clippedTextWarnsByPageWithoutQuotingOrBlockingExport() throws IOException {
        byte[] pdf = pages(new Line(305, "clear"), new Line(315, "right-edge-detail"),
                new Line(35, "left-edge-detail"), new Line(55, "private@example.invalid /home/fixture/path"));
        var preview = ReproductionBundle.preview(archive("Paper", pdf), "p", 1, Set.of(Material.PDF));
        String warning = preview.disclosure();
        assertTrue(warning.contains("PDF 第 2、3 页文字可能超出纸面"), warning);
        assertTrue(warning.contains("PDF 第 4 页含疑似身份或联系信息"), warning);
        assertTrue(warning.contains("PDF 第 4 页含疑似本机路径"), warning);
        for (var hidden : List.of("edge-detail", "example.invalid", "fixture")) assertFalse(warning.contains(hidden));
        var file = root.resolve("clipped.zip");
        preview.export(file, new Approval(preview.receipt().archiveSha256(), true));
        assertEquals(preview.receipt(), ReproductionBundle.verify(file));
        assertArrayEquals(pdf, preview.bytes(Material.PDF));
    }

    @Test void roundingBlankAdvancesAndUncertainDirectionsGiveNoClippingClaim() throws IOException {
        // 10 pt Courier advances by six points. The visible interval is x = 40..340.
        byte[] pdf = pages(new Line(39.5f, "left"), new Line(322.5f, "end"), new Line(315, "abc     "),
                new Line(330, "turned", 90, 0, false), new Line(330, "tilted", 0, 0.1, false),
                new Line(330, "invisible", 0, 0, true));
        String warning = ExportChecks.disclosure(Map.of(Material.PDF, pdf));
        assertFalse(warning.contains("超出纸面"), warning);
    }

    @Test void pageListIsBoundedButLaterCredentialsAreStillChecked() throws IOException {
        var clipped = new Line(330, "clipped");
        String warning = ExportChecks.disclosure(Map.of(Material.PDF, pages(clipped, clipped, clipped, clipped)));
        assertTrue(warning.contains("第 1、2、3 等页文字可能超出纸面"), warning);
        String secret = "X".repeat(32);
        byte[] unsafe = pages(clipped, clipped, clipped, clipped, new Line(50, "api_key=" + secret));
        assertFalse(new String(unsafe, java.nio.charset.StandardCharsets.ISO_8859_1).contains(secret));
        var failure = assertThrows(IOException.class, () -> ExportChecks.disclosure(Map.of(Material.PDF, unsafe)));
        assertTrue(failure.getMessage().contains("凭据"));
        assertFalse(failure.getMessage().contains(secret));
    }

    private static byte[] longPaper(int pages, int lines, String lastLine) throws IOException {
        try (var doc = new PDDocument(); var buffer = new ByteArrayOutputStream()) {
            var font = new PDType1Font(Standard14Fonts.FontName.COURIER);
            String row = "Lemma ".repeat(166) + "QED.";
            for (int i = 1; i <= pages; i++) {
                var page = new PDPage();
                doc.addPage(page);
                try (var stream = new PDPageContentStream(doc, page)) {
                    stream.beginText();
                    stream.setFont(font, 1);
                    stream.newLineAtOffset(5, 770);
                    stream.setLeading(10);
                    for (int j = 0; j < lines; j++) {
                        stream.showText(row);
                        stream.newLine();
                    }
                    if (i == pages) stream.showText(lastLine);
                    stream.endText();
                }
            }
            doc.save(buffer);
            return buffer.toByteArray();
        }
    }

    @Test void checksTheEntireDensePage() throws IOException {
        byte[] clean = longPaper(1, 51, "End of proof.");
        assertEquals(ReproductionBundle.DISCLOSURE, ExportChecks.disclosure(Map.of(Material.PDF, clean)));
    }

    @Test void rejectsACredentialAtTheEndOfADensePage() throws IOException {
        String secret = "X".repeat(32);
        byte[] unsafe = longPaper(1, 51, "api_key=" + secret);
        assertFalse(new String(unsafe, java.nio.charset.StandardCharsets.ISO_8859_1).contains(secret));
        var failure = assertThrows(IOException.class, () -> ExportChecks.disclosure(Map.of(Material.PDF, unsafe)));
        assertTrue(failure.getMessage().contains("凭据"));
        assertFalse(failure.getMessage().contains(secret));
    }

    @Test void checksLaterPagesAfterMoreThanAMillionCharacters() throws IOException {
        byte[] pdf = longPaper(23, 48, "private@example.invalid /home/fixture/file");
        String warning = ExportChecks.disclosure(Map.of(Material.PDF, pdf));
        assertFalse(warning.contains("未能完整核对"), warning);
        assertTrue(warning.contains("第 23 页含疑似身份或联系信息"), warning);
        assertTrue(warning.contains("第 23 页含疑似本机路径"), warning);
        assertFalse(warning.contains("private"), warning);
        assertFalse(warning.contains("fixture"), warning);
    }

    @Test void textReviewChecksAllPagesOfALongBookIncludingMissingText() throws IOException {
        var lines = new Line[301];
        java.util.Arrays.fill(lines, new Line(50, "Proof."));
        assertEquals(ReproductionBundle.DISCLOSURE, ExportChecks.disclosure(Map.of(Material.PDF, pages(lines))));
        lines[300] = new Line(50, "  ");
        String warning = ExportChecks.disclosure(Map.of(Material.PDF, pages(lines)));
        assertTrue(warning.contains("未能完整核对"), warning);
    }

    @Test void aShortDeclaredPageCountCannotCertifyAPartialScan() throws IOException {
        var pdf = pages(new Line(50, "Proof."), new Line(50, "More text."));
        try (var document = Loader.loadPDF(pdf); var buffer = new ByteArrayOutputStream()) {
            document.getPages().getCOSObject().setInt(COSName.COUNT, 1);
            document.save(buffer);
            String warning = ExportChecks.disclosure(Map.of(Material.PDF, buffer.toByteArray()));
            assertTrue(warning.contains("未能完整核对"), warning);
        }
    }

    @Test void crossPlatformLeafNames() {
        for (String bad : List.of("NUL.zip", "nul .proof.zip", "CoM¹.zip", "LPT3.second.zip", "prn.zip", "aux.ZIP",
                "conin$.zip", "a:b.zip", "a\\b.zip", "a/b.zip", "a\nb.zip", ".zip", " .zip",
                "a?b.zip", "a|b.zip", "paper.zip\u202etxt.zip", "文".repeat(84) + ".zip")) {
            assertFalse(ExportChecks.portableName(bad), bad);
        }
        for (String good : List.of("COM10.zip", "中文 æ.ZIP", "Final copy.rev-2.zip", "文".repeat(83) + ".zip")) {
            assertTrue(ExportChecks.portableName(good), good);
        }
    }

    @Test void refusesIncompatibleArchiveBeforeWriting() throws IOException {
        var preview = ReproductionBundle.preview(archive("A plain draft.", null), "p", 1, Set.of(Material.SOURCE));
        var approval = new Approval(preview.receipt().archiveSha256(), true);
        var output = Files.createDirectory(root.resolve("output"));
        for (String bad : List.of("COM1.zip", "paper\u202e.zip", ".zip")) {
            assertThrows(IOException.class, () -> preview.export(output.resolve(bad), approval));
        }
        try (var files = Files.list(output)) {
            assertTrue(files.findAny().isEmpty());
        }
        assertEquals(preview.receipt(), preview.export(output.resolve("稿件 æ.ZIP"), approval));
    }

    @Test void duplicateNamesAfterNormalizationAndCaseFoldingCannotBeExported() throws IOException {
        var preview = ReproductionBundle.preview(archive("A plain draft.", null), "p", 1, Set.of(Material.SOURCE));
        var approval = new Approval(preview.receipt().archiveSha256(), true);
        var output = Files.createDirectory(root.resolve("output"));
        Path first = Files.writeString(output.resolve("ÉTUDE.zip"), "previous");
        for (String other : List.of("étude.ZIP", "E\u0301TUDE.zip", "e\u0301tude.Zip")) {
            assertThrows(IOException.class, () -> preview.export(output.resolve(other), approval));
        }
        assertEquals("previous", Files.readString(first));
        try (var files = Files.list(output)) {
            assertEquals(1L, files.count());
        }
        Path distinct = output.resolve("e\u0301tude 𝑥.zip");
        assertEquals(preview.receipt(), preview.export(distinct, approval));
        assertEquals(preview.receipt(), ReproductionBundle.verify(distinct));
    }

    @Test void reviewsOnlySelectedMaterialsAndNeverRepeatsPrivateData() throws IOException {
        var buffer = new ByteArrayOutputStream();
        try (var document = new PDDocument()) {
            document.addPage(new PDPage());
            document.getDocumentInformation().setAuthor("Test Name");
            document.save(buffer);
        }
        String tex = "% input at C:\\textbackslash{}Users\\textbackslash{}localuser\\textbackslash{}draft.tex\n"
                + "\\author{Local Researcher}\nA claim.";
        var store = archive(tex, buffer.toByteArray());
        var source = ReproductionBundle.preview(store, "p", 1, Set.of(Material.SOURCE));
        assertTrue(source.disclosure().contains("源码含疑似本机路径"));
        assertTrue(source.disclosure().contains("源码含疑似身份"));
        assertFalse(source.disclosure().contains("localuser"));
        assertFalse(source.disclosure().contains("Researcher"));
        assertFalse(source.disclosure().contains("未确认作者"));
        var pdf = ReproductionBundle.preview(store, "p", 1, Set.of(Material.PDF));
        assertTrue(pdf.disclosure().contains("未确认作者"));
        assertTrue(pdf.disclosure().contains("PDF 文本层未能完整核对"));
        assertFalse(pdf.disclosure().contains("Test Name"));
        assertFalse(pdf.disclosure().contains("源码含"));
        assertArrayEquals(buffer.toByteArray(), pdf.bytes(Material.PDF));
    }

    @Test void pdfOnlyExportCannotLeakAnImportedCompressedCredential() throws IOException {
        String fake = "X".repeat(32);
        byte[] bytes = PaperPdf.draft("Tree paths", "Line 1\n".repeat(60) + "zenodo_access_token = " + fake);
        assertFalse(new String(bytes, java.nio.charset.StandardCharsets.ISO_8859_1).contains(fake));
        var notebook = new Notebook(root, root.resolve("profile"));
        var paper = notebook.importPdf(Files.write(root.resolve("imported.pdf"), bytes));
        var failure = assertThrows(IOException.class,
                () -> ReproductionBundle.preview(notebook.store(), paper.id(), 1, Set.of(Material.PDF)));
        assertTrue(failure.getMessage().contains("凭据"));
        assertFalse(failure.getMessage().contains(fake));
        assertFalse(failure.getMessage().contains(root.toString()));
        assertArrayEquals(bytes, notebook.store().readPdf(paper.id(), 1, bytes.length));

        byte[] clean = PaperPdf.draft("Tree paths", "A finite path has an endpoint.");
        var cleanPaper = notebook.importPdf(Files.write(root.resolve("clean.pdf"), clean));
        var selection = ReproductionBundle.preview(notebook.store(), cleanPaper.id(), 1, Set.of(Material.PDF));
        assertFalse(selection.disclosure().contains("PDF 文本层未能完整核对"));
        var output = root.resolve("clean.zip");
        selection.export(output, new Approval(selection.receipt().archiveSha256(), true));
        assertEquals(selection.receipt(), ReproductionBundle.verify(output));
        assertArrayEquals(clean, selection.bytes(Material.PDF));
    }

    @Test void selectedTexWarnsWhereAReaderWouldNeedMissingFilesWithoutLeakingThePaths() throws IOException {
        String tex = """
                \\documentclass{article}
                \\begin{document}
                % \\input{comment-only}
                \\input{private-chapter}
                \\includegraphics{local-only.pdf}
                \\end{document}
                """;
        var store = archive(tex, PaperPdf.draft("Paths", "A plain preview."));
        store.saveDraft("p", tex.replace("\\input{private-chapter}", "")
                .replace("\\includegraphics{local-only.pdf}", ""), null);
        var preview = ReproductionBundle.preview(store, "p", 1, Set.of(Material.SOURCE));
        String disclosure = preview.disclosure();
        assertTrue(disclosure.contains("未随包提供的分章或插图"), disclosure);
        assertTrue(disclosure.contains("第 4、5 行"), disclosure);
        assertFalse(disclosure.contains("private-chapter"));
        assertFalse(disclosure.contains("local-only"));
        assertFalse(ReproductionBundle.preview(store, "p", 1, Set.of(Material.PDF))
                .disclosure().contains("未随包提供的分章或插图"));
        assertFalse(ReproductionBundle.preview(store, "p", 2, Set.of(Material.SOURCE))
                .disclosure().contains("未随包提供的分章或插图"));
        var archive = root.resolve("partial.zip");
        preview.export(archive, new Approval(preview.receipt().archiveSha256(), true));
        assertEquals(preview.receipt(), ReproductionBundle.verify(archive));
        assertArrayEquals(tex.getBytes(UTF_8), preview.bytes(Material.SOURCE));
    }

    @Test void compressedPdfTextWarnsAboutBylineAndPathsBeforeConsentingWithoutExcerpts() throws IOException {
        String email = "synthetic-researcher@example.invalid";
        byte[] bytes = PaperPdf.draft("Paths", "Contact " + email + "\nInput /home/notpublic/figure.csv");
        assertFalse(new String(bytes, java.nio.charset.StandardCharsets.ISO_8859_1).contains(email));
        var store = archive("An anonymous manuscript.", bytes);
        String source = ReproductionBundle.preview(store, "p", 1, Set.of(Material.SOURCE)).disclosure();
        assertEquals(ReproductionBundle.DISCLOSURE, source);
        var pdf = ReproductionBundle.preview(store, "p", 1, Set.of(Material.PDF));
        String disclosure = pdf.disclosure();
        assertTrue(disclosure.contains("PDF 第 1 页含疑似身份或联系信息"), disclosure);
        assertTrue(disclosure.contains("PDF 第 1 页含疑似本机路径"), disclosure);
        assertFalse(disclosure.contains("synthetic-researcher"));
        assertFalse(disclosure.contains("notpublic"));
        assertFalse(disclosure.contains("figure.csv"));
        assertArrayEquals(bytes, pdf.bytes(Material.PDF));
    }

    @Test void credentialsStopExportAndIncompleteChecksAreDisclosed() throws IOException {
        String fake = "X".repeat(32);
        byte[] incomplete = "%PDF-1.4\n".getBytes(UTF_8);
        var store = archive("% zenodo\\_access\\_token = " + fake, incomplete);
        var failure = assertThrows(IOException.class,
                () -> ReproductionBundle.preview(store, "p", 1, Set.of(Material.SOURCE)));
        assertFalse(failure.getMessage().contains(fake));
        var pdf = ReproductionBundle.preview(store, "p", 1, Set.of(Material.PDF));
        assertTrue(pdf.disclosure().contains("未能核对"));
        assertTrue(pdf.disclosure().contains("PDF 文本层未能完整核对"));
        store.saveDraft("p", "Plain text", ("%PDF-1.4\nAuthorization: Bearer " + fake).getBytes(UTF_8));
        assertThrows(IOException.class, () -> ReproductionBundle.preview(store, "p", 2, Set.of(Material.PDF)));
        var clean = ReproductionBundle.preview(store, "p", 2, Set.of(Material.SOURCE));
        assertEquals(ReproductionBundle.DISCLOSURE, clean.disclosure());
    }
}
