package com.xenoamess.cyan_potion.laevateinn.notebook;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook.Draft;
import com.xenoamess.cyan_potion.laevateinn.texdesk.TexDesk;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class MathDraftSourceTest {
    @TempDir Path home;

    @Test
    void commonMathGlyphsReachTheTexEditorAndRemainSearchablePlainText() throws IOException {
        var book = new Notebook(home, home.resolve("profile"));
        String id = book.start(book.topics().add("Bound", "How large?").id(), "").id();
        var draft = new Draft("The α bound", "∀ x ∈ X, α ≤ x.\nLiteral $x_y$ and \\input{ignored}.");
        book.saveDraft(id, 0, draft.title(), draft.body());
        String source = book.store().readVersion(id, 1);
        String editor = TexDesk.template(book, id, 1, home, home.resolve("profile"));
        assertTrue(editor.endsWith(source));
        String receipt = TexDesk.save(book, id, 1, home, home.resolve("profile"),
                editor.replace("α ≤ x.", "α ≤ x + 1."));
        assertTrue(receipt.contains("本地 Git"), receipt);
        assertTrue(source.contains("\\DeclareUnicodeCharacter{03B1}{\\ensuremath{\\alpha}}"));
        assertEquals(source.indexOf("{03B1}"), source.lastIndexOf("{03B1}"));
        assertTrue(source.contains("\\DeclareUnicodeCharacter{2200}{\\ensuremath{\\forall}}"));
        assertTrue(source.contains("\\DeclareUnicodeCharacter{2264}{\\ensuremath{\\leq}}"));
        assertFalse(source.contains("\\sum"));
        assertTrue(source.contains("∀ x ∈ X, α ≤ x."));
        assertTrue(source.contains("\\$x\\_y\\$"));
        assertFalse(source.contains("\\input"));
        assertEquals(draft, book.draft(id, 1).orElseThrow());
        assertTrue(DraftSource.read(source.replace("\\leq", "\\geq")).isEmpty());
        assertTrue(DraftSource.read(source.replace("\\alpha", "\\input{bad}")).isEmpty());
    }

    @Test
    void verifiedWindowsArchiveAndLegacyUnicodeNotesCanBeReopenedWithoutRewritingHistory()
            throws IOException {
        var book = new Notebook(home, home.resolve("profile"));
        String id = book.start(book.topics().add("Question", "Example").id(), "").id();
        String before = "\uFEFF" + DraftSource.write(new Draft("Bound", "x < 2\nNext."))
                .replace("x < 2", "x ≤ 2").replace("\n", "\r\n");
        book.store().saveDraft(id, 0, before, null);
        assertEquals(new Draft("Bound", "x ≤ 2\r\nNext."), book.draft(id, 1).orElseThrow());
        assertTrue(DraftSource.read(before.replace("\\date{}", "\\input{unexpected}")).isEmpty());
        book.saveDraft(id, 1, "Bound", "x ≤ 3\r\nNext.");
        assertEquals(before, book.store().readVersion(id, 1));
        assertEquals("x ≤ 3\r\nNext.", book.draft(id, 2).orElseThrow().body());
    }
}
