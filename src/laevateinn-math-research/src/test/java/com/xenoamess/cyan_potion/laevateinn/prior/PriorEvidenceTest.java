package com.xenoamess.cyan_potion.laevateinn.prior;

import org.junit.jupiter.api.Test;

import java.util.List;

import static com.xenoamess.cyan_potion.laevateinn.prior.PriorEvidence.*;
import static org.junit.jupiter.api.Assertions.*;

class PriorEvidenceTest {
    @Test void blankAndPartiallyFilledFormsRoundTrip() {
        String blank = template(List.of());
        assertEquals(List.of(), parse(blank));
        var entries = parse(blank.replace("题名=", "题名= Some trees ").replace("来源=", "来源=10.1234/TREE"));
        assertEquals(List.of(new Entry("Some trees", "10.1234/TREE", "", "", "", "待核")), entries);
        assertEquals(entries, parse(template(entries).replace("\n", "\r\n")));
    }

    @Test void acceptsSeveralLocationsWithoutConfusingEqualsOrHashesInValues() {
        String form = """
                题名=Trees
                来源=https://doi.org/10.1234/TREE
                定位=Theorem 1
                范围=n = 3
                差异=允许 n ≥ 4
                关系=部分重合
                ---
                题名=Trees
                来源=doi:10.1234/tree
                定位=Theorem 2
                关系=不同
                ---
                # 只保存来源
                题名=Triangles
                来源=https://example.org/view?a=1&b=2#proof
                """;
        var entries = parse(form);
        assertEquals(3, entries.size());
        assertEquals("n = 3", entries.getFirst().scope());
        assertEquals("https://example.org/view?a=1&b=2#proof", entries.getLast().source());
        assertEquals(entries, parse(template(entries)));
        assertThrows(IllegalArgumentException.class, () -> parse(form.replace("Theorem 2", "Theorem 1")));
    }

    @Test void indexesEachDocumentWithoutDroppingTheSuppliedVersion() {
        assertEquals(key("10.1234/A(B)"), key("https://dx.doi.org/10.1234/a%28b%29#page=1"));
        assertEquals(key("arXiv:2301.12345v3"), key("https://arxiv.org/pdf/2301.12345.pdf"));
        assertEquals(key("math/0401001"), key("https://arxiv.org/abs/math/0401001v2"));
        var input = "题名=Sequences\n来源=arXiv:2301.12345v3";
        assertEquals("arXiv:2301.12345v3", parse(input).getFirst().source());
        assertEquals("https://example.org/A?a=1", key("HTTPS://EXAMPLE.ORG:443/A?a=1#x"));
        assertNotEquals(key("https://example.org/A?a=1"), key("https://example.org/a?a=1"));
        assertNotEquals(key("https://example.org/A?a=1"), key("https://example.org/A?a=2"));
    }

    @Test void indexesLongPublicUrlsUsingTheEntirePathAndQuery() {
        String path = "/journal/" + "volume/".repeat(400) + "paper?edition=";
        String url = "HTTPS://JOURNAL.EXAMPLE.ORG:443" + path;
        assertEquals("https://journal.example.org" + path + "1", key(url + "1#proof"));
        assertNotEquals(key(url + "1"), key(url + "2"));
        assertThrows(IllegalArgumentException.class, () -> key("https://user@journal.example.org" + path));
        assertThrows(IllegalArgumentException.class, () -> key(url + "1\u202E"));
    }

    @Test void unknownRevisionsAreFlaggedAndOnlySameVersionLocatorsCanConflict() {
        var rows = parse("""
                题名=Paths
                来源=math/0401001
                定位=Lemma 1
                关系=已覆盖
                ---
                题名=Paths
                来源=https://arxiv.org/abs/math/0401001v2
                定位=Lemma 1
                关系=不同
                ---
                题名=Paths
                来源=math/0401001V2
                定位=lemma  1
                关系=部分重合
                """);
        String report = PriorComparison.report(rows);
        assertTrue(report.contains("编号未指定版本"));
        assertFalse(report.contains("与 #1 同处"));
        assertTrue(report.contains("与 #2 同处的标记冲突"));
    }

    @Test void rejectsMalformedOrAmbiguousEntriesAsAWhole() {
        String first = "题名=Graphs\n来源=10.1234/A\n";
        for (String bad : List.of("题名=Other", "来源=10.5678/b", "结论=true", "书目", "关系=通过",
                "---\n题名=missing", "---\n来源=10.1111/test", "---\n范围=unknown", "---\n题名=\u00a0\n来源=10.1234/test",
                "差异=line\u2028break", "定位=隐藏\u202E字符", "范围=X\u0000Y", "定位=" + "x".repeat(257) + "\u202E")) {
            assertThrows(IllegalArgumentException.class, () -> parse(first + bad), bad);
        }
    }

    @Test void longIdentifiersRetainTheirFullIdentityAndValidateTheLastCharacter() {
        String doi = "10.1234/" + "a".repeat(2048);
        assertEquals(key(doi), key("https://doi.org/" + doi));
        assertNotEquals(key(doi + "x"), key(doi + "y"));
        assertThrows(IllegalArgumentException.class, () -> key(doi + "?"));
        String version = "v" + "1".repeat(2048);
        var entry = parse("题名=Prior\n来源=arXiv:2301.12345" + version).getFirst();
        assertEquals(version, entry.version());
        assertThrows(IllegalArgumentException.class, () -> key(entry.source() + "x"));
    }

    @Test void refusesCredentialsAndInvalidSourceFormatsWithoutEchoingInput() {
        for (String bad : List.of("file:///test", "http://example.org", "https://abc:secret@example.org/",
                "https://example.org/invalid url", "https://example.org:99999/", "https:///path",
                "https://doi.org/2101.00001", "https://arxiv.org/abs/10.1234/Test", "https://doi.org/missing",
                "arXiv:2413.12345", "arXiv:2401.12345v0", "10.1234/", "10.1234/a b")) {
            var error = assertThrows(IllegalArgumentException.class, () -> key(bad), bad);
            assertFalse(error.getMessage().contains(bad));
        }
    }

    @Test void largeSheetsExpandMissingFieldsAndStillCheckTheLastEntry() {
        String row = "题名=Graphs\n来源=10.1234/A\n定位=";
        var form = new StringBuilder();
        for (int i = 0; i < 150; i++) form.append(row).append(i).append("\n---\n");
        String compact = form.toString().replace("来源=", "范围=" + "x".repeat(1024) + "\n来源=");
        assertTrue(compact.length() > 131_072);
        var entries = parse(compact);
        assertEquals(150, entries.size());
        assertEquals(entries, parse(template(entries)));
        assertThrows(IllegalArgumentException.class, () -> parse(compact + row + "149"));
        assertThrows(IllegalArgumentException.class, () -> parse(compact + row + "150\n关系=通过"));
    }
}
