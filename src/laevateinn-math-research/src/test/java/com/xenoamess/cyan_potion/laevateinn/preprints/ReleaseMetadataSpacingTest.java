package com.xenoamess.cyan_potion.laevateinn.preprints;

import com.xenoamess.cyan_potion.laevateinn.identity.IdentityBook;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ReleaseMetadataSpacingTest {
    private static final String SPACE = "\u00a0\u2007\u202f";

    @Test void blankPastedFieldsAreIncompleteAndRecoverable() {
        var partial = ReleaseMetadata.parse("作者=Test, Alice\n英文题名=Trees\n摘要=Two vertices.\n"
                + "AI 披露=" + SPACE + "\n|" + SPACE + "\n日期=2026-03-01\n许可=cc-by-4.0");
        assertFalse(partial.complete());
        assertTrue(partial.summary().contains("待补充 AI 披露"));
        assertEquals(ReleaseMetadata.blank(), ReleaseMetadata.parse("作者=" + SPACE + "\n日期=" + SPACE
                + "\n许可=" + SPACE).form());
    }

    @Test void noteComparisonCollapsesUnicodeSpacesWithoutChangingThePublicFields() {
        var fields = ReleaseMetadata.parse("英文题名=On\u00a0trees\n摘要=Two\u202fvertices.");
        var draft = new Notebook.Draft("On trees", "Abstract\nTwo vertices.\nIntroduction");
        String comparison = DraftComparison.report(draft, fields);
        var empty = new Notebook.Draft("On trees", "Abstract\n" + SPACE + "\nIntroduction");
        assertTrue(DraftComparison.report(empty, fields).contains("摘要需人工定位"));
        assertTrue(comparison.contains("题名相符") && comparison.contains("摘要相符"), comparison);
        assertEquals("On\u00a0trees", fields.title());
        assertEquals("Two\u202fvertices.", fields.abstractText());
    }

    @Test void bylineAllowsCommaSpacingOnlyAndPreservesTheApprovedName(@TempDir Path home) throws IOException {
        Path profile = home.resolve("profile");
        Notebook book = new Notebook(home, profile);
        String id = book.start(book.topics().add("Trees", "How many edges?").id(), "stable").id();
        book.store().saveDraft(id, "First", PaperPdf.draft("Trees", "Two vertices."));
        var cards = new IdentityBook(profile);
        cards.save("别名=甲\n英文署名=Anne-Marie Éva Test");
        cards.save("别名=乙\n英文署名=Example,\u202fAlice");
        cards.bind(id, 1, "作者=甲\n作者=乙");
        String pasted = "Test\u2007,\u00a0Anne-Marie Éva";
        String form = PreprintDesk.template(book, id, 1, home, profile)
                .replace("本机账号=", "本机账号=local").replace("作者=", "作者=" + pasted + "\n作者=Example, Alice")
                .replace("英文题名=", "英文题名=Trees").replace("摘要=", "摘要=Two vertices.")
                .replace("AI 披露=", "AI 披露=Editing only.").replace("日期=", "日期=2026-03-01")
                .replace("许可=", "许可=cc-by-4.0");
        assertTrue(PreprintDesk.save(book, id, 1, home, profile, form).startsWith("已保存"));
        assertEquals(pasted, PreprintDesk.publication(book, id, 1, profile).metadata().authors().getFirst().name());
        for (String mismatch : List.of("Anne Marie Éva", "Anne-Marie Eva", "Anne-Marie  Éva")) {
            String edited = PreprintDesk.template(book, id, 1, home, profile)
                    .replaceFirst("作者=Test.*", "作者=Test, " + mismatch);
            assertTrue(PreprintDesk.save(book, id, 1, home, profile, edited).startsWith("已保存"));
            var rejected = assertThrows(IOException.class, () -> PreprintDesk.publication(book, id, 1, profile));
            assertTrue(rejected.getMessage().contains("正文署名"));
        }
    }

    @Test void trimOnlyFieldEdgesAndRejectBlankUnitsInsideAList() {
        var data = ReleaseMetadata.parse("作者=Test, Alice|" + SPACE + "|" + SPACE + "\n"
                + "英文题名=" + SPACE + "On\u00a0trees" + SPACE + "\n关键词=trees;" + SPACE + ";paths");
        assertEquals("On\u00a0trees", data.title());
        assertTrue(data.authors().getFirst().affiliation().isEmpty());
        assertTrue(data.authors().getFirst().orcid().isEmpty());
        assertEquals(List.of("trees", "paths"), data.keywords());
        assertEquals(data.form(), ReleaseMetadata.parse(data.form()).form());
        assertThrows(IllegalArgumentException.class, () -> ReleaseMetadata.parse("作者=Test, Alice|Lab;" + SPACE + ";Dept"));
        assertThrows(IllegalArgumentException.class, () -> ReleaseMetadata.parse("作者=Test," + SPACE + "|Lab"));
    }
}
