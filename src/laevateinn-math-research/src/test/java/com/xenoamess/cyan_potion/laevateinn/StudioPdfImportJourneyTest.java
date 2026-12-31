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
import java.util.ArrayList;
import java.util.List;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

/** Headless shelf journey. Only the OS picker is substituted, all imported documents are local test PDFs. */
@Timeout(60)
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

    @Test void pickerCancellationStaysOnShelfAndSelectionImmediatelyArchivesAReadOnlyCopy() throws Exception {
        byte[] original = PaperPdf.draft("First", "A local manuscript.");
        Path folder = Files.createDirectory(root.resolve("资料 (第 1 组)"));
        Path source = Files.write(folder.resolve("私有稿件 Læ（初版）.pdf"), original);
        String id;
        try (var room = open()) {
            click(room, "library");
            desktopOnly(room, "import");
            desktopOnly(room, "import_legacy");
            assertTrue(replies.isEmpty());
            click(room, "import");
            assertFalse(room.formOpen());
            assertFalse(visible(room, "form_confirm"));
            assertEquals(1, replies.size());
            if (visible(room, "import")) click(room, "import");
            assertEquals(1, replies.size());
            var cancel = replies.remove();
            cancel.complete(List.of(), "");
            room.tick();
            assertEquals(ResearchSession.Screen.LIBRARY, room.screen);
            assertFalse(room.formOpen());
            assertTrue(room.notebook.store().list().isEmpty());
            assertTrue(room.progress.isEmpty());

            click(room, "import");
            var pick = replies.remove();
            var paths = new ArrayList<>(List.of(source));
            Thread.startVirtualThread(() -> pick.complete(paths, "")).join();
            paths.clear();
            pick.complete(List.of(source), "");
            assertTrue(room.notebook.store().list().isEmpty(), "The OS callback must dispatch to the game thread");
            assertFalse(room.state().toString().contains("私有稿件"));
            awaitImports(room);
            assertEquals(ResearchSession.Screen.DESK, room.screen, () -> room.message);
            assertEquals(Notebook.Kind.IMPORTED, room.kind);
            assertEquals("私有稿件 Læ（初版）", room.paper.title());
            assertEquals(1, room.notebook.store().list().size());
            assertEquals(1, room.papers.size());
            assertFalse(room.message.contains(root.toString()));
            assertFalse(room.formOpen());
            id = room.paper.id();
            Path archive = room.notebook.store().pdf(id, 1).orElseThrow();
            assertFalse(Files.isSameFile(source, archive));
            assertArrayEquals(original, Files.readAllBytes(archive));
            assertArrayEquals(original, Files.readAllBytes(source));
        }

        Files.move(source, root.resolve("moved.pdf"));
        try (var room = open()) {
            click(room, "library", "book_0");
            assertEquals(id, room.paper.id());
            assertEquals(Notebook.Kind.IMPORTED, room.kind);
            assertEquals(1, room.edition);
            assertNotNull(room.pdf);
            assertFalse(visible(room, "edit"));
            assertArrayEquals(original, Files.readAllBytes(room.notebook.store().pdf(id, 1).orElseThrow()));
            assertTrue(replies.isEmpty());
        }
    }

    @Test void unavailablePickerAndMissingPdfCanBeRetriedWithoutExposingTheirPaths() throws Exception {
        byte[] original = PaperPdf.draft("Private", "A private sample.");
        Path source = Files.write(root.resolve("private-draft.pdf"), original);
        try (var room = open()) {
            click(room, "library");
            room.pdfImportChooser = ignored -> { throw new IllegalStateException(source.toString()); };
            click(room, "import");
            assertTrue(room.message.contains("选择"), room.message);
            assertFalse(room.message.contains(source.toString()));
            room.pdfImportChooser = replies::add;
            click(room, "import");
            replies.remove().complete(List.of(), source.toString());
            room.tick();
            assertFalse(room.message.contains(source.toString()));
            assertFalse(room.formOpen());

            click(room, "import");
            replies.remove().complete(List.of(source), "");
            Path moved = Files.move(source, root.resolve("renamed.pdf"));
            awaitImports(room);
            assertEquals(ResearchSession.Screen.LIBRARY, room.screen);
            assertTrue(room.notebook.store().list().isEmpty());
            assertTrue(room.message.contains("PDF") && room.message.contains("重新选择"), () -> room.message);
            assertFalse(room.state().toString().contains("private-draft"));
            assertFalse(room.message.contains(root.toString()));
            click(room, "import");
            replies.remove().complete(List.of(moved), "");
            awaitImports(room);
            assertEquals(1, room.notebook.store().list().size());
            assertArrayEquals(original, Files.readAllBytes(room.notebook.store().pdf(room.paper.id(), 1).orElseThrow()));
        }
    }

    @Test void latePickerCannotReleaseOrReplaceANewerPendingSelection() throws Exception {
        Path discarded = Files.write(root.resolve("已取消 (1).pdf"), PaperPdf.draft("Old", "Old source."));
        byte[] expected = PaperPdf.draft("Selected", "New source.");
        Path selected = Files.write(root.resolve("新文档 (2).PDF"), expected);
        try (var room = open()) {
            click(room, "library", "import");
            var previous = replies.remove();
            previous.complete(List.of(discarded), "");
            click(room, "room", "library", "import");
            var current = replies.remove();
            Thread.startVirtualThread(() -> previous.complete(List.of(discarded), "")).join();
            room.tick();
            assertTrue(room.progress.isEmpty());
            assertFalse(room.formOpen());
            current.complete(List.of(selected), "");
            previous.complete(List.of(discarded), "");
            awaitImports(room);
            assertEquals(1, room.notebook.store().list().size());
            assertArrayEquals(expected, Files.readAllBytes(room.notebook.store().pdf(room.paper.id(), 1).orElseThrow()));
        }
    }

    @Test void aSelectionFromAnotherShelfCannotStartAnImportInEitherCollection() throws Exception {
        Path late = Files.write(root.resolve("late.pdf"), PaperPdf.draft("Late", "An earlier selection."));
        Path target = Files.createDirectory(root.resolve("another-shelf"));
        try (var room = open()) {
            click(room, "library", "import");
            var original = room.notebook;
            var previous = replies.remove();
            click(room, "settings");
            room.beginCollectionSwitch(target, null);
            awaitImports(room);
            assertEquals(target, room.collection, room.message);
            click(room, "library");
            previous.complete(List.of(late), "");
            awaitImports(room);
            assertFalse(room.formOpen());
            assertEquals(ResearchSession.Screen.LIBRARY, room.screen);
            assertTrue(room.notebook.store().list().isEmpty());
            assertTrue(original.store().list().isEmpty());
            click(room, "import");
            assertEquals(1, replies.size());
            replies.remove().complete(List.of(), "");
            room.tick();
        }
    }

    @Test void multiSelectionSkipsUnreadableAndDuplicatePathsAndKeepsSameNameBooksSeparate() throws Exception {
        byte[] a = PaperPdf.draft("A", "First source");
        byte[] b = PaperPdf.draft("B", "Second source");
        Path first = Files.write(root.resolve("同名 论文.PdF"), a);
        Path second = Files.write(Files.createDirectory(root.resolve("另一个文件夹")).resolve(first.getFileName()), b);
        Path broken = Files.writeString(root.resolve("损坏.pdf"), "not a PDF");
        try (var room = open()) {
            click(room, "library");
            click(room, "import");
            assertFalse(room.formOpen());
            assertFalse(visible(room, "form_confirm"));
            replies.remove().complete(List.of(first, broken, second, first), "");
            assertTrue(room.notebook.store().list().isEmpty());
            assertFalse(room.state().toString().contains("另一个文件夹"));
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

    @Test void invalidEntriesNeverTurnIntoOtherPathsAndCanBeReselected() throws Exception {
        Path valid = Files.write(root.resolve("a test.pdf"), PaperPdf.draft("Only", "Body"));
        Path other = Files.copy(valid, root.resolve("other.txt"));
        try (var room = open()) {
            click(room, "library", "import");
            replies.remove().complete(List.of(Path.of("relative.pdf"), other), "");
            awaitImports(room);
            assertTrue(room.papers.isEmpty());
            assertTrue(room.message.contains("已导入 0") && room.message.contains("跳过 2"), room.message);
            click(room, "import");
            replies.remove().complete(List.of(root.resolve("not-found.pdf"), valid), other.toString());
            awaitImports(room);
            assertEquals(ResearchSession.Screen.LIBRARY, room.screen);
            assertEquals(List.of(Notebook.Kind.IMPORTED), room.kinds);
            assertTrue(room.message.contains("已导入 1") && room.message.contains("跳过 1"), room.message);
            assertFalse(room.message.contains(root.toString()));
            assertTrue(replies.isEmpty());
        }
    }

    private static void awaitImports(ResearchSession room) throws InterruptedException {
        room.tick();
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
        if (id.equals("import") || id.equals("import_legacy")) assertTrue(button.path("nativeOnly").asBoolean(), id);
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
