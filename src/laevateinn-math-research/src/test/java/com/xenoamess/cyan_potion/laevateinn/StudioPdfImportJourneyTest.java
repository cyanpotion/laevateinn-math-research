package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.function.Consumer;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.glfw.GLFW.*;

/** Headless shelf journey. Only the OS picker is substituted, all imported documents are local test PDFs. */
final class StudioPdfImportJourneyTest {
    @TempDir Path root;
    private final ArrayDeque<Consumer<Path>> replies = new ArrayDeque<>();

    private ResearchSession open() throws IOException {
        var room = new ResearchSession(root.resolve("game"), root.resolve("profile"), false);
        room.nativeEditor();
        room.pdfChooser = replies::add;
        room.nativeCapture(() -> fail("A private PDF path must not reach the framebuffer capture"));
        return room;
    }

    @Test void theEditablePathSurvivesPickerCancellationAndOnlyConfirmationArchivesTheChosenBytes() throws Exception {
        byte[] first = PaperPdf.draft("First", "The first manuscript.");
        byte[] revised = PaperPdf.draft("Second", "The revised manuscript.");
        Path folder = Files.createDirectory(root.resolve("资料 (第 1 组)"));
        Path source = Files.write(folder.resolve("私有稿件 Læ（初版）.pdf"), first);
        Path revision = Files.write(folder.resolve("私有稿件 Læ（初版） 修订.pdf"), revised);
        String id;
        try (var room = open()) {
            click(room, "library");
            desktopOnly(room, "import");
            click(room, "import");
            assertTrue(room.formOpen());
            byte[] mask = room.screenshot();
            assertTrue(mask.length > 0);
            desktopOnly(room, "form_choose_pdf");
            assertTrue(replies.isEmpty());
            click(room, "form_choose_pdf");
            replies.remove().accept(source);
            assertFalse(visible(room, "form_confirm"));
            room.tick();
            assertTrue(visible(room, "form_confirm"));
            assertTrue(room.notebook.store().list().isEmpty());

            // Edit only the filename suffix. The rest of the path must come from the picker.
            room.chatKey(GLFW_KEY_END, GLFW_MOD_CONTROL);
            for (int i = 0; i < ".pdf".length(); i++) room.chatKey(GLFW_KEY_LEFT, 0);
            room.chatText(" 修订");
            click(room, "form_choose_pdf");
            room.chatKey(GLFW_KEY_ENTER, GLFW_MOD_CONTROL);
            assertTrue(room.formOpen());
            replies.remove().accept(null);
            room.tick();
            desktopOnly(room, "form_confirm");
            assertArrayEquals(mask, room.screenshot());
            assertFalse(room.state().toString().contains("私有稿件"));
            assertFalse(room.message.contains(root.toString()));
            assertTrue(room.notebook.store().list().isEmpty());

            click(room, "form_confirm");
            assertFalse(room.formOpen());
            assertEquals(ResearchSession.Screen.DESK, room.screen, () -> room.message);
            assertEquals(Notebook.Kind.IMPORTED, room.kind);
            assertEquals("私有稿件 Læ（初版） 修订", room.paper.title());
            assertEquals(1, room.notebook.store().list().size());
            id = room.paper.id();
            Path archive = room.notebook.store().pdf(id, 1).orElseThrow();
            assertFalse(Files.isSameFile(revision, archive));
            assertArrayEquals(revised, Files.readAllBytes(archive));
            assertArrayEquals(first, Files.readAllBytes(source));
            assertArrayEquals(revised, Files.readAllBytes(revision));
        }

        Files.move(revision, root.resolve("moved.pdf"));
        try (var room = open()) {
            click(room, "library", "book_0");
            assertEquals(id, room.paper.id());
            assertEquals(Notebook.Kind.IMPORTED, room.kind);
            assertEquals(1, room.edition);
            assertNotNull(room.pdf);
            assertFalse(visible(room, "edit"));
            assertArrayEquals(revised, Files.readAllBytes(room.notebook.store().pdf(id, 1).orElseThrow()));
            assertTrue(replies.isEmpty());
        }
    }

    @Test void movingASelectedPdfBeforeConfirmationExplainsHowToRetryWithoutExposingItsPath() throws Exception {
        byte[] original = PaperPdf.draft("Private", "Kept outside the shelf until confirmed.");
        Path source = Files.write(root.resolve("private-draft.pdf"), original);
        try (var room = open()) {
            click(room, "library", "import", "form_choose_pdf");
            replies.remove().accept(source);
            room.tick();
            Path moved = Files.move(source, root.resolve("renamed.pdf"));
            click(room, "form_confirm");
            assertEquals(ResearchSession.Screen.LIBRARY, room.screen);
            assertTrue(room.notebook.store().list().isEmpty());
            assertTrue(room.message.contains("PDF") && room.message.contains("重新选择"), () -> room.message);
            assertFalse(room.state().toString().contains("private-draft"));
            assertFalse(room.message.contains(root.toString()));
            click(room, "import", "form_choose_pdf");
            replies.remove().accept(moved);
            room.tick();
            click(room, "form_confirm");
            assertEquals(1, room.notebook.store().list().size());
            assertArrayEquals(original, Files.readAllBytes(room.notebook.store().pdf(room.paper.id(), 1).orElseThrow()));
        }
    }

    @Test void latePickerCannotReleaseOrReplaceANewerPendingSelection() throws Exception {
        Path discarded = Files.write(root.resolve("已取消 (1).pdf"), PaperPdf.draft("Old", "Old source."));
        byte[] expected = PaperPdf.draft("Selected", "New source.");
        Path selected = Files.write(root.resolve("新文档 (2).PDF"), expected);
        try (var room = open()) {
            click(room, "library", "import", "form_choose_pdf");
            var previous = replies.remove();
            click(room, "form_cancel", "import", "form_choose_pdf");
            var current = replies.remove();
            Thread.startVirtualThread(() -> previous.accept(discarded)).join();
            room.tick();
            assertFalse(visible(room, "form_choose_pdf"));
            assertFalse(visible(room, "form_confirm"));
            current.accept(selected);
            previous.accept(discarded);
            room.tick();
            assertTrue(visible(room, "form_confirm"));
            assertTrue(room.notebook.store().list().isEmpty());
            click(room, "form_confirm");
            assertArrayEquals(expected, Files.readAllBytes(room.notebook.store().pdf(room.paper.id(), 1).orElseThrow()));
        }
    }

    @Test void queuedResultsFromADiscardedImportCannotPopulateTheReopenedForm() throws Exception {
        Path late = Files.write(root.resolve("late.pdf"), PaperPdf.draft("Late", "An earlier selection."));
        try (var room = open()) {
            click(room, "library", "import", "form_choose_pdf");
            replies.remove().accept(late);
            click(room, "form_cancel", "import");
            room.tick();
            assertTrue(room.formOpen());
            assertFalse(visible(room, "form_confirm"));
            click(room, "form_choose_pdf");
            replies.remove().accept(late);
            room.tick();
            assertTrue(visible(room, "form_confirm"));
            click(room, "form_cancel");
            assertTrue(room.formOpen());
            click(room, "form_cancel");
            assertFalse(room.formOpen());
            assertEquals(ResearchSession.Screen.LIBRARY, room.screen);
            assertTrue(room.notebook.store().list().isEmpty());
        }
    }

    private static boolean visible(ResearchSession room, String id) {
        return room.state().path("controls").valueStream().anyMatch(c -> id.equals(c.path("id").asText()));
    }

    private static ObjectNode point(ResearchSession room, String id) {
        var button = room.state().path("controls").valueStream()
                .filter(c -> id.equals(c.path("id").asText())).findFirst()
                .orElseThrow(() -> new AssertionError("Missing control " + id));
        if (id.equals("import") || id.startsWith("form_")) assertTrue(button.path("nativeOnly").asBoolean(), id);
        return JSON.createObjectNode().put("x", button.path("x").asInt()).put("y", button.path("y").asInt());
    }

    private static void desktopOnly(ResearchSession room, String id) {
        var at = point(room, id);
        assertThrows(IllegalArgumentException.class, () -> room.execute("press", JSON.createObjectNode().put("id", id)));
        assertThrows(IllegalArgumentException.class, () -> room.execute("ui_click", at));
    }

    private static void click(ResearchSession room, String... ids) {
        for (String id : ids) {
            var at = point(room, id);
            assertTrue(room.input("ui_click", at).path("ok").asBoolean(), () -> id + " " + room.message);
            room.nativeRelease(at.get("x").intValue(), at.get("y").intValue());
        }
    }
}
