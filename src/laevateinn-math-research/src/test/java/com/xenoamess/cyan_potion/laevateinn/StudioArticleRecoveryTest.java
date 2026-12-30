package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.notebook.ArticleSource;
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

@Timeout(90)
final class StudioArticleRecoveryTest {
    private static final Draft ORIGINAL = new Draft("Paths", "An original observation.");
    private static final Draft CANDIDATE = new Draft("Path lengths", "A private revision of the observation.");
    @TempDir Path home;
    private ResearchSession room;
    private String id;
    private String initial, caption;

    @BeforeEach void prepare() throws IOException {
        room = new ResearchSession(home, home.resolve("profile"), false);
        room.nativeEditor();
        var editor = room.editor;
        room.editor = (title, text, accept) -> {
            caption = title;
            initial = text;
            editor.request(title, text, accept);
        };
        var book = room.notebook;
        id = book.start(book.topics().add("Paths", "How long is a path?").id(), "stable").id();
    }

    @AfterEach void close() {
        if (room != null) room.close();
    }

    private void open(boolean formal) throws IOException {
        var book = room.notebook;
        if (formal) {
            book.store().saveDraft(id, 0, ArticleSource.write(ORIGINAL.title(), ORIGINAL.body()), null);
        } else {
            book.saveDraft(id, 0, ORIGINAL.title(), ORIGINAL.body());
        }
        RevisionRecovery.save(book, id, 1, room.profile, CANDIDATE);
        click("library");
        click("book_0");
        assertEquals(formal, room.formalArticle);
        manuscript();
    }

    private void manuscript() {
        click("paper_tools");
        click("manuscript");
        assertTrue(room.manuscriptTools);
    }

    private ObjectNode point(String id) {
        var control = room.state().path("controls").valueStream()
                .filter(c -> id.equals(c.path("id").asText())).findFirst().orElseThrow();
        return JSON.createObjectNode().put("x", control.path("x").asInt()).put("y", control.path("y").asInt());
    }

    private void click(String id) {
        assertTrue(room.input("ui_click", point(id)).path("ok").asBoolean(), () -> room.message);
    }

    private void confirmAndWait() throws InterruptedException {
        click("form_confirm");
        while (room.researchInProgress()) {
            room.tick();
            Thread.sleep(10);
        }
    }

    private void unchanged() throws IOException {
        assertEquals(1, room.notebook.store().open(id).versions().size());
        assertEquals(ORIGINAL, room.notebook.draft(id).orElseThrow());
        assertEquals(room.run, room.notebook.run(id).orElseThrow());
    }

    @Test void localChoiceIsOptionalAndNeverExposesOrArchivesTheCandidate() throws Exception {
        open(true);
        click("edit");
        assertTrue(room.picker.showing());
        assertFalse(room.formOpen());
        byte[] mask = room.screenshot();
        var pick = point("choice_1");
        assertThrows(IllegalArgumentException.class, () -> room.execute("ui_click", pick));
        assertTrue(room.input("ui_key", JSON.createObjectNode().put("key", "ESCAPE")).path("ok").asBoolean());
        assertFalse(room.picker.showing());
        assertNull(initial);

        click("edit");
        assertTrue(room.input("ui_key", JSON.createObjectNode().put("key", "ENTER")).path("ok").asBoolean());
        assertEquals("Paths\nAn original observation.", initial);
        click("form_cancel");
        click("edit");
        click("choice_1");
        assertTrue(room.formOpen());
        assertEquals("Path lengths\nA private revision of the observation.", initial);
        assertTrue(caption.contains("待修稿"));
        assertFalse(room.state().toString().contains("private revision"));
        assertArrayEquals(mask, room.screenshot());
        click("form_cancel");
        assertEquals(CANDIDATE, RevisionRecovery.load(room.notebook, id, 1, room.profile).orElseThrow());
        unchanged();
    }

    @Test void onlyConfirmedCorrectionsBecomeANewEditionAfterSuccessfulCompilation() throws Exception {
        assumeTrue(TexCompiler.available(), "Local pdfLaTeX required");
        open(true);
        var run = room.run;
        click("edit");
        click("choice_1");
        room.chatKey(GLFW_KEY_END, GLFW_MOD_CONTROL);
        room.chatText(" Corrected.");
        unchanged();
        confirmAndWait();
        assertEquals(2, room.edition, () -> room.message);
        assertTrue(room.notebook.articleBuildVerified(id, 2));
        assertEquals(ORIGINAL, room.notebook.draft(id, 1).orElseThrow());
        assertEquals(new Draft(CANDIDATE.title(), CANDIDATE.body() + " Corrected."),
                room.notebook.draft(id, 2).orElseThrow());
        assertEquals(run, room.notebook.run(id).orElseThrow());
        manuscript();
        click("edit");
        assertFalse(room.picker.showing());
        assertTrue(initial.endsWith(" Corrected."));
    }

    @Test void failedPersonalEditHasPriorityEvenWhenReopeningTheFormalEditorFromNotes() throws Exception {
        open(false);
        click("edit");
        assertEquals("Paths\nAn original observation.", initial);
        click("form_cancel");
        click("compile_article");
        click("choice_1");
        room.chatKey(GLFW_KEY_A, GLFW_MOD_CONTROL);
        room.chatText("My incomplete edit");
        confirmAndWait();
        click("compile_article");
        assertFalse(room.picker.showing());
        assertEquals("My incomplete edit", initial);
        assertTrue(caption.contains("未保存"));
        assertEquals(CANDIDATE, RevisionRecovery.load(room.notebook, id, 1, room.profile).orElseThrow());
        unchanged();
    }

    @Test void onlyTheUnchangedFailedManuscriptHasALocalErrorJump() throws Exception {
        assumeTrue(TexCompiler.available(), "Local pdfLaTeX required");
        open(true);
        click("edit");
        click("choice_0");
        String prefix = "# Proof\nWe pair the terms.\n";
        String broken = "Pairing\n" + prefix + "Private $\\frac{1}$.";
        room.chatKey(GLFW_KEY_A, GLFW_MOD_CONTROL);
        room.chatText(broken);
        confirmAndWait();
        unchanged();
        assertTrue(room.message.contains("正文第 3 行") && room.message.contains("编辑正式稿"), () -> room.message);
        assertFalse(room.message.contains("Private") || room.message.contains(home.toString()));
        click("edit");
        assertEquals(broken, initial);
        assertFalse(room.state().toString().contains("Private"));
        var jump = point("form_article_error");
        assertThrows(IllegalArgumentException.class, () -> room.execute("ui_click", jump));
        room.chatKey(GLFW_KEY_HOME, GLFW_MOD_CONTROL);
        click("form_article_error");
        room.chatKey(GLFW_KEY_END, GLFW_MOD_SHIFT);
        String fixed = "One half is $\\frac{1}{2}$.";
        room.chatText(fixed);
        assertTrue(room.state().path("controls").valueStream()
                .noneMatch(c -> c.path("id").asText().equals("form_article_error")));
        confirmAndWait();
        assertEquals(2, room.edition, () -> room.message);
        assertEquals(new Draft("Pairing", prefix + fixed), room.notebook.draft(id, 2).orElseThrow());
        assertTrue(room.notebook.articleBuildVerified(id, 2));
    }

    @Test void damagedRecoveryStillOpensTheOriginalWithoutChangingEitherFile() throws IOException {
        open(true);
        Path file;
        try (var entries = Files.list(room.profile.resolve("revision-recovery"))) {
            file = entries.filter(p -> p.toString().endsWith(".bin")).findFirst().orElseThrow();
        }
        Files.writeString(file, "broken");
        click("edit");
        assertFalse(room.picker.showing());
        assertEquals("Paths\nAn original observation.", initial);
        assertTrue(caption.contains("无法读取"));
        assertFalse(caption.contains(home.toString()));
        assertEquals("broken", Files.readString(file));
        unchanged();
    }

    @Test void changedCandidateOrNewerEditionInvalidatesAnOpenChoice() throws IOException {
        open(true);
        click("edit");
        RevisionRecovery.save(room.notebook, id, 1, room.profile, new Draft("A different title", "Another revision."));
        click("choice_1");
        assertNull(initial);
        assertFalse(room.formOpen());
        unchanged();
        click("edit");
        room.notebook.store().saveDraft(id, 1, ArticleSource.write("Newer", "The next edition."), null);
        click("choice_1");
        assertNull(initial);
        assertFalse(room.formOpen());
        assertEquals("Newer", room.notebook.draft(id).orElseThrow().title());
    }
}
