package com.xenoamess.cyan_potion.laevateinn.sources;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

final class SourceScanIndexTest {
    @Test void onlyRegisteredRowsMayBeSuggestedAndNeverVerifyAQuote(@TempDir Path home) throws Exception {
        var pdf = LocalPageOcrTest.book("There are two paths.", "There are two paths.", "");
        Path profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        book.store().create("example", "Local");
        book.store().saveDraft("example", "Current edition", null);
        Path file = Files.write(home.resolve("private.pdf"), pdf);
        String origin = "https://example.org/source";
        String registration = "操作=登记\n编号=S1\n题名=Sample\n来源=" + origin
                + "\n版本=1\n用途=Lemma\n页码=2-3\nPDF=" + file;
        assertTrue(SourceDesk.save(book, "example", 1, home, profile, registration).contains("已登记"));
        String guide = SourceDesk.template(book, "example", 1, home, profile);
        assertTrue(guide.contains("只查已登记页，不保存查询。"));
        assertTrue(guide.contains("扫描页可显示本机识别候选，请对照原件核实。"));
        var check = SourceDesk.checkQuote(book, "example", 1, profile, origin, "two paths", 0);
        assertTrue(check.locator().isEmpty());
        assertTrue(check.spaces().isEmpty());
        assertFalse(check.clipped());
        assertFalse(check.toString().contains("paths"));
        assertEquals(SourceDesk.Availability.NO_TEXT, SourceDesk.probe(book, "example", 1, profile, origin));
        assertEquals(List.of(), SourceDesk.checkQuote(book, "example", 1, profile, origin, "two paths", 1)
                .scanHints().candidates());
        String located = SourceDesk.save(book, "example", 1, home, profile, "操作=定位\n编号=S1\n关键词=PATHS");
        assertFalse(located.contains("paths") || located.contains("There") || located.contains("private"));
        assertFalse(located.contains("第 1 页"), located);
        var third = SourceDesk.checkQuote(book, "example", 1, profile, origin, "two paths", 3);
        assertTrue(third.scanHints().candidates().isEmpty());
        assertEquals(List.of(3), third.scanHints().unreadablePages());
        assertTrue(check.scanHints().unreadablePages().contains(3));
        assertTrue(located.contains("未能识别"));
        assumeFalse(ReadingPassages.companion(pdf).passages().isEmpty(), "System OCR unavailable");
        assertEquals(List.of(2), check.scanHints().candidates().stream().map(ScanRegion::page).toList());
        assertTrue(check.scanHints().candidates().getFirst().top() > 500);
        assertEquals(List.of(3), check.scanHints().unreadablePages());
        assertTrue(located.contains("本机识别候选 · 第 2 页") && located.contains("未经核对"), located);
        assertArrayEquals(pdf, Files.readAllBytes(file));
    }

    @Test void aProbeOrAnOutOfRangeRequestNeverStartsARecognitionPass() throws Exception {
        PaperPdf.readBook(LocalPageOcrTest.book("Only here", "Hidden"), pdf -> {
            var pages = new SourcePages.Ranges();
            pages.add(1, 1);
            assertEquals(SourceDesk.ScanHints.EMPTY, SourcePages.inspect(pdf, 2, pages, null, 0).scanHints());
            assertEquals(SourceDesk.ScanHints.EMPTY, SourcePages.inspect(pdf, 2, pages, "Only", 2).scanHints());
            return null;
        });
    }
}
