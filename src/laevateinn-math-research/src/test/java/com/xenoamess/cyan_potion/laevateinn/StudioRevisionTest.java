package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook.Draft;
import com.xenoamess.cyan_potion.laevateinn.notebook.RevisionRecovery;
import com.xenoamess.cyan_potion.laevateinn.texbuild.TexCompiler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.lwjgl.glfw.GLFW.*;

@Timeout(150)
class StudioRevisionTest {
    private static final Draft ORIGINAL = new Draft("Paths", "First.\n\nOld.\n\nLast.");
    private static final Draft CANDIDATE = new Draft("Finite paths", "First.\n\nA private observation.\n\nLast.");
    private ResearchSession room;
    private String id, initial, caption;
    private Path head;
    private String prior;

    @BeforeEach void open(@TempDir Path home) throws IOException {
        room = new ResearchSession(home, home.resolve("profile"), false);
        room.nativeEditor();
        var local = room.editor;
        room.editor = (title, text, accept) -> {
            initial = text;
            caption = title;
            local.request(title, text, accept);
        };
        room.nativeCapture(() -> fail("Private comparison must remain masked"));
        var book = room.notebook;
        var paper = book.start(book.topics().add("Paths", "How long?").id(), "stable");
        id = paper.id();
        book.saveDraft(id, ORIGINAL.title(), ORIGINAL.body());
        RevisionRecovery.save(book, id, 1, room.profile, CANDIDATE);
        head = paper.directory().resolve(".git/refs/heads/master");
        prior = Files.readString(head);
        click("library");
        click("book_0");
        click("paper_tools");
        click("manuscript");
        assertTrue(room.manuscriptTools);
        click("compile_article");
    }

    @AfterEach void close() { if (room != null) room.close(); }

    private ObjectNode point(String id) {
        var control = room.state().path("controls").valueStream()
                .filter(c -> id.equals(c.path("id").asText())).findFirst().orElseThrow(() -> new AssertionError(id));
        return JSON.createObjectNode().put("x", control.path("x").asInt()).put("y", control.path("y").asInt());
    }

    private void click(String id) {
        assertTrue(room.input("ui_click", point(id)).path("ok").asBoolean(), () -> room.message);
    }

    private void choose(int index) {
        click("form_confirm");
        click("choice_" + index);
    }

    private void unchanged() throws IOException {
        assertEquals(prior, Files.readString(head));
        assertEquals(1, room.notebook.store().open(id).versions().size());
        assertEquals(ORIGINAL, room.notebook.draft(id).orElseThrow());
        assertFalse(room.researchInProgress());
    }

    @Test void acceptRejectUndoAndManualChangesNeedAnExplicitFinalCompilation() throws Exception {
        assumeTrue(TexCompiler.available(), "Local pdfLaTeX required");
        var run = room.run;
        byte[] mask = room.screenshot();
        var third = point("choice_2");
        assertThrows(IllegalArgumentException.class, () -> room.execute("ui_click", third));
        click("choice_2");
        assertEquals(CANDIDATE.title(), initial);
        assertTrue(caption.contains("标题"));
        choose(0);
        assertEquals("A private observation.", initial);
        assertTrue(caption.contains("Old."));
        assertFalse(room.state().toString().contains("private observation"));
        assertArrayEquals(mask, room.screenshot());
        room.chatKey(GLFW_KEY_A, GLFW_MOD_CONTROL);
        room.chatText("A corrected observation.");
        choose(3); // Undo the title while retaining manual edits on the next paragraph.
        assertEquals(CANDIDATE.title(), initial);
        choose(1);
        assertEquals("A corrected observation.", initial);
        choose(1);
        unchanged();
        click("choice_1"); // Undo the final choice.
        assertEquals("A corrected observation.", initial);
        choose(2);
        assertEquals("A corrected observation.", initial);
        choose(0);
        click("choice_0");
        assertTrue(caption.contains("核对全文"));
        assertEquals("Paths\nFirst.\n\nA corrected observation.\n\nLast.", initial);
        unchanged();
        room.chatKey(GLFW_KEY_END, GLFW_MOD_CONTROL);
        room.chatText(" Checked.");
        click("form_confirm");
        while (room.researchInProgress()) {
            room.tick();
            Thread.sleep(10);
        }
        assertEquals(2, room.edition, () -> room.message);
        assertTrue(room.notebook.articleBuildVerified(id, 2));
        assertEquals(ORIGINAL, room.notebook.draft(id, 1).orElseThrow());
        assertEquals(new Draft("Paths", "First.\n\nA corrected observation.\n\nLast. Checked."),
                room.notebook.draft(id, 2).orElseThrow());
        assertEquals(run, room.notebook.run(id).orElseThrow());
    }

    @Test void aReplacementBeforeFinalConfirmationLeavesOnlyACopyOfThePlayersEdits() throws Exception {
        click("choice_2");
        choose(0);
        choose(1);
        click("choice_0");
        assertEquals("Finite paths\n" + ORIGINAL.body(), initial);
        room.chatKey(GLFW_KEY_END, GLFW_MOD_CONTROL);
        room.chatText(" Personal edit.");
        var newer = new Draft("New proposal", "Newer text.");
        RevisionRecovery.save(room.notebook, id, 1, room.profile, newer);
        click("form_confirm");
        assertTrue(caption.contains("未保存"));
        assertTrue(initial.endsWith("Personal edit."));
        click("form_confirm");
        unchanged();
        assertEquals(newer, RevisionRecovery.load(room.notebook, id, 1, room.profile).orElseThrow());
        click("compile_article");
        click("choice_1");
        assertEquals("New proposal\nNewer text.", initial);
    }

    @Test void cancelDiscardsOnlyTheLocalChoicesAndNewEditionsBlockStaleReview() throws Exception {
        click("choice_2");
        choose(0);
        click("form_cancel");
        unchanged();
        assertEquals(CANDIDATE, RevisionRecovery.load(room.notebook, id, 1, room.profile).orElseThrow());
        click("compile_article");
        click("choice_2");
        choose(0);
        choose(0);
        room.notebook.saveDraft(id, 1, "Newer", "Already saved.");
        click("choice_0");
        assertTrue(caption.contains("未保存"));
        assertFalse(room.researchInProgress());
        assertEquals(2, room.notebook.store().open(id).versions().size());
        assertEquals("Newer", room.notebook.draft(id).orElseThrow().title());
    }
}
