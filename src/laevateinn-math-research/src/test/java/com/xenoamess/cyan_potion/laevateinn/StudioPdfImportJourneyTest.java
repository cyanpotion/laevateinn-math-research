package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.window.PdfFilePicker;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.List;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.glfw.GLFW.*;

/** Headless shelf journey. Only the OS picker is substituted, all imported documents are local test PDFs. */
final class StudioPdfImportJourneyTest {
    @TempDir Path root;
    private final ArrayDeque<PdfFilePicker.FilesReply> replies = new ArrayDeque<>();

    private ResearchSession open() throws IOException {
        var room = new ResearchSession(root.resolve("game"), root.resolve("profile"), false);
        room.nativeEditor();
        room.pdfImportChooser = replies::add;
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
            replies.remove().complete(List.of(source), "");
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
            replies.remove().complete(List.of(), "");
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
            replies.remove().complete(List.of(source), "");
            room.tick();
            Path moved = Files.move(source, root.resolve("renamed.pdf"));
            click(room, "form_confirm");
            assertEquals(ResearchSession.Screen.LIBRARY, room.screen);
            assertTrue(room.notebook.store().list().isEmpty());
            assertTrue(room.message.contains("PDF") && room.message.contains("重新选择"), () -> room.message);
            assertFalse(room.state().toString().contains("private-draft"));
            assertFalse(room.message.contains(root.toString()));
            click(room, "import", "form_choose_pdf");
            replies.remove().complete(List.of(moved), "");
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
            Thread.startVirtualThread(() -> previous.complete(List.of(discarded), "")).join();
            room.tick();
            assertFalse(visible(room, "form_choose_pdf"));
            assertFalse(visible(room, "form_confirm"));
            current.complete(List.of(selected), "");
            previous.complete(List.of(discarded), "");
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
            replies.remove().complete(List.of(late), "");
            click(room, "form_cancel", "import");
            room.tick();
            assertTrue(room.formOpen());
            assertFalse(visible(room, "form_confirm"));
            click(room, "form_choose_pdf");
            replies.remove().complete(List.of(late), "");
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

    @Test @Timeout(45)
    void multiSelectionSkipsUnreadableAndDuplicatePathsAndKeepsSameNameBooksSeparate() throws Exception {
        byte[] a = PaperPdf.draft("A", "First source");
        byte[] b = PaperPdf.draft("B", "Second source");
        Path first = Files.write(root.resolve("同名 论文.PdF"), a);
        Path second = Files.write(Files.createDirectory(root.resolve("另一个文件夹")).resolve(first.getFileName()), b);
        Path broken = Files.writeString(root.resolve("损坏.pdf"), "not a PDF");
        try (var room = open()) {
            click(room, "library");
            assertFalse(visible(room, "check_library"));
            assertFalse(visible(room, "legacy_import"));
            click(room, "import");
            desktopOnly(room, "legacy_import");
            click(room, "form_choose_pdf");
            assertFalse(visible(room, "legacy_import"));
            assertFalse(visible(room, "form_confirm"));
            replies.remove().complete(List.of(first, broken, second, first), "");
            room.tick();
            assertFalse(visible(room, "legacy_import"));
            assertTrue(room.notebook.store().list().isEmpty());
            assertFalse(room.state().toString().contains("另一个文件夹"));
            click(room, "form_choose_pdf");
            replies.remove().complete(List.of(), "");
            room.tick();
            click(room, "form_confirm");
            awaitImports(room);
            assertEquals(ResearchSession.Screen.LIBRARY, room.screen);
            assertEquals(2, room.papers.size(), room.message);
            assertEquals(List.of(Notebook.Kind.IMPORTED, Notebook.Kind.IMPORTED), room.kinds);
            assertTrue(room.message.contains("已导入 2") && room.message.contains("跳过 2"), room.message);
            assertFalse(room.message.contains("损坏"));
            assertFalse(room.message.contains(root.toString()));
            assertArrayEquals(a, Files.readAllBytes(first));
            assertArrayEquals(b, Files.readAllBytes(second));
            assertEquals("not a PDF", Files.readString(broken));
            assertNotEquals(room.papers.get(0).id(), room.papers.get(1).id());
        }
        Files.delete(first);
        Files.delete(second);
        try (var room = open()) {
            click(room, "library");
            assertEquals(2, room.papers.size());
            var firstPdf = room.notebook.store().pdf(room.papers.get(0).id(), 1).orElseThrow();
            var secondPdf = room.notebook.store().pdf(room.papers.get(1).id(), 1).orElseThrow();
            boolean firstIsA = java.util.Arrays.equals(a, Files.readAllBytes(firstPdf));
            assertArrayEquals(firstIsA ? a : b, Files.readAllBytes(firstPdf));
            assertArrayEquals(firstIsA ? b : a, Files.readAllBytes(secondPdf));
            click(room, "book_0");
            assertEquals(Notebook.Kind.IMPORTED, room.kind);
            assertFalse(visible(room, "edit"));
        }
    }

    @Test @Timeout(45)
    void pastedLinesAndAnAllInvalidBatchStayOnShelfAndCanBeCorrected() throws Exception {
        Path valid = Files.write(root.resolve("a test.pdf"), PaperPdf.draft("Only", "Body"));
        try (var room = open()) {
            click(room, "library", "import");
            room.chatText("relative.pdf\n" + root.resolve("not-found.pdf"));
            click(room, "form_confirm");
            awaitImports(room);
            assertTrue(room.papers.isEmpty());
            assertTrue(room.message.contains("已导入 0") && room.message.contains("跳过 2"), room.message);
            click(room, "import");
            room.chatText("bad.pdf\n\n\"" + valid + "\"");
            click(room, "form_confirm");
            awaitImports(room);
            assertEquals(ResearchSession.Screen.LIBRARY, room.screen);
            assertEquals(List.of(Notebook.Kind.IMPORTED), room.kinds);
            assertTrue(room.message.contains("已导入 1") && room.message.contains("跳过 1"), room.message);
            assertTrue(replies.isEmpty());
        }
    }

    private static void awaitImports(ResearchSession room) throws InterruptedException {
        while (!room.progress.isEmpty()) {
            Thread.sleep(10);
            room.tick();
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
