package com.xenoamess.cyan_potion.laevateinn.refdesk;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class ReferenceBindingEdgeTest {
    @Test void restoredPdfPlaceholderWithoutWorkflowCannotBeAuditedAsAnEmptySource(@TempDir Path home)
            throws IOException {
        Path profile = home.resolve("profile");
        Notebook book = new Notebook(home, profile);
        String id = "restored";
        book.store().create(id, "Restored copy");
        book.store().saveDraft(id, Notebook.PDF_IMPORT_SOURCE, PaperPdf.draft("Sample", "Read-only copy."));
        assertTrue(ReferenceDesk.report(book, id, 1, home, profile).contains("没有原稿源码"));
        assertThrows(IOException.class, () -> ReferenceDesk.template(book, id, 1, home, profile));
        IOException unavailable = assertThrows(IOException.class,
                () -> ReferenceDesk.save(book, id, 1, home, profile, "unbound notes"));
        assertTrue(unavailable.getMessage().contains("没有原稿源码"));
        assertEquals("", ReferenceDesk.excerpt(book, id, 1, home, profile));

        // A comment containing the same words must not hide the real source that follows it.
        book.store().saveDraft(id, Notebook.PDF_IMPORT_SOURCE + "See \\cite{Example}.", null);
        assertTrue(ReferenceDesk.template(book, id, 2, home, profile).contains("L2:11 | Example"));
        String report = ReferenceDesk.report(book, id, 2, home, profile);
        assertTrue(report.contains("前版稿源无法核对"), report);
    }
}
