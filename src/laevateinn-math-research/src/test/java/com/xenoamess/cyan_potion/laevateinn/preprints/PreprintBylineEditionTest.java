package com.xenoamess.cyan_potion.laevateinn.preprints;

import com.xenoamess.cyan_potion.laevateinn.identity.IdentityBook;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient.Author;
import org.apache.pdfbox.Loader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class PreprintBylineEditionTest {
    @TempDir Path home;

    @Test void retitlingAndEditingTheCardKeepEachPublicBylineWithItsAnonymousPdf() throws IOException {
        Path profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        String id = book.start(book.topics().add("Trees", "How many edges?").id(), "stable").id();
        var cards = new IdentityBook(profile);
        cards.save("别名=甲\n英文署名=Ada Example\n机构=First Lab\nORCID=0000-0000-0000-001X");
        archive(book, id, "Paths in trees");
        cards.bind(id, 1, "作者=甲|机构,ORCID");
        saveForm(book, id, 1, profile, "Paths in trees", "Example, Ada|First Lab|0000-0000-0000-001X");

        cards.save("别名=甲\n英文署名=Later Example\n机构=Second Lab");
        archive(book, id, "Counting edges");
        saveForm(book, id, 2, profile, "Counting edges", "Test, Lee||");

        var reopened = new Notebook(home, profile);
        var first = PreprintDesk.archived(reopened, id, 1, profile);
        var second = PreprintDesk.publication(reopened, id, 2, profile);
        assertEdition(first, "Paths in trees", new Author("Example, Ada", "First Lab", "0000-0000-0000-001X"));
        assertEdition(second, "Counting edges", new Author("Test, Lee", "", ""));
        assertTrue(cards.snapshot(id, 2).anonymous());
    }

    private static void archive(Notebook book, String id, String title) throws IOException {
        book.store().saveDraft(id, "\\title{" + title + "}\n\\author{}\n", PaperPdf.draft(title, "Two vertices."));
    }

    private void saveForm(Notebook book, String id, int edition, Path profile, String title, String author)
            throws IOException {
        String form = PreprintDesk.template(book, id, edition, home, profile)
                .replace("本机账号=", "本机账号=local").replace("作者=", "作者=" + author)
                .replace("英文题名=", "英文题名=" + title).replace("摘要=", "摘要=Two vertices.")
                .replace("AI 披露=", "AI 披露=Editing only.").replace("日期=", "日期=2026-03-01")
                .replace("许可=", "许可=cc-by-4.0");
        String result = PreprintDesk.save(book, id, edition, home, profile, form);
        assertTrue(result.startsWith("已保存"), result);
    }

    private static void assertEdition(PreprintDesk.Publication edition, String title, Author author) throws IOException {
        assertEquals(title, edition.metadata().title());
        assertEquals(List.of(author), edition.metadata().authors());
        try (var pdf = Loader.loadPDF(edition.pdf().toFile())) {
            assertEquals(title, pdf.getDocumentInformation().getTitle());
            assertNull(pdf.getDocumentInformation().getAuthor());
        }
    }
}
