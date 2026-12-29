package com.xenoamess.cyan_potion.laevateinn.bibdesk;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

final class BibImportEdgeTest {
    @TempDir Path home;

    private String save(String text) throws IOException {
        return BibDesk.save(null, "", 0, home, home, text);
    }

    @Test void lateBibtexKeyConflictRejectsTheEntireBatchWithBothOriginalLines() throws IOException {
        var library = new LocalLibrary(home);
        library.add(new BibText("@book{Base,title={Existing}}").parse());
        var file = home.resolve("bibdesk/library.bib");
        String before = Files.readString(file);
        var input = new StringBuilder();
        for (int i = 1; i <= 10_001; i++) {
            input.append("@book{Key").append(i).append(",title={Volume ").append(i).append("}}\r\n");
        }
        input.append("@book{key10001,title={private_detail}}");
        var records = new BibText(input.toString()).entries();
        var conflict = assertThrows(BibText.Invalid.class, () -> library.addBatch(records));
        assertTrue(conflict.getMessage().contains("Key10001（第 10001 行）  key10001（第 10002 行）"));
        assertFalse(conflict.getMessage().contains("private_detail"));
        assertEquals(before, Files.readString(file));
    }

    @Test void longDoiLinksKeepDistinctSuffixesAcrossBibTeXAndRisRoundTrips() throws IOException {
        String prefix = "10.1234/" + "chapter-".repeat(600);
        String title = "A study of " + "finite trees and ".repeat(150) + "paths";
        String bib = "@article{First,title={" + title + "},doi={https://doi.org/" + prefix
                + "A},url={https://example.invalid/?token=private}}";
        String ris = "TY  - JOUR\nTI  - Second\nDO  - https://dx.doi.org/" + prefix
                + "B\nUR  - file:///private\nER  -\n";
        assertTrue(save(bib).contains("新增 1 条"));
        assertTrue(save(ris).contains("新增 1 条"));
        var works = new LocalLibrary(home).read();
        assertEquals(title, works.get("First").fields().get("title"));
        assertEquals(List.of(prefix + "a", prefix + "b"),
                works.values().stream().map(work -> work.fields().get("doi")).toList());
        String exported = Files.readString(home.resolve("bibdesk/library.bib"));
        assertFalse(exported.contains("private"));
        assertEquals(List.copyOf(works.values()), new BibText(exported).parse());
        assertTrue(save(exported).contains("重复 2 条"));
    }

    @Test void longFieldsStillRejectPrivateOrUnsafeSuffixesBeforeSavingTheBatch() throws IOException {
        String prefix = "https://doi.org/10.1234/" + "volume-".repeat(600);
        for (String suffix : List.of("token=private", "file:private", "C:/private", "\\input", "?q=private",
                "#private", "https://example.invalid/")) {
            String result = save("@book{First,title={Valid}}\n@article{Second,title={Other},doi={"
                    + prefix + suffix + "}}");
            assertTrue(result.contains("未保存"), result);
            assertFalse(result.contains("private"));
            assertFalse(Files.exists(home.resolve("bibdesk/library.bib")));
        }
    }

    @Test void escapedLiteralsAndTrailingControlSpaceSurviveReopening() throws IOException {
        String input = "@book{Tree, title=\"A \\\"{o} and \\{X\\}\r\n  in {Y}\\ \", author={Demo}}";
        String result = save(input);
        assertTrue(result.contains("新增 1 条"), result);
        assertEquals("A \\\"{o} and \\{X\\} in {Y}\\ ",
                new LocalLibrary(home).read().get("Tree").fields().get("title"));
        assertTrue(save(input).contains("重复 1 条"));
    }

    @Test void emptyRepeatedFieldsDoNotResolveAmbiguousMetadataByOrder() throws IOException {
        for (String pair : List.of("title={},\r\nTitle={A}", "title={A},\r\nTITLE=\"\"",
                "title={A},author={Example},\r\nAuThOr={}")) {
            String result = save("@book{First,title={Valid}}\n@book{Second,\n" + pair + "}");
            assertTrue(result.contains("第 4 行") && result.contains("第 3 行") && result.contains("重复字段"), result);
            assertFalse(Files.exists(home.resolve("bibdesk/library.bib")));
        }
        assertTrue(save("@book{First,title={A},author={},note={},note={private}}").contains("新增 1 条"));
    }

    @Test void nonBreakingSpacesAloneAreNotTitles() throws IOException {
        assertTrue(save("@book{Empty,title={\u00a0\u202f}}").contains("未保存"));
        assertTrue(save("TY  - BOOK\nTI  - \u00a0\n      \u202f\nER  -").contains("未保存"));
        assertFalse(Files.exists(home.resolve("bibdesk/library.bib")));
    }

    @Test void indentedRisContinuationsRetainLocationsAndNeverCopyNotes() throws IOException {
        String first = "TY  - JOUR\r\nTI  - On \\{X\\}\r\n      and {Y}\r\n"
                + "AB  - hidden\r\n      private abstract\r\nDO  - 10.1234/One\r\nER  -\r\n";
        var entry = RisText.entries(first).getFirst();
        assertEquals(6, entry.doiLine());
        assertEquals("On \\{X\\} and {Y}", entry.work().fields().get("title"));
        assertFalse(entry.work().bib().contains("private"));
        assertEquals(entry.work(), RisText.entries(first.replace("\r\n      ", " ")).getFirst().work());
        String second = first.replace("/One", "/Two");
        assertTrue(save(first + second).contains("新增 2 条"));
        assertEquals(2, new LocalLibrary(home).read().size());
    }

    @Test void continuationCannotHideAConflictOrAnEditorCommand() throws IOException {
        for (String extra : List.of("      Other\nT1  - A", "      查看=Old",
                "      @book{Fake,title={Hidden}}", "      token=private", "Other")) {
            String result = save("TY  - BOOK\nTI  - A\n" + extra + "\nER  -");
            assertTrue(result.startsWith("未保存。RIS 第 "), result);
            assertFalse(result.contains("private"));
            assertFalse(Files.exists(home.resolve("bibdesk/library.bib")));
        }
    }

    @Test void tagLikeTextInAnIndentedNoteCannotBecomeAnAuthor() throws IOException {
        String input = "TY  - BOOK\nTI  - A\nN1  - Notes\n      AU  - Private\nER  -\n";
        String result = save(input);
        assertTrue(result.startsWith("未保存。RIS 第 4 行"), result);
        assertFalse(result.contains("Private"));
        assertFalse(Files.exists(home.resolve("bibdesk/library.bib")));
        String aligned = input.replace("      AU", "AU").indent(6);
        assertEquals("Private", RisText.entries(aligned).getFirst().work().fields().get("author"));
    }
}
