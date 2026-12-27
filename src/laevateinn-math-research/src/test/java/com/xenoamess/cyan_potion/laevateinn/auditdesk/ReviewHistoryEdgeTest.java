package com.xenoamess.cyan_potion.laevateinn.auditdesk;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class ReviewHistoryEdgeTest {
    private static final Path HOME = Path.of("");
    @TempDir Path root;

    private String start(Notebook book) throws IOException {
        var card = book.topics().add("Tree paths", "Which trees have exactly two leaves?");
        var paper = book.start(card.id(), "stable");
        book.saveDraft(paper.id(), "Tree paths", "Consider a finite tree.");
        return paper.id();
    }

    private void review(Notebook book, String id, int edition) throws IOException {
        String form = ReviewDesk.template(book, id, edition, HOME, root)
                .replace("审稿编号=", "审稿编号=review-" + edition)
                .replace("\n意见=\n", "\n意见=请核对第 " + edition + " 页的引理。\n");
        ReviewDesk.save(book, id, edition, HOME, root, form);
    }

    @Test void onlyMatchingWorkingCopiesSupplyCurrentReviewExcerpts() throws IOException {
        var book = new Notebook(root, root);
        var id = start(book);
        review(book, id, 1);
        String first = ReviewDesk.excerpt(book, id, 1, HOME, root);
        assertTrue(first.contains("待修 1 条"));

        book.saveDraft(id, "Tree paths", "Let T be a tree with two leaves.");
        assertEquals("", ReviewDesk.excerpt(book, id, 2, HOME, root));
        assertTrue(ReviewDesk.report(book, id, 2, HOME, root).contains("本版缺审稿"));
        review(book, id, 2);
        String second = ReviewDesk.excerpt(book, id, 2, HOME, root);
        assertTrue(second.contains("本版新增意见中待修 1 条，旧版仍待修 1 条"));

        var working = book.store().open(id).directory().resolve("manuscript/main.tex");
        byte[] saved = Files.readAllBytes(working);
        Files.writeString(working, "Unreviewed change.");
        assertTrue(ReviewDesk.report(book, id, 2, HOME, root).contains("工作副本与归档不一致"));
        assertEquals("", ReviewDesk.excerpt(book, id, 2, HOME, root));
        assertEquals(first, ReviewDesk.excerpt(book, id, 1, HOME, root));
        assertTrue(ReviewDesk.report(book, id, 1, HOME, root).contains("待修 1 条"));
        Files.write(working, saved);
        assertEquals(second, ReviewDesk.excerpt(book, id, 2, HOME, root));
    }

    @Test void historicalEditionBeforeFirstReviewStaysReadOnlyAndEmpty() throws IOException {
        var book = new Notebook(root, root);
        var id = start(book);
        book.saveDraft(id, "Tree paths", "Let T be a tree with two leaves.");
        String empty = ReviewDesk.report(book, id, 1, HOME, root);
        assertTrue(empty.contains("历史版本只读"), empty);
        assertTrue(empty.contains("截至此版还没有审稿记录"));
        assertFalse(Files.exists(root.resolve("reviews")));
        review(book, id, 2);
        assertEquals(empty, ReviewDesk.report(book, id, 1, HOME, root));
        assertEquals("", ReviewDesk.excerpt(book, id, 1, HOME, root));
    }
}
