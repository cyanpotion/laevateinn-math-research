package com.xenoamess.cyan_potion.laevateinn.refdesk;

import org.junit.jupiter.api.Test;

import java.io.IOException;

import static com.xenoamess.cyan_potion.laevateinn.bibliography.BibliographyIndex.scanText;
import static org.junit.jupiter.api.Assertions.*;

class ReferenceChangesEdgeTest {
    private static String compare(String previous, String current) throws IOException {
        return ReferenceChanges.report(scanText(previous), scanText(current), previous, current);
    }

    @Test void repeatedKeyWithNewClaimOnAContinuationLineNeedsRechecking() throws IOException {
        String previous = "\\cite{Private} One.\n\\cite{\nPrivate} Prior claim.";
        String current = previous.replace("Prior", "Other");
        String report = compare(previous, current);
        assertTrue(report.contains("正文引用 2 → 2 次"), report);
        assertTrue(report.contains("第3行第1列 → 文件1 第3行第1列"), report);
        assertTrue(report.contains("引文键所在行有变"), report);
        assertFalse(report.contains("Private") || report.contains("claim") || report.contains("未见变化"));
    }

    @Test void sameNumberAndCoordinatesCanPointToAReplacedSource() throws IOException {
        String previous = "See [1][1].\n# References\n[1] First. 2023. https://example.invalid/one";
        String current = previous.replace("First", "Other").replace("/one", "/two");
        String report = compare(previous, current);
        assertTrue(report.contains("书目定义 1 → 1 次"), report);
        assertTrue(report.contains("书目定义所在行有变"), report);
        assertFalse(report.contains("正文引用") || report.contains("未见变化"));
        assertFalse(report.contains("First") || report.contains("Other") || report.contains("example.invalid"));
    }

    @Test void changingTheByteOrderMarkAndLineBreaksDoesNotChangeTheClaim() throws IOException {
        String previous = "See \\cite{Same}.\n\\bibitem{Same} Same.";
        String report = compare(previous, "\ufeff" + previous.replace("\n", "\r\n"));
        assertTrue(report.contains("文件内容有变"), report);
        assertTrue(report.contains("未见变化"), report);
    }

    @Test void largeBlindPreviewStillReportsUnparsedDependencies() throws IOException {
        var index = scanText("\\input{private}\n" + "\\cite{Same}".repeat(4097));
        var preview = BlindGaps.preview("paper", index.sha256().get("main.tex"), index);
        assertEquals(4097, preview.inventory().citations().size());
        assertFalse(preview.inventory().complete());
        assertTrue(preview.text().contains("正文引文键出现 4097 次"), preview.text());
        assertTrue(preview.text().contains("未能完整解析"), preview.text());
        assertFalse(preview.text().contains("private") || preview.text().contains("Same"));
    }
}
