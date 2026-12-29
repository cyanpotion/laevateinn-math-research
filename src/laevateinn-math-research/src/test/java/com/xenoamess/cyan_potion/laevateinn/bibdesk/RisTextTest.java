package com.xenoamess.cyan_potion.laevateinn.bibdesk;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

final class RisTextTest {
    @TempDir Path profile;

    private static final String PAPER = """
            TY  - JOUR
            AU  - Example, A.
            AU  - Sample, B.
            TI  - On small trees
            T2  - A Synthetic Journal
            PY  - 2026/01/31
            VL  - 5
            IS  - 3
            SP  - 12
            EP  - 15
            DO  - https://doi.org/10.1234/Sample
            ID  - private-identifier
            AB  - private abstract
            N1  - private notes
            UR  - https://example.invalid/private
            L1  - file:///private/paper.pdf
            ER  -
            """;
    private static final String CHAPTER = """
            TY  - CHAP
            T1  - A counting lemma
            T2  - Combinatorics
            A1  - Example, A.
            ED  - Demo, E.
            Y1  - 2025///
            PB  - Example Press
            ER  -
            """;

    private String submit(String input) throws IOException {
        String template = BibDesk.template(null, "", 0, profile, profile);
        assertTrue(template.contains("RIS"));
        return BibDesk.save(null, "", 0, profile, profile, template + input);
    }

    @Test void longRisBatchKeepsTheLastEntryAndFindsALaterDuplicate() throws IOException {
        var input = new StringBuilder();
        for (int i = 1; i <= 10_001; i++) {
            input.append("TY  - BOOK\nTI  - Volume ").append(i).append("\nER  -\n");
        }
        input.append("TY  - BOOK\nTI  - Volume 10001\nER  -\n");
        var entries = RisText.entries(input.toString());
        assertEquals(30_004, entries.getLast().line());
        assertEquals(entries.get(10_000).work(), entries.getLast().work());
        var result = new LocalLibrary(profile).addBatch(entries);
        assertTrue(result.contains("新增 10001 条，重复 1 条"), result);
        var restored = new LocalLibrary(profile).read();
        assertEquals(10_001, restored.size());
        assertEquals(entries.getLast().work(), restored.lastEntry().getValue());
    }

    @Test void windowsPasteSupportsSearchAndCitationAfterReopenWithoutPrivateData() throws IOException {
        String result = submit("\ufeff" + (PAPER + CHAPTER).replace("\n", "\r\n"));
        assertTrue(result.contains("新增 2 条"), result);
        var library = new LocalLibrary(profile).read();
        var journal = library.sequencedValues().getFirst();
        assertEquals("article", journal.type());
        assertEquals("Example, A. and Sample, B.", journal.fields().get("author"));
        assertEquals("A Synthetic Journal", journal.fields().get("journal"));
        assertEquals("2026", journal.fields().get("year"));
        assertEquals("12--15", journal.fields().get("pages"));
        assertEquals("10.1234/sample", journal.fields().get("doi"));
        assertTrue(journal.key().matches("ris[0-9a-f]{16}"));
        assertTrue(submit("查找=10.1234/sample").contains("On small trees"));
        assertTrue(submit("引用=" + journal.key()).contains("\\cite{" + journal.key() + "}"));
        var chapter = library.sequencedValues().getLast();
        assertEquals("incollection", chapter.type());
        assertEquals("Combinatorics", chapter.fields().get("booktitle"));
        assertEquals("Demo, E.", chapter.fields().get("editor"));
        assertEquals("2025", chapter.fields().get("year"));
        assertFalse(Files.readString(profile.resolve("bibdesk/library.bib")).contains("private"));
        assertTrue(submit(PAPER.replace("private", "other") + CHAPTER).contains("新增 0 条，重复 2 条"));
    }

    @Test void bibtexAndRisShareTheExistingDoiAndCitationKey() throws IOException {
        assertTrue(submit("@article{Initial,title={A},doi={10.1234/sample}}").contains("新增 1 条"));
        long start = BibDesk.template(null, "", 0, profile, profile).lines().count();
        String result = submit(PAPER);
        assertTrue(result.contains("新增 0 条") && result.contains("\\cite{Initial}"), result);
        assertTrue(result.contains("DOI 第 " + (start + 11) + " 行"), result);
        assertTrue(result.contains("书目信息有差异"), result);
        assertFalse(result.contains("On small trees"), result);
        assertEquals(List.of("Initial"), List.copyOf(new LocalLibrary(profile).read().keySet()));
    }

    @Test void visuallySimilarDoiNeverReplacesOrAliasesOriginalAndBothRowsAreLocated() throws IOException {
        assertTrue(submit("\ufeff@article{Initial,title={Original},doi={10.1234/sample}}").contains("新增 1 条"));
        long start = BibDesk.template(null, "", 0, profile, profile).lines().count();
        String result = submit(PAPER.replace("/Sample", "/Sample.").replace("\n", "\r\n")
                + PAPER.replace("/Sample", "/Ｓample"));
        assertTrue(result.contains("新增 2 条，重复 0 条"), result);
        assertTrue(result.contains("DOI 第 " + (start + 11) + " 行"), result);
        assertTrue(result.contains("DOI 第 " + (start + PAPER.lines().count() + 11) + " 行"), result);
        assertTrue(result.contains("Initial（已有条目） 的 DOI 近似"), result);
        assertFalse(result.contains("On small trees"), result);
        var stored = new LocalLibrary(profile).read();
        assertEquals("Original", stored.get("Initial").fields().get("title"));
        assertEquals(List.of("10.1234/sample", "10.1234/sample.", "10.1234/ｓample"),
                stored.values().stream().map(work -> work.fields().get("doi")).toList());
        byte[] before = Files.readAllBytes(profile.resolve("bibdesk/library.bib"));
        var key = stored.sequencedKeySet().getLast();
        long refreshed = BibDesk.template(null, "", 0, profile, profile).lines().count();
        String conflict = submit("@book{Fresh,title={Other}}\n\ufeff@article{\n" + key + ",title={Replacement}}");
        assertTrue(conflict.contains(key + "（第 " + (refreshed + 3) + " 行）"), conflict);
        assertArrayEquals(before, Files.readAllBytes(profile.resolve("bibdesk/library.bib")));
    }

    @Test void invalidSecondRecordRejectsTheWholeBatchWithoutLeakingOrOverwriting() throws IOException {
        submit("@book{Old,title={Existing}}");
        Path file = profile.resolve("bibdesk/library.bib");
        byte[] before = Files.readAllBytes(file);
        for (String bad : List.of(
                CHAPTER.replace("ER  -", ""),
                CHAPTER.replace("CHAP", "PRIVATE"),
                CHAPTER.replace("T1", "AB"),
                CHAPTER.replace("A counting lemma", "C:/PRIVATE/data"),
                CHAPTER.replace("A counting lemma", "PRIVATE},author={Secret"),
                CHAPTER.replace("A counting lemma", "token=PRIVATE"),
                CHAPTER.replace("A counting lemma", "PRIVATE\nTI  - Another"),
                CHAPTER + "查看=Old",
                CHAPTER + "@book{Inject,title={PRIVATE}}")) {
            String result = submit(PAPER + bad);
            assertTrue(result.startsWith("未保存。RIS 第 "), result);
            assertFalse(result.contains("PRIVATE"));
            assertArrayEquals(before, Files.readAllBytes(file));
        }
    }
}
