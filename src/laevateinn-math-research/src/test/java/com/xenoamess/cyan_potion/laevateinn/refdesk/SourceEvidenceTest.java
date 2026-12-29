package com.xenoamess.cyan_potion.laevateinn.refdesk;

import com.xenoamess.cyan_potion.laevateinn.bibliography.BibliographyIndex;
import org.junit.jupiter.api.Test;

import java.io.IOException;

import static org.junit.jupiter.api.Assertions.*;

final class SourceEvidenceTest {
    @Test
    void recognizesTheLegacyContinuationLineAndStillChecksRowsAfterIt() throws IOException {
        var index = BibliographyIndex.scanText("\\cite{Euler}\n\\cite{Other}");
        String old = "L1:7 | Euler | 10.1234/example | p. 9 | first\n"
                + "# 未列完全部空行，可追加五列，保存再打开会继续列出未填位置。\n";
        String restored = SourceEvidence.template(index, SourceEvidence.parse(index, old));
        assertTrue(restored.contains("p. 9 | first\nL2:7 | Other |  |  |"));
        assertFalse(restored.contains("未列完"));
        var extra = assertThrows(IllegalArgumentException.class,
                () -> SourceEvidence.parse(index, old + "L2:7 | Other |  |  |  |"));
        assertTrue(extra.getMessage().contains("第 3 行"));
    }

    @Test
    void tracksKeysAtTheirActualPositionsAndKeepsPartiallyFilledRows() throws IOException {
        var index = BibliographyIndex.scanText("\\cite{Euler,Euler}\n\\nocite{ignored}\n\\cite{Other}");
        String blank = SourceEvidence.template(index, "");
        assertTrue(blank.contains("L1:7 | Euler |  |  |"));
        assertTrue(blank.contains("L1:13 | Euler |  |  |"));
        assertTrue(blank.contains("L3:7 | Other |  |  |"));
        assertFalse(blank.contains("ignored"));
        assertEquals("", SourceEvidence.parse(index, blank));
        String edits = blank.replace("L1:13 | Euler |  |  |", "L1:13 | Euler | https://example.org/work | §3 |");
        String saved = SourceEvidence.parse(index, edits.replace("\n", "\r\n"));
        assertEquals("L1:13 | Euler | https://example.org/work | §3 |\n", saved);
        assertEquals(saved, SourceEvidence.parse(index, SourceEvidence.template(index, saved)));
        String summary = SourceEvidence.report(index, saved);
        assertTrue(summary.contains("L1:7  缺公开来源、来源定位、证据摘记"));
        assertTrue(summary.contains("L1:13  缺证据摘记"));
        assertTrue(summary.contains("缺项 3 处"));
        assertFalse(summary.contains("https://"));
        assertFalse(summary.contains("Euler"));
    }

    @Test
    void allowsManualClaimsEvenWithoutParsedReferencesAndNeverClaimsTheyPassed() throws IOException {
        var index = BibliographyIndex.scanText("As shown in [7].");
        String manual = "手录:第2页\tEuler\t10.1234/Example\tp. 9\t定理 1 的假设还需比对\n"
                + "手录:第2页\tOther\t书目:ISBN 0000000000\t\t\n";
        String saved = SourceEvidence.parse(index, manual);
        assertEquals(saved, SourceEvidence.parse(index, SourceEvidence.template(index, saved)));
        String summary = SourceEvidence.report(index, saved);
        assertTrue(summary.contains("手录 2 项"));
        assertTrue(summary.contains("手录第 2 项  缺来源定位、证据摘记"));
        assertTrue(summary.contains("未识别到主稿正文引用"));
        assertTrue(summary.contains("待核"));
        assertFalse(summary.contains("通过"));
        assertFalse(summary.contains("第2页"));
        assertFalse(summary.contains("Example"));
        assertFalse(summary.contains("假设"));
    }

    @Test
    void comparesDoiAliasesAndKeepsIndependentLocationsForTheSameKey() throws IOException {
        var index = BibliographyIndex.scanText("\\cite{A,A,B}");
        String saved = SourceEvidence.parse(index, """
                L1:7 | A | doi:10.1234/item | pp. 3-4 | 已读定义
                L1:9 | A | 10.1234/item | p. 8 | 已读证明
                L1:11 | B | https://doi.org/10.1234/ITEM | p. 8 | 可能与前项相同
                """);
        String report = SourceEvidence.report(index, saved);
        assertTrue(report.contains("缺项 0 处，疑似重复来源 1 处"));
        assertTrue(report.contains("L1:11  不同键"));
        assertTrue(report.contains("待核"));
        assertFalse(report.contains("通过"));
    }

    @Test
    void splitClaimsRequireAnActualCitationKeyAndDistinctPositiveSuffixes() throws IOException {
        var index = BibliographyIndex.scanText("\\cite{Euler}");
        String row = "L1:7#2 | Euler | | | claim";
        for (String invalid : new String[]{row.replace("#2", "#0"), row.replace("#2", "#1"),
                row.replace("#2", "#02"), row.replace("#2", "#2#3"), row.replace("1:7", "2:7"),
                row.replace("Euler", "Other"), row + "\n" + row}) {
            assertThrows(IllegalArgumentException.class, () -> SourceEvidence.parse(index, invalid));
        }
    }

    @Test
    void rejectsUnknownPositionsBlankKeysAndUnintendedOverrides() throws IOException {
        var index = BibliographyIndex.scanText("\\cite{Euler}");
        String row = "L1:7 | Euler | 10.1234/example | p. 9 | 定理 1";
        for (String wrong : new String[]{"L1:7|Other|||", "L1:1|Euler|||", "手录:页||||", "手录:|Euler|||",
                "L1:7|Euler||", "手录:页|Euler|???||", row + "\n" + row, "# 请保留本行  第 2 版  绑定=different"}) {
            assertThrows(IllegalArgumentException.class, () -> SourceEvidence.parse(index, wrong));
        }
    }

    @Test
    void preservesMathematicalNotationPastedInTheLastColumn() throws IOException {
        var index = BibliographyIndex.scanText("\\cite{Risk-bounds}");
        String form = "L1:7\tRisk-bounds\t10.1234/abc\tProp. 1\t估计 |x| ≤ 1";
        String saved = SourceEvidence.parse(index, form);
        assertEquals(form + "\n", saved);
        assertEquals(saved, SourceEvidence.parse(index, SourceEvidence.template(index, saved)));
    }

    @Test
    void sensitiveInputNeverAppearsInErrorsOrAutomaticPrompts() throws IOException {
        var index = BibliographyIndex.scanText("\\cite{/home/researcher/private,sk-privatekey}");
        String template = SourceEvidence.template(index, "");
        assertFalse(template.contains("private"));
        assertTrue(template.contains("L1:7 | 键_1"));
        assertEquals("", SourceEvidence.parse(index, template));
        for (String source : new String[]{"file:///F:/private", "https://name:private@example.org/",
                "https://example.org/?token=private", "C:\\private", "https://example.org/\u202eprivate"}) {
            var error = assertThrows(IllegalArgumentException.class,
                    () -> SourceEvidence.parse(index, "手录:第1页|Euler|" + source + "|p. 2|说明"));
            assertFalse(error.getMessage().contains("private"));
        }
    }
}
