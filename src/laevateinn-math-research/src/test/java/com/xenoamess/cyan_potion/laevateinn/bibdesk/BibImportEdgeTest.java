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
