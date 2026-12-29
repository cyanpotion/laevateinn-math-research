package com.xenoamess.cyan_potion.laevateinn.crosspaper;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

final class ShelfResultsTest {
    @Test void pdfExcerptKeepsOriginalRowNumbersAndOmitsUnmatchedNeighbors(@TempDir Path home) throws Exception {
        var book = new Notebook(home, home.resolve("profile"));
        book.store().create("tree", "Trees");
        var pdf = PaperPdf.draft("Trees", "Before the result.\nUnique bridges\njoin components.\nAfter the result.");
        var paper = book.store().saveDraft("tree", "% Read-only PDF import.\n", pdf);
        var hits = SearchDesk.shelfResults(book, List.of(paper), "范围=书架\n词句=bridges join");
        assertEquals(1, hits.labels().size(), hits.report());
        String label = hits.labels().getFirst();
        var match = Pattern.compile("PDF 第 1 页 第 ([0-9]+)–([0-9]+) 行").matcher(label);
        assertTrue(match.find(), label);
        int first = Integer.parseInt(match.group(1));
        assertTrue(first > 1);
        assertEquals(first + 1, Integer.parseInt(match.group(2)));
        assertEquals(label + "\n\n导入 PDF 的文字层\n" + first + "　Unique bridges\n"
                + (first + 1) + "　join components.", hits.read(0));
    }
}
