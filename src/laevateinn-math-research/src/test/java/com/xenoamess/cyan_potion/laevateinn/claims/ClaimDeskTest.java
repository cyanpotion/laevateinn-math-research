package com.xenoamess.cyan_potion.laevateinn.claims;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class ClaimDeskTest {
    private static final Path GAME = Path.of(".");
    private static final String BODY = """
            # Introduction
            Lemma 1. Every tree has a unique path between two vertices.
            **Theorem 1.** A tree on n vertices has n - 1 edges.
            """;
    @TempDir Path root;

    private String create(Notebook book) throws IOException {
        var paper = book.start(book.topics().add("Trees", "Count the edges.").id(), "stable");
        return book.saveDraft(paper.id(), "Trees", BODY).id();
    }

    @Test void readOnlyScanAndAnnotationAreSeparateFromVerification() throws IOException {
        var book = new Notebook(root, root);
        String id = create(book);
        String scan = ClaimDesk.report(book, id, 1, GAME, root);
        assertTrue(scan.contains("候选 2 行，已标注 0 项"), scan);
        assertTrue(scan.contains("2、3"));
        String template = ClaimDesk.template(book, id, 1, GAME, root);
        assertTrue(template.contains("C1｜2｜Lemma 1."));
        assertTrue(template.contains("C2｜3｜**Theorem"));
        assertFalse(Files.exists(root.resolve("claims")));
        var run = book.run(id);
        var before = book.store().open(id);
        String form = template.lines().findFirst().orElseThrow() + "\n" + """
                C1｜2｜A unique path.｜a finite tree｜｜sensitive_location｜Tree.path
                C2｜3｜n - 1 edges.｜｜C1｜｜
                """;
        String report = ClaimDesk.save(book, id, 1, GAME, root, form.replace("\n", "\r\n"));
        assertTrue(report.contains("Lean 声明名待补 1 项 · C2"), report);
        assertTrue(report.contains("证据位置待补 1 项 · C2"));
        assertTrue(report.contains("未重放 Lean"));
        assertFalse(report.contains("sensitive_location"));
        var reopened = new Notebook(root, root);
        assertTrue(ClaimDesk.template(reopened, id, 1, GAME, root).contains("sensitive_location"));
        assertThrows(IOException.class, () -> ClaimDesk.save(book, id, 1, GAME, root, template));
        assertEquals(before, reopened.store().open(id));
        assertEquals(run, reopened.run(id));
        assertTrue(reopened.store().readEvidence(id, "research/claims.json").isEmpty());
    }

    @Test void distinguishesEditionShiftsFromStaleEdits() throws IOException {
        var book = new Notebook(root, root);
        String id = create(book);
        String form = ClaimDesk.template(book, id, 1, GAME, root);
        ClaimDesk.save(book, id, 1, GAME, root, form);
        String earlier = ClaimDesk.template(book, id, 1, GAME, root);
        book.saveDraft(id, "More trees", "Claim 2. A tree is acyclic.\n" + BODY);
        assertThrows(IOException.class, () -> ClaimDesk.save(book, id, 1, GAME, root, earlier));
        assertThrows(IOException.class, () -> ClaimDesk.save(book, id, 2, GAME, root, earlier));
        assertThrows(IOException.class, () -> ClaimDesk.template(book, id, 1, GAME, root));
        String second = ClaimDesk.template(book, id, 2, GAME, root);
        assertTrue(second.contains("C3｜1｜Claim 2."));
        assertTrue(second.contains("C1｜3｜Lemma 1."));
        String result = ClaimDesk.save(book, id, 2, GAME, root, second);
        assertTrue(result.contains("新增 1 项"), result);
        assertTrue(result.contains("2 项仅行号改变"));
        String original = ClaimDesk.report(book, id, 1, GAME, root);
        assertTrue(original.contains("候选 2 行，已标注 2 项"));
        assertFalse(original.contains("新增 1 项"));
    }

    @Test void crossPaperAndDamagedFilesAreNeverSilentlyRebound() throws IOException {
        var book = new Notebook(root, root);
        String id = create(book);
        var second = book.start(book.topics().add("Other trees", "Count paths.").id(), "stable");
        book.saveDraft(second.id(), "Trees", BODY);
        String form = ClaimDesk.template(book, id, 1, GAME, root);
        assertThrows(IOException.class, () -> ClaimDesk.save(book, second.id(), 1, GAME, root, form));
        assertThrows(IOException.class, () -> ClaimDesk.save(book, id, 1, GAME, root.resolve("other"), form));
        ClaimDesk.save(book, id, 1, GAME, root, form);
        var store = new ClaimStore(root);
        String saved = store.read(id, 1);
        store.write(second.id(), 1, "", saved);
        assertThrows(IOException.class, () -> ClaimDesk.report(book, second.id(), 1, GAME, root));
        store.write(id, 1, saved, saved + "changed");
        assertThrows(IOException.class, () -> ClaimDesk.template(book, id, 1, GAME, root));
        assertEquals(saved + "changed", store.read(id, 1));
    }

    @Test void pdfImportsAndUnnumberedNotesReceiveNoAutomaticCredit() throws IOException {
        var book = new Notebook(root, root);
        String id = create(book);
        var pdf = book.importPdf(book.store().pdf(id, 1).orElseThrow());
        assertTrue(ClaimDesk.report(book, pdf.id(), 1, GAME, root).contains("导入的 PDF"));
        assertThrows(IOException.class, () -> ClaimDesk.template(book, pdf.id(), 1, GAME, root));
        book.saveDraft(id, "Trees", "The path in a tree is unique.");
        String form = ClaimDesk.template(book, id, 2, GAME, root);
        assertThrows(IOException.class, () -> ClaimDesk.save(book, id, 2, GAME, root, form));
        String report = ClaimDesk.save(book, id, 2, GAME, root, form + "P｜1｜Unique paths.｜tree｜｜｜\n");
        assertTrue(report.contains("候选 0 行，已标注 1 项"));
        assertTrue(report.contains("未作官方核验"));
    }
}
