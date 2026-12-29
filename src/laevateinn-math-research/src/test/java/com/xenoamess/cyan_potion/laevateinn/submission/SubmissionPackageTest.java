package com.xenoamess.cyan_potion.laevateinn.submission;

import com.xenoamess.cyan_potion.laevateinn.notebook.ArticleSource;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.reproduce.ReproductionBundle;
import com.xenoamess.cyan_potion.laevateinn.reproduce.ReproductionBundle.Material;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSArray;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.common.PDStream;
import org.apache.pdfbox.pdmodel.common.filespecification.PDComplexFileSpecification;
import org.apache.pdfbox.pdmodel.common.filespecification.PDEmbeddedFile;
import org.apache.pdfbox.pdmodel.documentinterchange.logicalstructure.PDStructureElement;
import org.apache.pdfbox.pdmodel.documentinterchange.logicalstructure.PDStructureTreeRoot;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.PDDocumentOutline;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.zip.ZipFile;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class SubmissionPackageTest {
    @TempDir Path home;

    private List<String> attachments(int count) throws IOException {
        var paths = new ArrayList<String>();
        for (int i = 1; i <= count; i++) {
            paths.add(Files.writeString(home.resolve("supplement-" + i + ".txt"), "Item " + i).toString());
        }
        return paths;
    }

    @Test void approvalAndDigestIncludeEveryAttachmentBeyondSixteen() throws Exception {
        Path profile = home.resolve("profile"), library = home.resolve("books");
        var paths = attachments(18);
        String input = String.join("|", paths);
        var preview = SubmissionPackage.attachments(input, profile, library);
        for (var path : paths) assertTrue(preview.confirmation().contains(path + "  "));
        assertEquals(preview.digest(), SubmissionPackage.attachments(String.join("|", paths.reversed()),
                profile, library).digest());
        Files.writeString(Path.of(paths.get(16)), "Revised supplement");
        var revised = SubmissionPackage.attachments(input, profile, library);
        assertNotEquals(preview.digest(), revised.digest());
        assertNotEquals(preview.confirmation(), revised.confirmation());
    }

    @Test void badSeventeenthAttachmentStopsTheCheckWithoutExposingItsPath() throws Exception {
        Path profile = home.resolve("profile"), library = home.resolve("books");
        var paths = attachments(16);
        String prefix = String.join("|", paths) + "|";
        Path last = Files.createFile(home.resolve("private-name.txt"));
        var empty = assertThrows(SubmissionPackage.Notice.class,
                () -> SubmissionPackage.attachments(prefix + last, profile, library));
        assertEquals("第 17 份附件为空，请核对文件。", empty.getMessage());
        Files.delete(last);
        var missing = assertThrows(SubmissionPackage.Notice.class,
                () -> SubmissionPackage.attachments(prefix + last, profile, library));
        assertEquals("第 17 份附件不存在，请核对路径。", missing.getMessage());
        assertNull(missing.getCause());
        var duplicate = assertThrows(SubmissionPackage.Notice.class,
                () -> SubmissionPackage.attachments(prefix + paths.getFirst(), profile, library));
        assertEquals("第 17 份附件与前面的附件路径重复。", duplicate.getMessage());
        for (Path folder : List.of(profile, library)) {
            var file = Files.writeString(Files.createDirectory(folder).resolve("private.txt"), "Private notes");
            var refused = assertThrows(SubmissionPackage.Notice.class,
                    () -> SubmissionPackage.attachments(prefix + file, profile, library));
            assertTrue(refused.getMessage().contains("第 17 份附件的路径无效"));
            assertFalse(refused.getMessage().contains(file.getFileName().toString()));
        }
    }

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

    @Test void theSameLongEditionSurvivesSnapshotExportDraftPackagingAndAttachmentApproval() throws Exception {
        var book = new Notebook(home, home.resolve("profile"));
        String id = book.store().create("paths", "Paths").id();
        String source = ("A finite path. ".repeat(18) + "\n").repeat(16_384) + "Last edge.";
        assertTrue(source.getBytes(UTF_8).length > (4 << 20));
        Path pdf = home.resolve("long.pdf");
        try (var doc = Loader.loadPDF(PaperPdf.draft("Paths", "An edge joins two vertices."))) {
            var page = doc.getPage(0);
            var streams = new ArrayList<PDStream>();
            page.getContentStreams().forEachRemaining(streams::add);
            var padding = new PDStream(doc);
            try (var out = padding.createOutputStream()) {
                byte[] spaces = " ".repeat(8192).getBytes(UTF_8);
                for (int i = 0; i < 45 * 128; i++) out.write(spaces);
            }
            streams.add(padding);
            page.setContents(streams);
            doc.save(pdf.toFile());
        }
        assertTrue(Files.size(pdf) > (32 << 20));
        book.store().saveDraft(id, source, Files.readAllBytes(pdf));
        Path archived = home.resolve("snapshot.zip");
        var preview = ReproductionBundle.preview(book.store(), id, 1, Set.of(Material.SOURCE, Material.PDF));
        var digest = preview.receipt().archiveSha256();
        preview.export(archived, new ReproductionBundle.Approval(digest, true));
        assertEquals(1, preview.receipt().manifest().schema());
        assertEquals(preview.receipt(), ReproductionBundle.verify(archived, digest));
        Files.write(archived, new byte[]{1}, StandardOpenOption.APPEND);
        assertThrows(IOException.class, () -> ReproductionBundle.verify(archived));

        var editor = preview(book, id, 1, "源码和PDF", false);
        editor.export(preview(book, id, 1, "源码和PDF", false), editor.confirmation());
        Path pack = home.resolve("drafts/editor.zip");
        assertTrue(Files.size(pack) > (48 << 20));
        try (var zip = new ZipFile(pack.toFile());
             var tex = zip.getInputStream(zip.getEntry("main.tex"));
             var document = zip.getInputStream(zip.getEntry("main.pdf"))) {
            assertArrayEquals(source.getBytes(UTF_8), tex.readAllBytes());
            Path packed = home.resolve("packed.pdf");
            Files.copy(document, packed);
            assertEquals(-1, Files.mismatch(pdf, packed));
        }
        Path profile = home.resolve("profile");
        var attachment = SubmissionPackage.attachments(pack.toString(), profile, book.collection());
        assertTrue(attachment.confirmation().contains(Files.size(pack) + " 字节"));
        assertTrue(editor.confirmation().contains(attachment.digest()));
        Files.write(pack, new byte[]{1}, StandardOpenOption.APPEND);
        assertNotEquals(attachment.digest(), SubmissionPackage.attachments(pack.toString(), profile, book.collection()).digest());
    }

    @Test void scansToTheEndOfLongEditorialTextAndSourceWithoutQuotingRejectedContent() throws IOException {
        var profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        String id = book.store().create("trees", "Trees").id();
        book.store().saveDraft(id, "Every tree is connected.", null);
        String letter = "A note about the revisions.\n".repeat(10_000) + "Final note.";
        String form = SubmissionPackage.template(false, false)
                .replace("新目录=\n", "新目录=" + home.resolve("drafts") + "\n")
                .replace("必交=投稿附信、英文亮点、作者声明", "必交=投稿附信")
                .replace("[投稿附信]\n", "[投稿附信]\n" + letter + "\n");
        var prepared = SubmissionPackage.preview(book, profile, id, 1, "Example", "Note", form);
        assertTrue(prepared.confirmation().contains(letter));
        String privateText = "api_key=" + "x".repeat(32);
        var refused = assertThrows(SubmissionPackage.Notice.class, () -> SubmissionPackage.preview(book, profile, id,
                1, "Example", "Note", form.replace("Final note.", privateText)));
        assertFalse(refused.getMessage().contains(privateText));

        String source = "A path in the tree.\n".repeat(220_000) + "% " + privateText;
        assertTrue(source.getBytes(UTF_8).length > (4 << 20));
        book.store().saveDraft(id, source, null);
        var suspect = assertThrows(IOException.class, () -> preview(book, id, 2, "仅源码", false));
        assertTrue(suspect.getMessage().contains("凭据"));
        assertFalse(suspect.getMessage().contains(privateText));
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

    @Test void checksRunningAuthorsAndHyperrefMetadataWithoutRejectingSoftwareOrBibliography() throws Exception {
        var book = new Notebook(home, home.resolve("profile"));
        String id = book.store().create("trees", "Trees").id();
        int edition = 0;
        for (String signed : List.of("\\renewcommand{\\shortauthors}{Ada Example}", "\\shortauthor{Ada Example}",
                "\\hypersetup{pdfinfo={Title={Trees},%\n Author={Ada Example}}}",
                "\\hypersetup{pdfinfo={Creator={Ada Example}}}",
                "\\hypersetup{pdfcreator={Ada Example}}")) {
            book.store().saveDraft(id, signed, null);
            rejectsAnonymous(book, id, ++edition, "仅源码");
            assertTrue(preview(book, id, edition, "仅源码", false).confirmation().contains("editor.zip"));
        }
        String safe = """
                \\renewcommand{\\shortauthors}{Anonymous}
                \\hypersetup{pdfinfo={Title={Trees}, Subject={A tree}, Creator={Microsoft Word}}}
                \\hypersetup{pdfcreator={LaTeX with hyperref}}
                @article{ref, author={Ada Example}, title={An edge}}
                """;
        book.store().saveDraft(id, safe, null);
        var current = preview(book, id, ++edition, "仅源码", true);
        current.export(preview(book, id, edition, "仅源码", true), current.confirmation());
        try (var zip = new ZipFile(home.resolve("drafts/review.zip").toFile())) {
            assertArrayEquals(safe.getBytes(UTF_8), zip.getInputStream(zip.getEntry("main.tex")).readAllBytes());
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

    @Test void anonymousReviewChecksNestedBookmarksSeparatelyFromThePageText() throws Exception {
        var book = new Notebook(home, home.resolve("profile"));
        Path pdf = home.resolve("书签.pdf");
        try (var doc = Loader.loadPDF(PaperPdf.draft("Trees", "Two leaves share a neighbour."))) {
            doc.getDocumentInformation().setTitle(null);
            var outline = new PDDocumentOutline();
            doc.getDocumentCatalog().setDocumentOutline(outline);
            var section = new PDOutlineItem();
            section.setTitle("References");
            outline.addLast(section);
            var entry = new PDOutlineItem();
            entry.setDestination(doc.getPage(0));
            section.addLast(entry);
            entry.setTitle("Paths and trees");
            doc.save(pdf.toFile());
            String safe = book.importPdf(pdf).id();
            assertTrue(preview(book, safe, 1, "仅PDF", true).confirmation().contains("review.zip"));

            entry.setTitle("Author: Ada Example");
            doc.save(pdf.toFile());
            String signed = book.importPdf(pdf).id();
            rejectsAnonymous(book, signed, 1, "仅PDF");
            assertTrue(preview(book, signed, 1, "仅PDF", false).confirmation().contains("editor.zip"));
        }
    }

    @Test void checksTaggedPdfDescriptionsIndependentlyOfVisibleTextAndOtherTags() throws Exception {
        var book = new Notebook(home, home.resolve("profile"));
        Path pdf = home.resolve("tagged.pdf");
        try (var doc = Loader.loadPDF(PaperPdf.draft("Trees", "Two leaves share a neighbour."))) {
            doc.getDocumentInformation().setTitle(null);
            var root = new PDStructureTreeRoot();
            doc.getDocumentCatalog().setStructureTreeRoot(root);
            var section = new PDStructureElement("Sect", root);
            section.setTitle("References");
            root.appendKid(section);
            var figure = new PDStructureElement("Figure", section);
            section.appendKid(figure);
            figure.setPage(doc.getPage(0));
            figure.setAlternateDescription("A tree with two leaves.");
            doc.save(pdf.toFile());
            String safe = book.importPdf(pdf).id();
            assertTrue(preview(book, safe, 1, "仅PDF", true).confirmation().contains("review.zip"));

            for (var field : List.of(COSName.ALT, COSName.ACTUAL_TEXT, COSName.T, COSName.E)) {
                if (field.equals(COSName.T)) figure.getCOSObject().removeItem(COSName.TYPE);
                figure.getCOSObject().setString(field, "Author: Ada Example");
                doc.save(pdf.toFile());
                String signed = book.importPdf(pdf).id();
                rejectsAnonymous(book, signed, 1, "仅PDF");
                assertTrue(preview(book, signed, 1, "仅PDF", false).confirmation().contains("editor.zip"));
                figure.getCOSObject().removeItem(field);
            }
        }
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
