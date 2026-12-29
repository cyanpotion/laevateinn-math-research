package com.xenoamess.cyan_potion.laevateinn.refdesk;

import com.xenoamess.cyan_potion.laevateinn.bibliography.BibliographyIndex;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.references.ReferenceAudit;
import com.xenoamess.cyan_potion.laevateinn.references.ReferenceAudit.Metric;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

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

    @Test void unknownInventoriesStayPending() throws IOException {
        assertPending(report(""));
        String digestMissing = BlindGaps.report("private-paper", "", BibliographyIndex.scanText("\\cite{x}"));
        assertTrue(digestMissing.contains("版本摘要"));
        assertPending(digestMissing);
    }

    @Test void theLastCitationCanRevealTheOnlyMissingSource() throws IOException {
        var index = BibliographyIndex.scanText("\\bibitem{A} Defined.\n" + "\\cite{A}\n".repeat(4096)
                + "\\cite{privateMissing}");
        var preview = BlindGaps.preview("private-paper", index.sha256().get("main.tex"), index);
        var inventory = preview.inventory();
        assertNotNull(inventory);
        assertFalse(inventory.complete());
        assertEquals(2, inventory.references().size());
        assertFalse(inventory.references().getLast().present());
        assertEquals(4097, inventory.citations().size());
        var last = inventory.citations().getLast();
        assertEquals("C4097", last.id());
        assertEquals("R2", last.reference());
        assertEquals("4098:7", last.location());
        assertTrue(preview.text().contains("正文引文键出现 4097 次"));
        assertTrue(preview.text().contains("有 1 条书目需补查"));
        assertTrue(preview.text().contains("已知缺项 R2"));
        assertFalse(preview.text().contains("privateMissing"));
        assertPending(preview.text());
    }

    @Test void pendingSummariesStillMatchTheAuditForRepeatedAmbiguousAndUncitedKeys() throws IOException {
        String source = "\\bibitem{A} First.\n\\bibitem{A} Second.\n\\bibitem{B} Third.\n"
                + "\\cite{A,B,Missing,Missing}\n\\nocite{*,Other}\n"
                + "\\bibitem{D} X\n".repeat(10);
        var index = BibliographyIndex.scanText(source);
        var preview = BlindGaps.preview("private-paper", index.sha256().get("main.tex"), index);
        var result = ReferenceAudit.verify(preview.inventory(), null, null, null, List.of());
        for (Metric metric : Metric.values()) {
            assertTrue(preview.text().contains(metric + "  ·  " + result.rates().get(metric).summary()), preview.text());
        }
        assertTrue(preview.text().contains("有 14 条书目需补查"));
        assertPending(preview.text());
    }

    @Test void aFinalUncitedDefinitionStillAppearsByItsOwnNumber() throws IOException {
        var source = new StringBuilder();
        for (int i = 1; i <= 4096; i++) {
            source.append("\\cite{k").append(i).append("} \\bibitem{k").append(i).append("} Item.\n");
        }
        String text = report(source.append("\\bibitem{privateUnused} Extra.").toString());
        assertTrue(text.contains("候选书目 4097 条") && text.contains("有 1 条书目需补查"), text);
        assertTrue(text.contains("已知缺项 R4097"), text);
        assertFalse(text.contains("privateUnused"));
        assertPending(text);
    }

    @Test void reopeningAnExistingEvidenceFileKeepsTheLastGapAndDoesNotRewriteIt(@TempDir Path home)
            throws IOException, NoSuchAlgorithmException {
        var profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        String id = "old-paper";
        String source = "\\cite{A}\n".repeat(4096) + "\\cite{Tail}\n\\bibitem{A} Entry.";
        book.store().create(id, "Trees");
        book.store().saveDraft(id, source, null);
        String note = "L4097:7 | Tail | 10.1234/example | p. 9 | private-evidence\n";
        String file = sha(id + "\n1\n" + sha(source)) + ".txt";
        Path record = Files.createDirectories(profile.resolve("reference-desk")).resolve(file);
        byte[] original = (file + "\t" + sha(note) + "\n" + note).getBytes(UTF_8);
        Files.write(record, original);
        String report = ReferenceDesk.report(book, id, 1, home, profile);
        assertTrue(report.contains("已登记 1 项") && report.contains("已知缺项 R2"), report);
        assertFalse(report.contains("private-evidence") || report.contains("Tail"));
        var reopened = new Notebook(home, profile);
        assertEquals(report, ReferenceDesk.report(reopened, id, 1, home, profile));
        assertTrue(ReferenceDesk.template(reopened, id, 1, home, profile).contains(note));
        assertArrayEquals(original, Files.readAllBytes(record));
    }

    private static String sha(String value) throws NoSuchAlgorithmException {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(UTF_8)));
    }
}
