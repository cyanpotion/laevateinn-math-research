package com.xenoamess.cyan_potion.laevateinn.submission;

import com.xenoamess.cyan_potion.laevateinn.notebook.ArticleSource;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSArray;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.common.filespecification.PDComplexFileSpecification;
import org.apache.pdfbox.pdmodel.common.filespecification.PDEmbeddedFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.ZipFile;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class SubmissionPackageTest {
    @TempDir Path home;

    private SubmissionPackage preview(Notebook book, String id, int edition, String material, boolean blind)
            throws IOException {
        String form = """
                新目录=%s
                主稿=%s
                主稿去向=%s
                匿名已核对=是
                必交=投稿附信
                [投稿附信]
                Dear Editors, please consider the enclosed manuscript.
                Signed, Ada Example
                [英文亮点]
                [作者声明]
                """.formatted(home.resolve("drafts"), material, blind ? "匿名审稿" : "编辑专用");
        return SubmissionPackage.preview(book, home.resolve("profile"), id, edition, "Example Review", "Note", form);
    }

    private void rejectsAnonymous(Notebook book, String id, int edition, String material) {
        var failure = assertThrows(SubmissionPackage.Notice.class, () -> preview(book, id, edition, material, true));
        assertTrue(failure.getMessage().contains("匿名"));
        assertFalse(failure.getMessage().contains("Example"));
        assertNull(failure.getCause());
        assertFalse(Files.exists(home.resolve("drafts")));
    }

    @Test void checksCommentsOnTheSelectedEditionAndKeepsTheSignedLetterForEditors() throws Exception {
        var book = new Notebook(home, home.resolve("profile"));
        String id = book.store().create("trees", "Trees").id();
        String revised = "\\author{}\nBy induction, this holds for all n. % 100\\% of cases\n";
        book.store().saveDraft(id, revised + "%% Author: Ada Example\n", null);
        book.store().saveDraft(id, revised + "\\section{Trees} % Affiliation: Example University\n", null);
        book.store().saveDraft(id, revised, null);

        rejectsAnonymous(book, id, 1, "仅源码");
        rejectsAnonymous(book, id, 2, "仅源码");
        var current = preview(book, id, 3, "仅源码", true);
        current.export(preview(book, id, 3, "仅源码", true), current.confirmation());
        try (var zip = new ZipFile(home.resolve("drafts/review.zip").toFile())) {
            assertEquals(List.of("main.tex"), zip.stream().map(e -> e.getName()).toList());
            assertArrayEquals(revised.getBytes(UTF_8), zip.getInputStream(zip.getEntry("main.tex")).readAllBytes());
        }
    }

    @Test void checksVisibleBylinesInImportedPdfsEvenWithoutAuthorProperties() throws Exception {
        var book = new Notebook(home, home.resolve("profile"));
        Path file = sample("By Ada Example\n\nTwo leaves of a star share a neighbour.", false);
        String id = book.importPdf(file).id();
        rejectsAnonymous(book, id, 1, "仅PDF");
        var editor = preview(book, id, 1, "仅PDF", false);
        editor.export(preview(book, id, 1, "仅PDF", false), editor.confirmation());
        assertFalse(Files.exists(home.resolve("drafts/review.zip")));
        try (var zip = new ZipFile(home.resolve("drafts/editor.zip").toFile())) {
            assertArrayEquals(Files.readAllBytes(file), zip.getInputStream(zip.getEntry("main.pdf")).readAllBytes());
        }
    }

    @Test void matchingArchivedTitleCannotClearABylineInTheSelectedPdf() throws Exception {
        var book = new Notebook(home, home.resolve("profile"));
        String id = book.store().create("trees", "Trees").id();
        String source = ArticleSource.write("Trees", "Two leaves of a star share a neighbour.");
        book.store().saveDraft(id, source, PaperPdf.draft("Trees", "Author: Ada Example"));
        rejectsAnonymous(book, id, 1, "源码和PDF");
        rejectsAnonymous(book, id, 1, "仅PDF");
        assertTrue(preview(book, id, 1, "仅源码", true).confirmation().contains("review.zip"));
    }

    @Test void cleanTextDoesNotClearAnEmbeddedAttachment() throws Exception {
        var book = new Notebook(home, home.resolve("profile"));
        String text = "Author: Anonymous\nBy induction, the bound holds.";
        String unsafe = book.importPdf(sample(text, true)).id();
        rejectsAnonymous(book, unsafe, 1, "仅PDF");
        String safe = book.importPdf(sample(text, false)).id();
        assertTrue(preview(book, safe, 1, "仅PDF", true).confirmation().contains("review.zip"));
    }

    private Path sample(String text, boolean attached) throws IOException {
        Path pdf = home.resolve("sample.pdf");
        try (var doc = Loader.loadPDF(PaperPdf.draft("Trees", text))) {
            doc.getDocumentInformation().setTitle(null);
            if (attached) {
                var file = new PDComplexFileSpecification();
                file.setFile("notes.txt");
                file.setEmbeddedFile(new PDEmbeddedFile(doc, new ByteArrayInputStream("Ada Example".getBytes(UTF_8))));
                var files = new COSArray();
                files.add(file);
                doc.getPage(0).getCOSObject().setItem(COSName.AF, files);
            }
            doc.save(pdf.toFile());
        }
        return pdf;
    }
}
