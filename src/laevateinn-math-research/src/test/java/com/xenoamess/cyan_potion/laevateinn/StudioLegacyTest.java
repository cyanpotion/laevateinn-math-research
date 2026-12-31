package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.function.Consumer;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

class StudioLegacyTest {
    @TempDir Path root;
    private final ArrayDeque<Dialog> dialogs = new ArrayDeque<>();
    record Dialog(String text, Consumer<String> confirm) {}

    private void press(ResearchSession s, String id) {
        s.execute("press", JSON.createObjectNode().put("id", id));
    }

    private void local(ResearchSession s, String id) {
        var button = s.state().path("controls").valueStream().filter(node ->
                id.equals(node.path("id").asText())).findFirst().orElseThrow();
        var p = JSON.createObjectNode().put("x", button.get("x").asInt()).put("y", button.get("y").asInt());
        assertTrue(button.get("nativeOnly").asBoolean());
        assertThrows(IllegalArgumentException.class, () -> s.execute("ui_click", p));
        assertThrows(IllegalArgumentException.class, () -> press(s, id));
        assertTrue(dialogs.isEmpty());
        assertTrue(s.input("ui_click", p).path("ok").asBoolean(), () -> s.message);
    }

    private void await(ResearchSession s) throws Exception {
        long start = System.nanoTime();
        do {
            s.tick();
            if (!s.researchInProgress()) return;
            Thread.sleep(10);
        } while (System.nanoTime() - start < Duration.ofSeconds(40).toNanos());
        fail(s.message);
    }

    private Dialog preview(ResearchSession room, Path source) throws Exception {
        var legacyEditor = room.editor;
        room.nativeEditor();
        room.directoryChooser = reply -> reply.complete(source, "");
        local(room, "import_legacy");
        assertTrue(room.formOpen());
        local(room, "form_choose_directory");
        room.tick();
        local(room, "form_confirm");
        assertFalse(room.formOpen());
        room.editor = legacyEditor;
        await(room);
        assertFalse(dialogs.isEmpty(), () -> room.message);
        return dialogs.remove();
    }

    @Test void confirmSelectionAndReadArchivedSourceWithoutRunningOrRewritingIt() throws Exception {
        var source = Files.createDirectory(root.resolve("旧稿 Læ"));
        var folder = Files.createDirectories(source.resolve("papers/trees"));
        var manuscript = Files.writeString(folder.resolve("main.tex"),
                "\\documentclass{article}\n\\begin{document}\nA singleton has no edges.\n\\end{document}\n");
        String original = Files.readString(manuscript);
        try (var s = new ResearchSession(root.resolve("game"), root.resolve("player"), true)) {
            s.pdfImportChooser = ignored -> fail("An old workspace must not open the PDF chooser");
            s.editor = (title, text, accept) -> dialogs.add(new Dialog(text, accept));
            press(s, "library");
            var first = preview(s, source);
            assertTrue(first.text.contains("可新收录 1 项"), first::text);
            first.confirm.accept(first.text.replace("选择=", "选择=1"));
            var changed = dialogs.remove();
            changed.confirm.accept(changed.text + "x");
            await(s);
            assertTrue(s.notebook.store().list().isEmpty());
            var next = preview(s, source);
            next.confirm.accept(next.text.replace("选择=", "选择=1"));
            var selected = dialogs.remove();
            assertTrue(selected.text.contains("预计新收录 1 篇"));
            assertFalse(selected.text.contains("singleton"));
            selected.confirm.accept(selected.text);
            await(s);
            assertEquals(1, s.papers.size(), () -> s.report + "\n" + s.message);
            press(s, "report_close");
            var repeated = preview(s, source).text;
            assertTrue(repeated.contains("已收录 1 项") && repeated.contains("已核对同版  ·  1 项"));
            assertFalse(repeated.contains("可预选主稿"));
            press(s, "book_0");
            assertTrue(s.legacyText);
            assertEquals(Notebook.Kind.IMPORTED, s.kind);
            assertEquals(0, s.pages);
            assertNull(s.run);
            assertEquals(0, s.career.completed());
            local(s, "legacy_source");
            var read = dialogs.remove();
            assertTrue(read.text.contains("singleton"));
            read.confirm.accept("This must not be saved.");
            assertEquals(original, Files.readString(manuscript));
            assertTrue(s.notebook.legacySource(s.paper.id()).orElseThrow().contains("singleton"));
            local(s, "legacy_topic");
            dialogs.remove().confirm.accept("Tree degrees\nCan a tree have exactly two leaves?");
            assertEquals(ResearchSession.Screen.POOL, s.screen);
            assertEquals("X", s.cards.getFirst().badge());
            assertFalse(s.cards.getFirst().question().contains("singleton"));
        }
    }
}
