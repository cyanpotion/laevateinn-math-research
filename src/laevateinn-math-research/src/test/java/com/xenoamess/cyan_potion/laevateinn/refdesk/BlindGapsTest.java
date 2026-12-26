package com.xenoamess.cyan_potion.laevateinn.refdesk;

import com.xenoamess.cyan_potion.laevateinn.bibliography.BibliographyIndex;
import com.xenoamess.cyan_potion.laevateinn.references.ReferenceAudit.Metric;
import org.junit.jupiter.api.Test;

import java.io.IOException;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BlindGapsTest {
    private static String report(String latex) throws IOException {
        var index = BibliographyIndex.scanText(latex);
        return BlindGaps.report("private-paper", index.sha256().get("main.tex"), index);
    }

    private static void assertPending(String text) {
        for (Metric metric : Metric.values()) assertTrue(text.contains(metric + "  ·  待核定"), text);
        assertTrue(text.contains("独立只读全量盲核表"), text);
        assertTrue(text.contains("裁定分歧"), text);
        assertFalse(text.contains("100%") || text.contains("不适用") || text.contains("通过"), text);
        assertFalse(text.contains("private-paper"), text);
        assertTrue(text.length() < 640, text);
    }

    @Test void jointAndRepeatedCitationsDoNotProveAnyClaim() throws IOException {
        String text = report("""
                \\cite{privateKey,Second}, again \\cite{Second}
                \\bibitem{privateKey} ConfidentialText
                \\bibitem{Second} More
                """);
        assertTrue(text.contains("候选书目 2") && text.contains("正文引文键出现 3 次"), text);
        assertFalse(text.contains("privateKey") || text.contains("ConfidentialText"), text);
        assertPending(text);
    }

    @Test void placeholdersArePerSourceAndNociteIsNotTextualSupport() throws IOException {
        String text = report("\\cite{x,x} \\nocite{*} \\nocite{y} \\bibitem{y} Y");
        assertTrue(text.contains("候选书目 2") && text.contains("正文引文键出现 2 次"), text);
        assertTrue(text.contains("2 条书目需补查"), text);
        assertPending(text);
    }

    @Test void duplicatesRemainDistinctAndAmbiguous() throws IOException {
        String text = report("\\cite{x} \\bibitem{x} A \\bibitem{x} B");
        assertTrue(text.contains("候选书目 2") && text.contains("2 条书目需补查"), text);
        assertPending(text);
    }

    @Test void unknownAndOversizedInventoriesStayPending() throws IOException {
        assertPending(report(""));
        String digestMissing = BlindGaps.report("private-paper", "", BibliographyIndex.scanText("\\cite{x}"));
        assertTrue(digestMissing.contains("版本摘要"));
        assertPending(digestMissing);
        String oversized = report("\\cite{x}".repeat(4100));
        assertTrue(oversized.contains("未展开"));
        assertPending(oversized);
    }
}
