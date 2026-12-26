package com.xenoamess.cyan_potion.laevateinn.refdesk;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

final class ReferenceDeskTest {
    @TempDir Path home;
    private Path profile;
    private Notebook book;
    private static final String ROW = "手录:第2页 | Euler | 10.1234/example | p. 7 | private-note";

    @BeforeEach void setUp() throws IOException {
        profile = home.resolve("profile");
        book = new Notebook(home, profile);
    }

    @Test void archivedBodySuppliesPositionsAndRetainsOnlyItsOwnNotes() throws IOException {
        var card = book.topics().add("Trees", "Which trees are paths?");
        String id = book.start(card.id(), "stable").id();
        assertTrue(ReferenceDesk.report(book, id, 0, home, profile).contains("请先保存"));
        book.saveDraft(id, "A tree", "\\cite{PrivateKey}\n\\bibitem{PrivateKey} Test.");
        var original = book.run(id);
        String template = ReferenceDesk.template(book, id, 1, home, profile);
        assertTrue(template.contains("L1:7 | PrivateKey |"));
        String input = template.replace("PrivateKey |  |  |", "PrivateKey | 10.1234/item | p. 2 | private-claim");
        String result = ReferenceDesk.save(book, id, 1, home, profile, input.replace("\n", "\r\n"));
        assertTrue(result.contains("已登记 1 项"));
        assertTrue(result.contains("L1:7  →  书目 L2:10"), result);
        assertTrue(result.contains("独立盲核  ·  待核"));
        assertFalse(result.contains("private-claim") || result.contains("PrivateKey") || result.contains("10.1234/item"));
        book.saveDraft(id, "A tree", "A different text.");
        var reopened = new Notebook(home, profile);
        assertEquals(original, reopened.run(id));
        assertTrue(ReferenceDesk.template(reopened, id, 1, home, profile).contains("private-claim"));
        String current = ReferenceDesk.report(reopened, id, 2, home, profile);
        assertTrue(current.contains("已登记 0 项") && current.contains("前版 → 本版"));
        assertFalse(current.contains("PrivateKey"));
        assertThrows(IOException.class, () -> ReferenceDesk.save(reopened, id, 2, home, profile, input));
    }

    @Test void rejectsOtherPapersChangedRulesAndStaleEdits() throws IOException {
        for (String id : new String[]{"A", "B"}) {
            book.store().create(id, "Euler");
            book.store().saveDraft(id, "Plain text.", null);
        }
        String first = ReferenceDesk.template(book, "A", 1, home, profile) + ROW;
        assertThrows(IOException.class, () -> ReferenceDesk.save(book, "B", 1, home, profile, first));
        Path game = Files.isDirectory(Path.of("math_research_public")) ? Path.of(".") : Path.of("src/laevateinn-math-research");
        assertTrue(ReferenceDesk.report(book, "A", 1, game, profile).contains("第 6 步规范版本"));
        assertThrows(IOException.class, () -> ReferenceDesk.save(book, "A", 1, game, profile, first));
        assertFalse(ReferenceDesk.save(book, "A", 1, home, profile, first).contains("private-note"));
        assertThrows(IOException.class, () -> ReferenceDesk.save(book, "A", 1, home, profile, first));
        assertTrue(ReferenceDesk.template(book, "A", 1, home, profile).contains(ROW));
        assertFalse(ReferenceDesk.template(book, "B", 1, home, profile).contains(ROW));
    }

    @Test void missingAndDuplicateKeysAreDistinctFromAnIncompleteIndex() throws IOException {
        book.store().create("X", "Sequences");
        var paper = book.store().saveDraft("X", """
                \\cite{Absent,Duplicate}
                \\bibitem{Duplicate} X
                \\bibitem{Duplicate} Y
                \\input{private}
                """, null);
        String report = ReferenceDesk.report(book, "X", 1, home, profile);
        assertTrue(report.contains("缺少定义 1 处，重复键 1 个"), report);
        assertTrue(report.contains("未完整解析") && report.contains("定义重复"));
        assertFalse(report.contains("private"));
        Files.writeString(paper.versions().getFirst().source(), "Modified");
        assertThrows(IOException.class, () -> ReferenceDesk.report(book, "X", 1, home, profile));
    }

    @Test void importedPdfIsNotAnEmptyManuscript() throws IOException {
        Path pdf = Files.write(home.resolve("test.pdf"), PaperPdf.draft("Title", "Text."));
        String id = book.importPdf(pdf).id();
        assertTrue(ReferenceDesk.report(book, id, 1, home, profile).contains("没有原稿源码"));
        assertThrows(IOException.class, () -> ReferenceDesk.template(book, id, 1, home, profile));
        assertThrows(IOException.class, () -> ReferenceDesk.save(book, id, 1, home, profile, ROW));
    }
}
