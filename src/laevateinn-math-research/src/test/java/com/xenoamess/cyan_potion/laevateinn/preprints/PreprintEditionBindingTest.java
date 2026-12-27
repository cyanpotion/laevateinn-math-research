package com.xenoamess.cyan_potion.laevateinn.preprints;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import org.apache.pdfbox.cos.COSArray;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.filespecification.PDComplexFileSpecification;
import org.apache.pdfbox.pdmodel.common.filespecification.PDEmbeddedFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Path;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class PreprintEditionBindingTest {
    @TempDir Path home;

    @Test void anOpenEditorExpiresWhenTheSamePdfIsArchivedAgain() throws IOException {
        Path profile = home.resolve("profile");
        Notebook book = new Notebook(home, profile);
        String id = book.start(book.topics().add("Trees", "How many edges?").id(), "stable").id();
        byte[] pdf = PaperPdf.draft("Trees", "Two vertices.");
        book.store().saveDraft(id, "First", pdf);
        saveForm(book, profile, id, 1);
        String open = PreprintDesk.template(book, id, 1, home, profile);
        new Notebook(home, profile).store().saveDraft(id, "Second", pdf);

        String result = PreprintDesk.save(book, id, 1, home, profile, open.replace("Trees", "Changed"));
        assertTrue(result.startsWith("未保存"), result);
        assertEquals("Trees", PreprintDesk.archived(book, id, 1, profile).metadata().title());
        assertThrows(IOException.class, () -> PreprintDesk.publication(book, id, 1, profile));
        assertFalse(PreprintDesk.template(book, id, 2, home, profile).contains("Trees"));
    }

    @Test void anEmbeddedFileBlocksOnlyItsOwnEditionAndNeverAppearsInTheReport() throws IOException {
        Path profile = home.resolve("profile");
        Notebook book = new Notebook(home, profile);
        String id = book.start(book.topics().add("Trees", "How many edges?").id(), "stable").id();
        byte[] clean = PaperPdf.draft("Trees", "Two vertices.");
        book.store().saveDraft(id, "First", clean);
        saveForm(book, profile, id, 1);
        book.store().saveDraft(id, "Second", withAttachment());
        saveForm(book, profile, id, 2);
        String report = PreprintDesk.report(book, id, 2, home, profile);
        assertTrue(report.contains("附件"), report);
        assertFalse(report.contains("private-notes") || report.contains("private-content"));
        assertThrows(IOException.class, () -> PreprintDesk.publication(book, id, 2, profile));
        assertEquals(book.store().pdf(id, 1).orElseThrow(), PreprintDesk.archived(book, id, 1, profile).pdf());

        book.store().saveDraft(id, "Third", clean);
        saveForm(book, profile, id, 3);
        assertEquals(book.store().pdf(id, 3).orElseThrow(), PreprintDesk.publication(book, id, 3, profile).pdf());
        assertThrows(IOException.class, () -> PreprintDesk.archived(book, id, 2, profile));
    }

    private void saveForm(Notebook book, Path profile, String id, int edition) throws IOException {
        String form = PreprintDesk.template(book, id, edition, home, profile)
                .replace("本机账号=", "本机账号=local").replace("作者=", "作者=Test, Alice")
                .replace("英文题名=", "英文题名=Trees").replace("摘要=", "摘要=Two vertices.")
                .replace("AI 披露=", "AI 披露=Editing only.").replace("日期=", "日期=2026-03-01")
                .replace("许可=", "许可=cc-by-4.0");
        String result = PreprintDesk.save(book, id, edition, home, profile, form);
        assertTrue(result.startsWith("已保存"), result);
    }

    private static byte[] withAttachment() throws IOException {
        try (var doc = new PDDocument()) {
            var page = new PDPage();
            doc.addPage(page);
            var file = new PDComplexFileSpecification();
            file.setFile("private-notes.txt");
            file.setEmbeddedFile(new PDEmbeddedFile(doc, new ByteArrayInputStream("private-content".getBytes(UTF_8))));
            var files = new COSArray();
            files.add(file);
            page.getCOSObject().setItem(COSName.AF, files);
            var output = new ByteArrayOutputStream();
            doc.save(output);
            return output.toByteArray();
        }
    }
}
